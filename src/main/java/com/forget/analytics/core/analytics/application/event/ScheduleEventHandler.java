package com.forget.analytics.core.analytics.application.event;

import com.forget.analytics.core.analytics.application.helper.AnthropicPricing;
import com.forget.analytics.core.analytics.application.port.out.CheckAiCostLogPort;
import com.forget.analytics.core.analytics.application.port.out.CheckScheduleEditLogPort;
import com.forget.analytics.core.analytics.application.port.out.SaveAiCostLogPort;
import com.forget.analytics.core.analytics.application.port.out.SaveScheduleEditLogPort;
import com.forget.analytics.core.analytics.domain.aggregate.AiCostLog;
import com.forget.analytics.core.analytics.domain.aggregate.ScheduleEditLog;
import com.forget.analytics.core.analytics.domain.type.EApiType;
import com.forget.common.annotation.bean.AsyncTransactionalEventListener;
import com.forget.common.annotation.concurrency.ConcurrencySafe;
import com.forget.common.domain.vo.TokenUsage;
import com.forget.schedule.api.ScheduleProvider;
import com.forget.schedule.api.dto.ScheduleDetailDto;
import com.forget.schedule.api.event.AiSchedulingCompletedEvent;
import com.forget.schedule.api.event.ScheduleCreatedEvent;
import com.forget.schedule.api.event.ScheduleMetaUpdatedEvent;
import com.forget.schedule.api.type.ECreationMode;
import com.forget.schedule.api.type.EEditType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Schedule 도메인 이벤트 수신 핸들러.
 * ScheduleCreatedEvent (parentScheduleId == null) → 신규 생성: AiCostLog 3건 (parse, remind, color_tag)
 * ScheduleCreatedEvent (parentScheduleId != null) → delete+create 재생성 경로: AiCostLog 1건(remind)
 *    + ScheduleEditLog 1건(parent → new pair, editType=TITLE 플레이스홀더)
 * ScheduleMetaUpdatedEvent → ScheduleEditLog N건 (메모/색상 in-place 수정, AiCostLog 없음)
 */
@Slf4j
@Component("analyticsScheduleEventHandler")
public class ScheduleEventHandler {

    /** 재처리 시 중복 방지를 위한 시간 윈도우 (분). RetryFailedEventsJob 주기(5분) 대비 충분한 여유 확보. */
    private static final int DEDUP_WINDOW_MINUTES = 10;

    /**
     * Phase 78 — 비용 환산용 모델별 단가 (USD per 1M tokens).
     * gpt-5.4-mini 추정 단가 ($0.25 input / $1.00 output per 1M tokens).
     * gpt-4o-mini 공식가($0.15 / $0.60) 대비 5세대 인상폭 약 1.5~1.7배 가정한 추정치.
     * OpenAI 공식 발표가 나오면 본 상수를 다시 갱신한다.
     */
    private static final BigDecimal INPUT_USD_PER_MILLION_TOKENS = new BigDecimal("0.25");
    private static final BigDecimal OUTPUT_USD_PER_MILLION_TOKENS = new BigDecimal("1.00");
    private static final BigDecimal MILLION = new BigDecimal("1000000");

    private final SaveAiCostLogPort saveAiCostLogPort;
    private final SaveScheduleEditLogPort saveScheduleEditLogPort;
    private final CheckAiCostLogPort checkAiCostLogPort;
    private final CheckScheduleEditLogPort checkScheduleEditLogPort;
    private final ScheduleProvider scheduleProvider;
    private final Clock clock;

    /**
     * Phase 76: AiCostLog.modelName 기록용. application 계층이 external 패키지(OpenAiConfig)를 직접 의존하지
     * 않도록 @Value 로 yml 키만 직접 바인딩한다.
     */
    private final String openAiModelName;

    /**
     * Phase 76: USD→KRW 환율. 운영은 환경변수로 주기적 갱신, 테스트는 application-test.yml 고정값.
     */
    private final BigDecimal usdKrwRate;

    public ScheduleEventHandler(SaveAiCostLogPort saveAiCostLogPort,
                                SaveScheduleEditLogPort saveScheduleEditLogPort,
                                CheckAiCostLogPort checkAiCostLogPort,
                                CheckScheduleEditLogPort checkScheduleEditLogPort,
                                ScheduleProvider scheduleProvider,
                                Clock clock,
                                @Value("${external.openai.model}") String openAiModelName,
                                @Value("${external.exchange-rate.usd-krw}") BigDecimal usdKrwRate) {
        this.saveAiCostLogPort = saveAiCostLogPort;
        this.saveScheduleEditLogPort = saveScheduleEditLogPort;
        this.checkAiCostLogPort = checkAiCostLogPort;
        this.checkScheduleEditLogPort = checkScheduleEditLogPort;
        this.scheduleProvider = scheduleProvider;
        this.clock = clock;
        this.openAiModelName = openAiModelName;
        this.usdKrwRate = usdKrwRate;
    }

    /**
     * 일정 생성 → AiCostLog 기록.
     * <p>Phase 53부터 일정 수정(D03.1/D03.3)은 delete+create로 처리되므로,
     * 이 핸들러는 신규 생성과 수정 재생성 두 경로를 모두 수신한다.</p>
     * <ul>
     *   <li>parentScheduleId == null (신규 생성): AiCostLog 3건 (parse, remind, color_tag)</li>
     *   <li>parentScheduleId != null (수정 재생성): AiCostLog 1건 (remind) + ScheduleEditLog 1건
     *       (parent → new pair, editType은 플레이스홀더로 TITLE 사용 — 세분화는 후속 Phase에서)</li>
     * </ul>
     * MVP에서는 실제 토큰/비용 데이터 없이 플레이스홀더로 기록.
     */
    @AsyncTransactionalEventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onScheduleCreated(ScheduleCreatedEvent event) {
        try {
            LocalDateTime now = LocalDateTime.now(clock);

            // 일정 시작 시각 판정 (Phase 74) — REMIND 비용 기록 분기에 사용한다.
            // 페이로드에 startDateTime이 없으므로 Provider 재조회 (비동기 핸들러 컨텍스트, 추가 1쿼리 안전).
            // PARSE/COLOR_TAG는 일정 등록 시점에 이미 호출이 끝난 비용이므로 그대로 기록한다.
            boolean isRemindCallExpected = isFutureSchedule(event.getScheduleId(), now);

            if (event.getParentScheduleId() != null) {
                handleRecreatedFromUpdate(event, now, isRemindCallExpected);
                return;
            }

            // P76-4: DEFAULT_MODEL 상수 제거 후 환경변수 모델명 사용. tokenUsage 는 통합 호출의 첫 일정에만 부여됨.
            String modelName = openAiModelName;
            TokenUsage tokenUsage = event.getTokenUsage();

            // === 신규 생성 경로 ===
            // MANUAL은 remind 1건만 기록 (D02.4 §비즈니스 규칙 §10). PARSE/COLOR_TAG는 호출 자체가 없으므로 AiCostLog도 미기록.
            if (event.getCreationMode() == ECreationMode.MANUAL) {
                if (!isRemindCallExpected) {
                    log.info("일정 시작 시각이 과거이므로 MANUAL REMIND AiCostLog 기록 생략: scheduleId={}", event.getScheduleId());
                    return;
                }
                if (checkAiCostLogPort.existsByScheduleIdAndApiType(event.getScheduleId(), EApiType.REMIND)) {
                    log.info("이미 REMIND AiCostLog가 존재합니다(MANUAL). 스킵: scheduleId={}", event.getScheduleId());
                    return;
                }
                // MANUAL은 AI 호출이 없으므로 토큰/비용 0.
                AiCostLog manualRemindLog = AiCostLog.create(
                        event.getUserId(), event.getScheduleId(), EApiType.REMIND,
                        modelName, null, null, BigDecimal.ZERO, now);
                saveAiCostLogPort.save(manualRemindLog);
                log.info("일정 생성(MANUAL) AiCostLog REMIND 1건 기록: scheduleId={}, userId={}",
                        event.getScheduleId(), event.getUserId());
                return;
            }

            // === NATURAL 경로 ===
            // 멱등성 보장 — PARSE 로그가 이미 존재하면 3건 모두 생성된 것으로 판단하고 스킵
            if (checkAiCostLogPort.existsByScheduleIdAndApiType(event.getScheduleId(), EApiType.PARSE)) {
                log.info("이미 AiCostLog가 존재합니다. 스킵: scheduleId={}", event.getScheduleId());
                return;
            }

            // parse, color_tag는 항상 기록(과거/미래 무관). remind는 결과 일정이 미래일 때만 기록.
            // P76-4: 통합 분석은 단일 호출이므로 토큰 합계는 PARSE 1건에만 부여 (멀티 일정 첫 번째에만 usage 가 들어옴).
            //         REMIND/COLOR_TAG 는 토큰 null 유지.
            // P76-5: PARSE 토큰이 부여된 경우 cost_krw 환산값을 함께 기록. 외 항목은 BigDecimal.ZERO.
            int remindRecorded = 0;
            for (EApiType apiType : List.of(EApiType.PARSE, EApiType.REMIND, EApiType.COLOR_TAG)) {
                if (apiType == EApiType.REMIND && !isRemindCallExpected) {
                    continue;
                }
                Integer inputTokens = (apiType == EApiType.PARSE && tokenUsage != null) ? tokenUsage.inputTokens() : null;
                Integer outputTokens = (apiType == EApiType.PARSE && tokenUsage != null) ? tokenUsage.outputTokens() : null;
                BigDecimal costKrw = calculateCostKrw(inputTokens, outputTokens);
                AiCostLog costLog = AiCostLog.create(
                        event.getUserId(), event.getScheduleId(), apiType,
                        modelName, inputTokens, outputTokens, costKrw, now);
                saveAiCostLogPort.save(costLog);
                if (apiType == EApiType.REMIND) {
                    remindRecorded = 1;
                }
            }

            log.info("일정 생성 AiCostLog 기록: scheduleId={}, userId={}, parse=1, remind={}, color_tag=1, tokenUsage={}",
                    event.getScheduleId(), event.getUserId(), remindRecorded, tokenUsage);
        } catch (Exception e) {
            log.error("ScheduleCreatedEvent 처리 실패: scheduleId={}, userId={}, parentScheduleId={}, error={}",
                    event.getScheduleId(), event.getUserId(), event.getParentScheduleId(), e.getMessage(), e);
            throw e;
        }
    }

    /**
     * 일정 시작 시각이 현재 시각보다 미래인지 Provider 재조회로 판정한다 (Phase 74).
     * 비동기 핸들러(@AsyncTransactionalEventListener + REQUIRES_NEW) 컨텍스트라 추가 쿼리는 안전.
     *
     * <p>Schedule이 존재하지 않으면 (가벼운 existsById로 먼저 확인) 보수적으로 true를 반환한다.
     * 이렇게 하지 않고 getScheduleDetail이 예외를 던지면 Spring이 트랜잭션을 rollback-only로
     * 자동 마킹하여 핸들러 외부에서 UnexpectedRollbackException이 터진다 (테스트 환경에서 관측됨).</p>
     */
    private boolean isFutureSchedule(UUID scheduleId, LocalDateTime now) {
        if (!scheduleProvider.existsById(scheduleId)) {
            log.warn("일정이 존재하지 않음, REMIND 비용 기록을 보수적으로 유지: scheduleId={}", scheduleId);
            return true;
        }
        ScheduleDetailDto detail = scheduleProvider.getScheduleDetail(scheduleId);
        LocalTime startTime = detail.startTime() != null ? detail.startTime() : LocalTime.MIDNIGHT;
        LocalDateTime startDateTime = LocalDateTime.of(detail.startDate(), startTime);
        return startDateTime.isAfter(now);
    }

    /**
     * delete+create 수정 재생성 경로 처리.
     * REMIND AiCostLog 1건 + ScheduleEditLog 1건(parent → new pair)을 기록한다.
     *
     * <p>분기:</p>
     * <ul>
     *   <li>결과가 미래 + REMIND dedup miss: REMIND 1건 + EditLog 1건 (정상 경로)</li>
     *   <li>결과가 미래 + REMIND dedup hit: 둘 다 스킵 (재처리 멱등성 보장)</li>
     *   <li>결과가 과거 (Phase 74): REMIND 0건 + EditLog 1건 (수정 사실은 감사 목적으로 기록)</li>
     * </ul>
     */
    private void handleRecreatedFromUpdate(ScheduleCreatedEvent event, LocalDateTime now,
                                            boolean isRemindCallExpected) {
        // P76-4: DEFAULT_MODEL 상수 제거 후 환경변수 모델명 사용. 재생성 경로는 통합 호출이 다시 발생하므로
        //         REMIND 1건에 입력/출력 토큰을 부여한다.
        String modelName = openAiModelName;
        TokenUsage tokenUsage = event.getTokenUsage();

        if (isRemindCallExpected) {
            // 미래 일정 — 기존 동작 유지: REMIND dedup hit이면 전체 스킵 (재처리 멱등성)
            LocalDateTime dedupThreshold = now.minusMinutes(DEDUP_WINDOW_MINUTES);
            if (checkAiCostLogPort.existsByScheduleIdAndApiTypeAndCreatedAfter(
                    event.getScheduleId(), EApiType.REMIND, dedupThreshold)) {
                log.info("최근 {}분 내 REMIND AiCostLog가 이미 존재합니다. 전체 스킵: scheduleId={}",
                        DEDUP_WINDOW_MINUTES, event.getScheduleId());
                return;
            }
            Integer inputTokens = tokenUsage != null ? tokenUsage.inputTokens() : null;
            Integer outputTokens = tokenUsage != null ? tokenUsage.outputTokens() : null;
            BigDecimal costKrw = calculateCostKrw(inputTokens, outputTokens);
            AiCostLog costLog = AiCostLog.create(
                    event.getUserId(), event.getScheduleId(), EApiType.REMIND,
                    modelName, inputTokens, outputTokens, costKrw, now);
            saveAiCostLogPort.save(costLog);
        } else {
            log.info("일정 시작 시각이 과거이므로 REMIND AiCostLog 기록 생략(수정 재생성): scheduleId={}",
                    event.getScheduleId());
        }

        // ScheduleEditLog 1건 — parent/new pair만 연결. edit_type 세분화는 후속 Phase(P53-8/9)에서.
        // 수정 사실 자체는 과거 결과여도 기록한다 (감사/분석 목적).
        ScheduleEditLog editLog = ScheduleEditLog.create(
                event.getScheduleId(), event.getUserId(),
                EEditType.TITLE, now, event.getParentScheduleId());
        saveScheduleEditLogPort.saveAll(List.of(editLog));

        log.info("일정 수정 재생성 기록: newScheduleId={}, parentScheduleId={}, remindRecorded={}",
                event.getScheduleId(), event.getParentScheduleId(), isRemindCallExpected);
    }

    /**
     * Phase 106 v2 — Claude 통합 호출(D02.1v2) 완료 → PARSE_REMIND_BLOCKS AiCostLog 1건 기록.
     *
     * <p>v2 경로는 {@link ScheduleCreatedEvent} 를 발행하지 않으므로 본 핸들러가 단독으로
     * Claude 비용을 기록한다. {@link AnthropicPricing#calculate} 가 input/output 토큰 단가 +
     * web_search 호출당 단가를 합산해 USD→KRW 환산을 수행한다.
     *
     * <p>멱등성: (scheduleId, PARSE_REMIND_BLOCKS, modelName) 조합으로 중복 체크.
     * RetryFailedEventsJob 재처리 또는 메시지 중복 발행 시에도 1건만 기록된다.
     */
    @AsyncTransactionalEventListener
    @ConcurrencySafe
    public void onAiSchedulingCompletedV2(AiSchedulingCompletedEvent event) {
        if (checkAiCostLogPort.existsByScheduleIdAndApiTypeAndModelName(
                event.getScheduleId(), EApiType.PARSE_REMIND_BLOCKS, event.getModelName())) {
            log.info("이미 PARSE_REMIND_BLOCKS AiCostLog 가 존재합니다. 스킵: scheduleId={}, modelName={}",
                    event.getScheduleId(), event.getModelName());
            return;
        }

        TokenUsage tokenUsage = event.getTokenUsage();
        int webSearchInvocations = event.getWebSearchInvocations() != null
                ? event.getWebSearchInvocations() : 0;

        BigDecimal costKrw = AnthropicPricing.calculate(
                event.getModelName(), tokenUsage, webSearchInvocations, usdKrwRate.doubleValue());

        Integer inputTokens = tokenUsage != null ? tokenUsage.inputTokens() : null;
        Integer outputTokens = tokenUsage != null ? tokenUsage.outputTokens() : null;

        LocalDateTime now = LocalDateTime.now(clock);
        AiCostLog costLog = AiCostLog.create(
                event.getUserId(), event.getScheduleId(), EApiType.PARSE_REMIND_BLOCKS,
                event.getModelName(), inputTokens, outputTokens, costKrw, now);
        saveAiCostLogPort.save(costLog);

        log.info("v2 PARSE_REMIND_BLOCKS AiCostLog 기록: scheduleId={}, model={}, tokenUsage={}, webSearch={}, costKrw={}",
                event.getScheduleId(), event.getModelName(), tokenUsage, webSearchInvocations, costKrw);
    }

    /**
     * 메타 필드 수정 → ScheduleEditLog N건 (AiCostLog 없음).
     */
    @AsyncTransactionalEventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onScheduleMetaUpdated(ScheduleMetaUpdatedEvent event) {
        try {
            LocalDateTime now = LocalDateTime.now(clock);

            // 멱등성 보장 — 동일 scheduleId의 EditLog가 최근 시간 윈도우 내에 이미 존재하면 스킵
            LocalDateTime dedupThreshold = now.minusMinutes(DEDUP_WINDOW_MINUTES);
            if (checkScheduleEditLogPort.existsByScheduleIdAndEditedAtAfter(
                    event.getScheduleId(), dedupThreshold)) {
                log.info("최근 {}분 내 ScheduleEditLog가 이미 존재합니다. 스킵: scheduleId={}",
                        DEDUP_WINDOW_MINUTES, event.getScheduleId());
                return;
            }

            // ScheduleEditLog N건만 기록 (AI 재추천 없음)
            saveEditLogs(event.getScheduleId(), event.getUserId(), event.getChangedFields(), now);

            log.info("일정 메타 수정 기록: scheduleId={}, changedFields={}",
                    event.getScheduleId(), event.getChangedFields());
        } catch (Exception e) {
            log.error("ScheduleMetaUpdatedEvent 처리 실패: scheduleId={}, userId={}, error={}",
                    event.getScheduleId(), event.getUserId(), e.getMessage(), e);
            throw e;
        }
    }

    /**
     * 토큰 사용량을 KRW 비용으로 환산한다 (Phase 76-5).
     *
     * <p>계산식: cost_usd = (input × INPUT_USD_PER_M + output × OUTPUT_USD_PER_M) / 1_000_000
     *           cost_krw = cost_usd × usdKrwRate, 소수 4자리 반올림 (HALF_UP).</p>
     *
     * <p>token 인자가 모두 null/0 이면 BigDecimal.ZERO 반환 (MANUAL/REMIND/COLOR_TAG 등 토큰 미부여 항목).
     * 둘 중 한쪽만 null 이면 null 인 쪽은 0 으로 간주하여 부분 비용 계산.</p>
     *
     * <p>모델별 단가는 INPUT_USD_PER_MILLION_TOKENS / OUTPUT_USD_PER_MILLION_TOKENS 상수에 정의되며,
     * Phase 78 모델 마이그레이션 시 함께 갱신해야 한다.</p>
     */
    BigDecimal calculateCostKrw(Integer inputTokens, Integer outputTokens) {
        if (inputTokens == null && outputTokens == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal input = inputTokens != null ? BigDecimal.valueOf(inputTokens) : BigDecimal.ZERO;
        BigDecimal output = outputTokens != null ? BigDecimal.valueOf(outputTokens) : BigDecimal.ZERO;

        BigDecimal costUsd = input.multiply(INPUT_USD_PER_MILLION_TOKENS)
                .add(output.multiply(OUTPUT_USD_PER_MILLION_TOKENS))
                .divide(MILLION, 8, RoundingMode.HALF_UP);

        return costUsd.multiply(usdKrwRate).setScale(4, RoundingMode.HALF_UP);
    }

    private void saveEditLogs(UUID scheduleId, UUID userId,
                              Set<EEditType> changedFields, LocalDateTime now) {
        List<ScheduleEditLog> editLogs = changedFields.stream()
                .map(editType -> ScheduleEditLog.create(scheduleId, userId, editType, now))
                .toList();
        saveScheduleEditLogPort.saveAll(editLogs);
    }
}
