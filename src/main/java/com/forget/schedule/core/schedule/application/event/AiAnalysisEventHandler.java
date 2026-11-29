package com.forget.schedule.core.schedule.application.event;

import com.forget.common.annotation.bean.AsyncTransactionalEventListener;
import com.forget.common.application.port.out.AiTaskTrackingPort;
import com.forget.common.application.service.BaseCommandService;
import com.forget.common.domain.vo.TokenUsage;
import com.forget.common.exception.type.CommonException;
import com.forget.schedule.api.dto.AiReminderData;
import com.forget.schedule.api.event.ScheduleAiAnalysisRequestedEvent;
import com.forget.schedule.core.schedule.application.port.out.SaveRecurrenceRulePort;
import com.forget.schedule.core.schedule.application.port.out.SaveSchedulePort;
import com.forget.schedule.core.schedule.application.port.out.ScheduleOpenAiPort;
import com.forget.schedule.core.schedule.application.port.out.ScheduleOpenAiPort.AiAnalysisResult;
import com.forget.schedule.core.schedule.application.port.out.ScheduleOpenAiPort.AiScheduleAnalysis;
import com.forget.schedule.core.schedule.application.util.RecurrencePatternAligner;
import com.forget.schedule.core.schedule.domain.aggregate.Schedule;
import com.forget.schedule.core.schedule.domain.entity.RecurrenceRule;
import com.forget.schedule.core.schedule.domain.type.ScheduleErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * AI 분석 비동기 이벤트 핸들러.
 * CreateScheduleService에서 발행한 ScheduleAiAnalysisRequestedEvent를 수신하여
 * OpenAI 호출 → 일정 생성 → Redis 상태 갱신을 수행한다.
 *
 * 실패 시: Redis FAILED 상태로 전이.
 * 멱등성: 이미 COMPLETED인 request는 스킵.
 */
@Slf4j
@Component
public class AiAnalysisEventHandler extends BaseCommandService {

    private final ScheduleOpenAiPort scheduleOpenAiPort;
    private final SaveSchedulePort saveSchedulePort;
    private final SaveRecurrenceRulePort saveRecurrenceRulePort;
    private final AiTaskTrackingPort aiTaskTrackingPort;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    public AiAnalysisEventHandler(ApplicationEventPublisher eventPublisher,
                                   ScheduleOpenAiPort scheduleOpenAiPort,
                                   SaveSchedulePort saveSchedulePort,
                                   SaveRecurrenceRulePort saveRecurrenceRulePort,
                                   AiTaskTrackingPort aiTaskTrackingPort,
                                   Clock clock) {
        super(eventPublisher);
        this.eventPublisher = eventPublisher;
        this.scheduleOpenAiPort = scheduleOpenAiPort;
        this.saveSchedulePort = saveSchedulePort;
        this.saveRecurrenceRulePort = saveRecurrenceRulePort;
        this.aiTaskTrackingPort = aiTaskTrackingPort;
        this.clock = clock;
    }

    @AsyncTransactionalEventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onScheduleAiAnalysisRequested(ScheduleAiAnalysisRequestedEvent event) {
        log.info("AI 분석 이벤트 수신: requestId={}, userId={}", event.getRequestId(), event.getUserId());

        // 원자적 PENDING→PROCESSING 전환 — 이미 PROCESSING/COMPLETED/FAILED이면 스킵 (중복 처리 방지)
        boolean acquired = aiTaskTrackingPort.tryStartProcessingRequest(
                event.getUserId(), event.getRequestId());
        if (!acquired) {
            log.info("이미 처리 중이거나 완료된 요청, 스킵: requestId={}", event.getRequestId());
            return;
        }

        try {
            processAiAnalysis(event);
        } catch (Exception ex) {
            handleFailure(event, ex);
            throw ex; // EventExceptionAop가 failed_events 테이블에 저장하도록 재throw
        }
    }

    private void processAiAnalysis(ScheduleAiAnalysisRequestedEvent event) {
        // PROCESSING 전환은 tryStartProcessingRequest()에서 원자적으로 완료됨

        // 1. OpenAI 통합 분석 호출
        // P76-2: Port 반환이 AiAnalysisResult(List<AiScheduleAnalysis>, TokenUsage)로 wrapping됨.
        // P76-4: 통합 호출의 토큰 usage 를 첫 번째 일정 ScheduleCreatedEvent 에 실어 analytics 로 전달한다.
        // responseLanguage: CreateScheduleService에서 User.language + 입력 감지로 사전 결정한 값
        // ("KO" | "EN"). 시스템 프롬프트의 OUTPUT LANGUAGE OVERRIDE에 주입되어 응답 텍스트 언어 고정.
        AiAnalysisResult analysisResult = scheduleOpenAiPort.analyzeNaturalLanguage(
                event.getNaturalText(), event.getTimezone(), event.getCurrentDatetime(),
                event.getResponseLanguage());
        List<AiScheduleAnalysis> analyses = analysisResult.analyses();
        TokenUsage analyzeUsage = analysisResult.usage();

        // 3. 분석 결과에서 일정 생성 대상만 필터링
        // - is_schedulable=false (파싱 불가)만 제외
        // - 과거 일정도 "등록은 허용, 리마인드만 비움"이 기획이므로 여기서 드롭하지 않는다.
        //   리마인드 제거는 AI 프롬프트가 빈 배열로 반환하도록 지시하며,
        //   방어적으로 아래 createAndSaveSchedule 단계에서 과거 trigger_at 리마인드를 필터링한다.
        LocalDateTime now = LocalDateTime.now(clock);
        List<AiScheduleAnalysis> schedulableResults = analyses.stream()
                .filter(a -> Boolean.TRUE.equals(a.isSchedulable()))
                .toList();

        // 3-1. 저장할 수 있는 결과가 전혀 없는 경우 명시적 실패 처리.
        // - is_schedulable=false만 존재하거나,
        // - OpenAiAdapter 매핑 단계에서 모든 항목이 파싱 실패로 스킵됨.
        // 이 경로는 handleFailure()로 흘러가 크레딧 환불 + Redis FAILED + 실패 사유 전달을 수행한다.
        if (schedulableResults.isEmpty()) {
            log.warn("AI 분석 결과에 저장 가능한 일정이 없음: requestId={}, analyses={}",
                    event.getRequestId(), analyses.size());
            throw new CommonException(ScheduleErrorCode.AI_NO_SCHEDULABLE_RESULT);
        }

        // 4. 각 분석 결과로 Schedule 엔티티 생성/저장 (개별 실패 허용)
        // P76-4: 통합 분석 호출은 단일 호출이므로 토큰 usage 도 단일 값. 멀티 일정의 경우 첫 번째 일정에만 usage 부여,
        //         나머지 일정에는 null 부여 (analytics 가 PARSE 1건에 토큰 합계를 기록하도록 보장).
        int successCount = 0;
        int failCount = 0;
        boolean usageAssigned = false;

        for (AiScheduleAnalysis analysis : schedulableResults) {
            try {
                TokenUsage usageForThis = usageAssigned ? null : analyzeUsage;
                Schedule saved = createAndSaveSchedule(event, analysis, usageForThis);
                usageAssigned = true;

                // Redis에 생성된 scheduleId 연결
                aiTaskTrackingPort.addScheduleToRequest(
                        event.getUserId(), event.getRequestId(), saved.getId());

                successCount++;
                log.info("일정 생성 완료: requestId={}, scheduleId={}, title={}",
                        event.getRequestId(), saved.getId(), analysis.title());
            } catch (Exception ex) {
                failCount++;
                log.error("개별 일정 생성 실패: requestId={}, title={}, error={}",
                        event.getRequestId(), analysis.title(), ex.getMessage(), ex);
            }
        }

        // 5. 전부 실패 시 예외를 던져 handleFailure()에서 Redis FAILED 처리
        if (successCount == 0 && !schedulableResults.isEmpty()) {
            throw new RuntimeException(
                    String.format("모든 일정 생성 실패: requestId=%s, 시도=%d건",
                            event.getRequestId(), schedulableResults.size()));
        }

        // 6. Redis 상태를 COMPLETED로 업데이트 (PROCESSING → COMPLETED CAS)
        aiTaskTrackingPort.completeRequest(event.getUserId(), event.getRequestId());

        log.info("AI 분석 완료: requestId={}, 성공={}, 실패={}",
                event.getRequestId(), successCount, failCount);
    }

    /**
     * AI 분석 결과로 Schedule 생성 → 저장 → ScheduleCreatedEvent 발행.
     * 반복일정인 경우 RecurrenceRule도 함께 생성한다.
     * aiStatus 완료 전환은 ScheduleEventHandler(reminder 도메인)에서 수행한다.
     *
     * 참고: ScheduleCreatedEvent는 scheduleId가 필수이므로 save 후 id가 할당된 시점에서
     * 이벤트를 등록해야 한다. saveAndPublishEvents 패턴은 save→reconstitute 과정에서
     * 이벤트가 소실되므로, 여기서는 수동으로 save → 이벤트 등록 → 발행한다.
     */
    private Schedule createAndSaveSchedule(ScheduleAiAnalysisRequestedEvent event,
                                            AiScheduleAnalysis analysis,
                                            TokenUsage tokenUsage) {
        // OffsetDateTime → 저장용 LocalDate/LocalTime 변환
        // 종일 일정은 사용자가 인지한 "날짜" 자체가 의미이므로 타임존 환산을 건너뛴다.
        boolean isAllDay = Boolean.TRUE.equals(analysis.isAllDay());
        LocalDate startDate = toStorageDate(analysis.startDateTime(), isAllDay);
        LocalTime startTime = isAllDay ? null : toUtcTime(analysis.startDateTime());
        LocalDate endDate = toStorageDate(analysis.endDateTime(), isAllDay);
        LocalTime endTime = isAllDay ? null : toUtcTime(analysis.endDateTime());

        // Schedule 도메인 객체 생성 (originalText 포함, AI 생성 경로는 parentScheduleId=null)
        // analysis.colorTag()는 OpenAiAdapter에서 EColorTag.normalize()로 hex 정규화 완료된 값 (Phase 78).
        Schedule schedule = Schedule.create(
                event.getUserId(), analysis.title(), analysis.scheduleType(),
                analysis.isAllDay(), analysis.isTimeInferred(),
                startDate, startTime, endDate, endTime,
                analysis.location(), analysis.latitude(), analysis.longitude(),
                analysis.colorTag(), analysis.isRecurring(), event.getNaturalText());

        // AI 처리 시작 상태
        schedule.startAiProcessing();

        // 저장 → id 할당
        Schedule saved = saveSchedulePort.save(schedule);

        // id가 할당된 시점에서 ScheduleCreatedEvent 등록 + 발행
        // 1차 게이트: 일정 시작 시각이 현재 시각 이하이면 reminder 전체를 비운다 (Phase 74).
        //   reminder 도메인의 ScheduleEventHandler/GenerateAiRemindService에서 OpenAI 호출 자체를 건너뛰며,
        //   여기서도 페이로드를 빈 리스트로 두어 일관성을 유지한다.
        // 2차 방어: 미래 일정이라도 AI 응답에 과거 remindAt이 섞여 있을 경우를 대비해 한 번 더 필터링.
        LocalDateTime nowForReminders = LocalDateTime.now(clock);
        LocalTime startTimeForCheck = startTime != null ? startTime : LocalTime.MIDNIGHT;
        LocalDateTime scheduleStart = LocalDateTime.of(startDate, startTimeForCheck);
        List<AiReminderData> reminders;
        if (!scheduleStart.isAfter(nowForReminders)) {
            reminders = List.of();
        } else {
            reminders = analysis.reminders() != null
                    ? analysis.reminders().stream()
                            .filter(r -> r.remindAt() == null || !r.remindAt().isBefore(nowForReminders))
                            .toList()
                    : List.of();
        }
        saved.registerCreatedEvent(reminders, tokenUsage);
        saved.getDomainEvents().forEach(eventPublisher::publishEvent);
        saved.clearDomainEvents();

        // 반복일정인 경우 RecurrenceRule 생성/저장
        // monthly/yearly 4필드(Phase 75)는 Port 의 AiScheduleAnalysis 에서 그대로 패스스루.
        // 실제 OpenAI 응답 매핑·방어 매핑은 OpenAiAdapter(P75-5)에서 수행한다.
        // Phase 84-3: AI 비결정성 방어선 — dtstart(사용자 타임존 날짜) 기준으로 monthly/yearly
        // patternFields 정합성 보정. yearMonth/monthDay는 사용자 타임존 의미이므로
        // saved.startDate(UTC)가 아닌 analysis.startDateTime().toLocalDate()(user-tz)를 진실원으로 삼는다.
        if (Boolean.TRUE.equals(analysis.isRecurring()) && analysis.recurrencePattern() != null) {
            LocalDate userTzStartDate = analysis.startDateTime() != null
                    ? analysis.startDateTime().toLocalDate()
                    : startDate;
            RecurrencePatternAligner.Aligned aligned = RecurrencePatternAligner.align(
                    userTzStartDate, analysis.recurrencePattern(),
                    analysis.monthDay(), analysis.monthWeek(),
                    analysis.monthWeekday(), analysis.yearMonth());
            if (aligned.changed()) {
                log.info("AI startDate↔pattern 정합성 보정: requestId={} pattern={} startDate={} "
                                + "before=[yearMonth={}, monthDay={}, monthWeek={}, monthWeekday={}] "
                                + "after=[yearMonth={}, monthDay={}, monthWeek={}, monthWeekday={}]",
                        event.getRequestId(), analysis.recurrencePattern(), userTzStartDate,
                        analysis.yearMonth(), analysis.monthDay(),
                        analysis.monthWeek(), analysis.monthWeekday(),
                        aligned.yearMonth(), aligned.monthDay(),
                        aligned.monthWeek(), aligned.monthWeekday());
            }
            RecurrenceRule rule = RecurrenceRule.create(
                    saved.getId(), analysis.recurrencePattern(),
                    analysis.days(), analysis.intervalDays(), analysis.repeatEndDate(),
                    aligned.monthDay(), aligned.monthWeek(),
                    aligned.monthWeekday(), aligned.yearMonth());
            saveRecurrenceRulePort.save(rule);
        }

        return saved;
    }

    /**
     * AI 분석 실패 시 Redis FAILED 상태 전이.
     */
    private void handleFailure(ScheduleAiAnalysisRequestedEvent event, Exception ex) {
        log.error("AI 분석 실패: requestId={}, error={}", event.getRequestId(), ex.getMessage(), ex);

        try {
            // Redis FAILED 상태 업데이트 (PROCESSING → FAILED CAS)
            aiTaskTrackingPort.failRequest(
                    event.getUserId(), event.getRequestId(), ex.getMessage());
        } catch (Exception redisEx) {
            log.error("Redis FAILED 상태 업데이트 실패: requestId={}", event.getRequestId(), redisEx);
        }
    }

    /**
     * AI 응답 OffsetDateTime을 저장용 LocalDate로 변환한다.
     *
     * <p>종일 일정(isAllDay=true): 오프셋을 무시하고 원본 날짜를 그대로 사용한다.
     * AI는 "사용자 타임존 오프셋의 자정"(예: 2026-04-27T00:00:00+09:00)으로 반환하는데,
     * 이를 UTC로 환산 후 날짜만 추출하면 전날(일요일)로 shift되는 off-by-one 버그를 회피한다.
     *
     * <p>시간 지정 일정: UTC로 환산한 뒤 날짜를 추출한다(기존 동작 유지).
     */
    private LocalDate toStorageDate(OffsetDateTime odt, boolean isAllDay) {
        if (odt == null) return null;
        if (isAllDay) {
            return odt.toLocalDate();
        }
        return odt.withOffsetSameInstant(ZoneOffset.UTC).toLocalDate();
    }

    private LocalTime toUtcTime(OffsetDateTime odt) {
        if (odt == null) return null;
        return odt.withOffsetSameInstant(ZoneOffset.UTC).toLocalTime();
    }
}
