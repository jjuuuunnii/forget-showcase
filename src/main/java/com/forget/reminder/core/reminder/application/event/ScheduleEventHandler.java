package com.forget.reminder.core.reminder.application.event;

import com.forget.common.annotation.bean.AsyncTransactionalEventListener;
import com.forget.common.application.port.out.AiTaskTrackingPort;
import com.forget.common.utility.LanguageDetector;
import com.forget.reminder.core.reminder.application.port.in.command.GenerateAiRemindCommand;
import com.forget.reminder.core.reminder.application.port.in.result.GenerateAiRemindResult;
import com.forget.reminder.core.reminder.application.port.in.usecase.GenerateAiRemindUseCase;
import com.forget.reminder.core.reminder.application.port.out.CheckReminderPort;
import com.forget.reminder.core.reminder.application.port.out.LoadReminderPort;
import com.forget.reminder.core.reminder.application.port.out.SaveReminderPort;
import com.forget.reminder.core.reminder.application.port.out.ScheduleReminderPort;
import com.forget.reminder.core.reminder.domain.aggregate.Reminder;
import com.forget.reminder.core.reminder.domain.policy.QuietHoursReminderPolicy;
import com.forget.reminder.core.reminder.domain.type.EReminderChannel;
import com.forget.reminder.core.reminder.domain.type.EReminderLanguage;
import com.forget.external.ai.AiRemind;
import com.forget.schedule.api.ScheduleProvider;
import com.forget.schedule.api.dto.AiReminderData;
import com.forget.schedule.api.dto.ScheduleDetailDto;
import com.forget.schedule.api.event.AiSchedulingRemindersPlannedEvent;
import com.forget.schedule.api.event.RecurrenceInstanceDeletedEvent;
import com.forget.schedule.api.event.RecurrenceRangeTruncatedEvent;
import com.forget.schedule.api.event.ScheduleCreatedEvent;
import com.forget.schedule.api.event.ScheduleDeletedEvent;
import com.forget.user.api.UserProvider;
import com.forget.user.api.dto.QuietHoursDto;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import org.springframework.dao.DataIntegrityViolationException;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

/**
 * Schedule 도메인 이벤트 수신 핸들러.
 * ScheduleCreated → AI 리마인드 생성 (수정 경로도 delete+create이므로 동일 핸들러 경유)
 * ScheduleDeleted → 리마인더 삭제 (this_and_future 분할의 기존 마스터 정리 포함)
 * RecurrenceInstanceDeleted / RecurrenceRangeTruncated → 반복일정 관련 Quartz/리마인더 정리
 */
@Slf4j
@Component("reminderScheduleEventHandler")
@RequiredArgsConstructor
public class ScheduleEventHandler {

    /** reasonShort 최대 길이 (10자) — 인커밍콜/UI 라벨 용도. */
    private static final int REASON_SHORT_MAX_LENGTH = 10;

    private final GenerateAiRemindUseCase generateAiRemindUseCase;
    private final CheckReminderPort checkReminderPort;
    private final LoadReminderPort loadReminderPort;
    private final SaveReminderPort saveReminderPort;
    private final ScheduleReminderPort scheduleReminderPort;
    private final ScheduleProvider scheduleProvider;
    private final UserProvider userProvider;
    private final AiTaskTrackingPort aiTaskTrackingPort;
    private final Clock clock;

    /**
     * 일정 생성 → 이벤트의 aiReminders 데이터로 직접 Reminder 생성.
     * AI 호출은 CreateScheduleService에서 이미 수행되었으므로, 여기서는 결과만 저장한다.
     * D02.2 ICS import 시에도 이 핸들러가 호출되며, Redis task가 존재하면 COMPLETED로 갱신한다.
     */
    @AsyncTransactionalEventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onScheduleCreated(ScheduleCreatedEvent event) {
        // 멱등성 보장 — 동일 이벤트의 첫 번째 derived UUID로 이미 리마인더가 생성되었으면 스킵
        // event.getEventId()는 원본 이벤트 UUID이고, DB에 저장되는 것은 deriveEventId(eventId, index)이므로
        // 첫 번째 derived UUID(index=0)로 재처리 여부를 판단한다.
        UUID firstDerivedEventId = Reminder.deriveEventId(event.getEventId(), 0);
        if (checkReminderPort.existsByEventId(firstDerivedEventId)) {
            log.info("이미 해당 이벤트로 리마인더가 존재합니다. 스킵: scheduleId={}, eventId={}",
                    event.getScheduleId(), event.getEventId());
            scheduleProvider.completeAiRemind(event.getScheduleId());
            completeTaskIfExists(event.getUserId(), event.getScheduleId());
            return;
        }

        if (event.isAiRemindersEmpty()) {
            // AI가 명시적으로 "리마인더 불필요"로 판단한 경우 (빈 리스트 반환) → AI 재호출 없이 COMPLETED 처리
            log.info("AI가 리마인더 불필요로 판단 (빈 리스트), COMPLETED 처리: scheduleId={}", event.getScheduleId());
            scheduleProvider.completeAiRemind(event.getScheduleId());
            completeTaskIfExists(event.getUserId(), event.getScheduleId());
            return;
        }

        if (!event.hasAiReminders()) {
            // AI 리마인더 데이터가 null인 경우 (D03.3 this_only 등) → AI 리마인드 직접 생성
            log.info("AI 리마인더 데이터 없음(null), AI 리마인드 생성 시작: scheduleId={}", event.getScheduleId());
            GenerateAiRemindResult result = generateAiRemindUseCase.execute(
                    GenerateAiRemindCommand.of(event.getScheduleId(), event.getUserId()));
            // P103-5 — 12종 layout raw JSON 을 schedule.ai_blocks 에 부여. blocksJson 이 null 이면
            // ProviderImpl 가 graceful no-op 으로 처리한다 (OpenAI 분기 / blocks 부재 / 직렬화 실패).
            scheduleProvider.attachAiBlocks(
                    event.getScheduleId(), result.aiBlocksJson(), LocalDateTime.now(clock));
            scheduleProvider.completeAiRemind(event.getScheduleId());
            completeTaskIfExists(event.getUserId(), event.getScheduleId());
            return;
        }

        // 반복일정 여부/시작시각을 미리 조회 — 반복일정이면 remindAt을 offset(분)으로 변환해 저장한다.
        // AI analyze 프롬프트는 반복일정도 "첫 회차 기준 remindAt 절대값"을 반환하므로,
        // 반복일정 리마인더는 서버가 offset으로 재계산해 회차별 Quartz 트리거 생성에 사용한다.
        ScheduleDetailDto scheduleDetail = scheduleProvider.getScheduleDetail(event.getScheduleId());
        boolean isRecurring = Boolean.TRUE.equals(scheduleDetail.isRecurring());
        LocalDateTime scheduleStart = toScheduleStart(scheduleDetail);
        String scheduleTitle = scheduleDetail.title();

        // 1차 게이트(Phase 74) — 일정 시작 시각이 현재 시각 이하이면 reminder 저장/Quartz 등록을 모두 건너뛴다.
        // 과거 일정에는 리마인드 의미가 없으며, 페이로드에 비어있지 않은 aiReminders가 들어와도 안전망으로 차단.
        if (!scheduleStart.isAfter(LocalDateTime.now(clock))) {
            log.info("일정 시작 시각이 과거(또는 현재)이므로 reminder 저장/Quartz 등록 생략: scheduleId={}, scheduleStart={}",
                    event.getScheduleId(), scheduleStart);
            scheduleProvider.completeAiRemind(event.getScheduleId());
            completeTaskIfExists(event.getUserId(), event.getScheduleId());
            return;
        }
        // 언어 결정 — User.language(SYSTEM/EN/KO) 우선, SYSTEM이면 일정 제목/원문으로 감지 폴백.
        // Reminder 전체 row에 동일 값 적용. TwiML <Say voice/language> 결정에 사용된다.
        String userLangPref = userProvider.getLanguagePreference(event.getUserId());
        EReminderLanguage language = EReminderLanguage.valueOf(
                LanguageDetector.resolve(userLangPref, scheduleTitle, scheduleDetail.originalText()));

        // P118-5: 조용한 시간 shift 가드 — 비반복 리마인더 발송 예정 시각이 조용한 구간이면 quiet-end 로 이동.
        // 루프 진입 전 1회 조회 후 재사용(@Cacheable). 반복일정은 P118-6 배치에서 처리하므로 여기선 비반복만.
        QuietHoursDto quietHours = userProvider.getQuietHours(event.getUserId());

        int savedCount = 0;
        int reminderIndex = 0;
        try {
            for (AiReminderData data : event.getAiReminders()) {
                EReminderChannel channel;
                if (data.channel() == null) {
                    log.warn("AI 응답에 channel이 null입니다. 기본값 PUSH 적용: scheduleId={}", event.getScheduleId());
                    channel = EReminderChannel.PUSH;
                } else {
                    channel = EReminderChannel.valueOf(data.channel().toUpperCase());
                }

                // remindAt/remindOffset 양쪽 null 방어 — 유령 리마인더 저장 방지
                if (data.remindAt() == null && data.remindOffset() == null) {
                    log.warn("AI 응답에 remindAt/remindOffset 모두 null입니다. 해당 리마인더 스킵: scheduleId={}, reason={}",
                            event.getScheduleId(), data.reason());
                    continue;
                }

                // AI 메시지 필드 blank 방어 — blank이면 schedule title 기반 폴백 + 경고 로깅
                ResolvedAiMessage resolved = resolveAiMessage(
                        channel, data.messageTitle(), data.messageBody(), data.reasonShort(),
                        scheduleTitle, event.getScheduleId(), data.reason(), language);

                // derived UUID — 이벤트 재처리 시 동일 인덱스 → 동일 eventId로 UNIQUE 제약 dedupe
                UUID derivedEventId = Reminder.deriveEventId(event.getEventId(), reminderIndex++);

                Reminder reminder;
                if (isRecurring) {
                    Integer offsetMinutes = resolveRecurringOffset(data, scheduleStart, event.getScheduleId());
                    if (offsetMinutes == null) {
                        continue;
                    }
                    reminder = Reminder.createAiWithOffset(
                            event.getScheduleId(), offsetMinutes,
                            data.reason(), channel,
                            resolved.reasonShort(), null, resolved.messageTitle(), resolved.messageBody(),
                            derivedEventId, language);
                } else if (data.remindAt() != null) {
                    LocalDateTime effectiveRemindAt = resolveQuietShift(data.remindAt(), scheduleStart, quietHours);
                    if (effectiveRemindAt == null) {
                        log.info("조용한 시간 shift 결과가 일정 시작 초과 — 비반복 리마인더 drop: scheduleId={}, origRemindAt={}",
                                event.getScheduleId(), data.remindAt());
                        continue;
                    }
                    reminder = Reminder.createAi(
                            event.getScheduleId(), effectiveRemindAt,
                            data.reason(), channel,
                            resolved.reasonShort(), null, resolved.messageTitle(), resolved.messageBody(),
                            derivedEventId, language);
                } else {
                    reminder = Reminder.createAiWithOffset(
                            event.getScheduleId(), data.remindOffset(),
                            data.reason(), channel,
                            resolved.reasonShort(), null, resolved.messageTitle(), resolved.messageBody(),
                            derivedEventId, language);
                }

                Reminder saved;
                try {
                    saved = saveReminderPort.save(reminder);
                } catch (DataIntegrityViolationException ex) {
                    // UNIQUE INDEX idx_reminders_event_id 위반 — 이벤트 재처리 시 이미 저장된 reminder
                    log.warn("리마인더 중복 저장 스킵 (eventId UNIQUE 위반): scheduleId={}, derivedEventId={}, error={}",
                            event.getScheduleId(), derivedEventId, ex.getMessage());
                    continue;
                }
                savedCount++;

                // Quartz Trigger 등록 — remindAt(절대시각)이 있고 미래 시각인 경우에만
                if (saved.getRemindAt() != null) {
                    if (saved.getRemindAt().isBefore(LocalDateTime.now(clock))) {
                        log.warn("AI 응답의 remindAt이 과거 시각입니다. Quartz 트리거 미등록: scheduleId={}, remindAt={}",
                                event.getScheduleId(), saved.getRemindAt());
                    } else {
                        scheduleReminderPort.scheduleReminder(
                                saved.getId(), event.getUserId(),
                                saved.getRemindAt(), channel.name());
                    }
                }
            }
        } catch (Exception ex) {
            log.error("onScheduleCreated 리마인더 저장 중 실패: scheduleId={}, savedCount={}, error={}",
                    event.getScheduleId(), savedCount, ex.getMessage(), ex);
            aiTaskTrackingPort.failTask(event.getUserId(), event.getScheduleId(), ex.getMessage());
            // MANUAL 모드일 때만 환불 (NATURAL은 schedule provider에서 no-op).
            // 환불 실패는 원본 예외 propagation을 막지 않도록 try/catch로 흡수.
            try {
                scheduleProvider.failManualScheduleAiRemindWithRefund(event.getScheduleId());
            } catch (Exception refundEx) {
                log.error("환불 호출 실패 (별개 트랜잭션): scheduleId={}, error={}",
                        event.getScheduleId(), refundEx.getMessage(), refundEx);
                // 환불 실패는 원본 throw에 영향 주지 않음 — failed_events 재처리 시
                // ScheduleProvider의 도메인 가드(aiStatus FAILED 멱등)로 환불 자체는 1회만
            }
            throw ex;
        }

        // AI 리마인드 생성 완료 → aiStatus를 COMPLETED로 전환
        scheduleProvider.completeAiRemind(event.getScheduleId());
        completeTaskIfExists(event.getUserId(), event.getScheduleId());

        log.info("ScheduleCreatedEvent 처리 완료: scheduleId={}, reminderCount={}",
                event.getScheduleId(), event.getAiReminders().size());
    }

    /**
     * 일정 삭제 → 모든 리마인더 삭제.
     *
     * 처리 순서 (Phase 71 / 다중 방어선):
     *   1) (먼저) 활성 reminder soft-delete + save → DB 정합을 우선 확보 (commit 보장).
     *   2) (나중) 모든 reminder ID(soft-deleted 포함)의 Quartz Trigger 취소.
     *      try/catch 로 부분 실패를 흡수 — Quartz 잔여 트리거가 살아 있어도
     *      ReminderJob 의 isActive() 가드(deletedAt IS NULL fail-CLOSED)가
     *      발사 시점에 발송을 차단한다 (이중 안전망).
     *
     * 멱등성 — 재시도/중복 수신 안전. 같은 ScheduleDeletedEvent 가 RetryFailedEventsJob 또는
     * UserDeletedEvent→Schedule→Reminder 2-hop cascade 중 재발행되어도,
     * 이미 soft-delete 된 reminder 는 loadByScheduleId(@SQLRestriction) 에서 제외되어 save 루프에서 건드리지 않고,
     * Quartz cancelReminder 는 이미 제거된 trigger 에 대해 no-op 으로 동작한다.
     */
    @AsyncTransactionalEventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onScheduleDeleted(ScheduleDeletedEvent event) {
        // (1) 활성 reminder soft-delete + save 를 먼저 수행 — DB 정합 우선 확보
        List<Reminder> activeReminders = loadReminderPort.loadByScheduleId(event.getScheduleId());
        LocalDateTime now = LocalDateTime.now(clock);
        for (Reminder reminder : activeReminders) {
            reminder.softDelete(now);
            saveReminderPort.save(reminder);
        }

        // (2) Quartz Trigger 취소를 후순위로 수행 — 부분 실패는 try/catch 로 흡수.
        //     실패 시 ReminderJob.isActive() 가드가 다음 fire 시점에 발송을 차단한다.
        List<UUID> allReminderIds = loadReminderPort.loadAllIdsByScheduleIdIncludingDeleted(event.getScheduleId());
        int quartzCancelledCount = 0;
        int quartzFailedCount = 0;
        for (UUID reminderId : allReminderIds) {
            try {
                scheduleReminderPort.cancelReminder(reminderId);
                scheduleReminderPort.cancelAllRecurringReminders(reminderId);
                quartzCancelledCount++;
            } catch (Exception ex) {
                quartzFailedCount++;
                log.error("Quartz Trigger 정리 실패(다음 fire 시 isActive 가드로 차단됨): scheduleId={}, reminderId={}, error={}",
                        event.getScheduleId(), reminderId, ex.getMessage(), ex);
            }
        }

        log.info("ScheduleDeletedEvent 처리 완료: scheduleId={}, softDeletedCount={}, quartzCancelledCount={}, quartzFailedCount={}",
                event.getScheduleId(), activeReminders.size(), quartzCancelledCount, quartzFailedCount);
    }

    /**
     * Redis task가 존재하면 COMPLETED로 갱신하는 헬퍼 (원자적 CAS).
     * D02.2 ICS import 등에서 Redis task가 선행 생성된 경우에만 동작.
     */
    private void completeTaskIfExists(UUID userId, UUID scheduleId) {
        aiTaskTrackingPort.completeTask(userId, scheduleId);
    }

    /**
     * D02.1v2 — Claude 단일 호출이 산출한 reminders[] 를 Reminder Aggregate 로 영속 + Quartz 등록.
     *
     * <p>schedule 도메인의 {@code AiSchedulingEventHandlerV2}({@link com.forget.schedule.core.schedule.application.event}) 가
     * Schedule + RecurrenceRule + aiBlocks 영속을 마친 직후 {@link AiSchedulingRemindersPlannedEvent} 를
     * 발행하면 본 핸들러가 수신해 Reminder 영속을 위임받는다. ArchUnit 룰("core 패키지 간 직접 참조 금지")
     * 때문에 schedule/core 가 SaveReminderPort 를 직접 import 할 수 없어 이벤트로 분리.</p>
     *
     * <p>멱등성: 동일 scheduleId 로 이미 reminder 가 영속되어 있으면 스킵 (재처리 안전).</p>
     *
     * <p><b>완료 신호(P110-4)</b>: v1 {@code onScheduleCreated} 와 동일하게, <b>모든 종료 경로</b>에서
     * {@link #completeV2AiProcessing} 로 DB {@code ai_status} 를 COMPLETED 로 전이하고(자연어/수동 v2 공통),
     * 자연어 v2(requestId 보유)는 Redis Request 도 COMPLETED 로 전이한다. schedule 측 v2 핸들러는
     * {@code startAiProcessing()}(PROCESSING)까지만 수행하므로, 본 hop 이 완료 전이를 책임지지 않으면
     * DB ai_status 가 영구 PROCESSING 으로 남는다.</p>
     */
    @AsyncTransactionalEventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onAiSchedulingRemindersPlanned(AiSchedulingRemindersPlannedEvent event) {
        // 멱등성 가드 — 이미 해당 schedule 의 reminder 가 영속되어 있으면 스킵 (완료 전이는 거쳐 간다)
        if (!loadReminderPort.loadByScheduleId(event.getScheduleId()).isEmpty()) {
            log.info("이미 reminder 가 영속된 schedule, v2 reminders 영속 스킵: scheduleId={}", event.getScheduleId());
            completeV2AiProcessing(event);
            return;
        }

        List<AiRemind> reminders = event.getReminders();
        if (reminders == null || reminders.isEmpty()) {
            log.info("v2 reminders 페이로드 비어있음, no-op: scheduleId={}", event.getScheduleId());
            completeV2AiProcessing(event);
            return;
        }

        LocalDateTime now = LocalDateTime.now(clock);

        // 과거 일정 게이트 — 일정 시작이 현재 이하이면 reminder 생성/Quartz 모두 생략 (v1 정책 재사용)
        if (event.getScheduleStartUtc() != null && !event.getScheduleStartUtc().isAfter(now)) {
            log.info("v2 일정 시작 시각이 과거(또는 현재), reminder 영속 생략: scheduleId={}, scheduleStart={}",
                    event.getScheduleId(), event.getScheduleStartUtc());
            completeV2AiProcessing(event);
            return;
        }

        EReminderLanguage language;
        try {
            language = EReminderLanguage.valueOf(event.getLanguage());
        } catch (IllegalArgumentException ex) {
            log.warn("알 수 없는 language, 영속 생략: scheduleId={}, language={}",
                    event.getScheduleId(), event.getLanguage());
            completeV2AiProcessing(event);
            return;
        }

        boolean isRecurring = Boolean.TRUE.equals(event.getIsRecurring());

        // v1 onScheduleCreated 와 동일한 blank 메시지 폴백을 위해 schedule title 을 확보한다.
        // 이벤트 페이로드에는 title 이 없으므로 Provider 로 조회(v1 경로와 동일 소스).
        String scheduleTitle = scheduleProvider.getScheduleDetail(event.getScheduleId()).title();

        // P118-5: 조용한 시간 shift 가드 (v2 비반복 경로). 루프 진입 전 1회 조회 후 재사용(@Cacheable).
        QuietHoursDto quietHours = userProvider.getQuietHours(event.getUserId());

        int savedCount = 0;
        for (AiRemind ai : reminders) {
            try {
                EReminderChannel channel = parseV2Channel(ai.channel());
                if (channel == null) {
                    log.warn("v2 알 수 없는 channel, 스킵: scheduleId={}, channel={}",
                            event.getScheduleId(), ai.channel());
                    continue;
                }

                LocalDateTime remindAtUtc = ai.remindAt() != null ? ai.remindAt().toLocalDateTime() : null;

                // 비반복인데 절대시각이 과거이면 스킵
                if (!isRecurring && remindAtUtc != null && remindAtUtc.isBefore(now)) {
                    log.warn("v2 AI remindAt 과거, 스킵: scheduleId={}, remindAt={}",
                            event.getScheduleId(), remindAtUtc);
                    continue;
                }

                // AI 메시지 필드 blank 방어 — v1 onScheduleCreated 와 동일 폴백 적용
                // (PUSH messageTitle 기본값, messageBody→schedule title, reasonShort→title 절단).
                // Claude 가 reason_short 를 누락해도 reminder 가 생성되도록 보장(주 버그 원인②-b 방어선).
                ResolvedAiMessage resolved = resolveAiMessage(
                        channel, ai.messageTitle(), ai.messageBody(), ai.reasonShort(),
                        scheduleTitle, event.getScheduleId(), ai.reason(), language);

                Reminder reminder;
                if (isRecurring) {
                    if (ai.remindOffset() == null) {
                        log.warn("v2 반복 일정인데 remindOffset null, 스킵: scheduleId={}", event.getScheduleId());
                        continue;
                    }
                    reminder = Reminder.createAiWithOffset(
                            event.getScheduleId(), ai.remindOffset(),
                            ai.reason(), channel,
                            resolved.reasonShort(), null,
                            resolved.messageTitle(), resolved.messageBody(),
                            UUID.randomUUID(), language);
                } else if (remindAtUtc != null) {
                    LocalDateTime effectiveRemindAt =
                            resolveQuietShift(remindAtUtc, event.getScheduleStartUtc(), quietHours);
                    if (effectiveRemindAt == null) {
                        log.info("조용한 시간 shift 결과가 일정 시작 초과 — v2 비반복 리마인더 drop: scheduleId={}, origRemindAt={}",
                                event.getScheduleId(), remindAtUtc);
                        continue;
                    }
                    reminder = Reminder.createAi(
                            event.getScheduleId(), effectiveRemindAt,
                            ai.reason(), channel,
                            resolved.reasonShort(), null,
                            resolved.messageTitle(), resolved.messageBody(),
                            UUID.randomUUID(), language);
                } else {
                    log.warn("v2 비반복 일정인데 remindAt/Offset 모두 null, 스킵: scheduleId={}", event.getScheduleId());
                    continue;
                }

                Reminder saved = saveReminderPort.save(reminder);
                savedCount++;

                if (saved.getRemindAt() != null && !saved.getRemindAt().isBefore(now)) {
                    scheduleReminderPort.scheduleReminder(
                            saved.getId(), event.getUserId(),
                            saved.getRemindAt(), saved.getChannel().name());
                }
            } catch (IllegalArgumentException ex) {
                log.warn("v2 AI 리마인더 생성 실패, 스킵: scheduleId={}, reason={}",
                        event.getScheduleId(), ex.getMessage());
            }
        }

        completeV2AiProcessing(event);

        log.info("v2 reminders 영속 완료: scheduleId={}, savedCount={}/{}",
                event.getScheduleId(), savedCount, reminders.size());
    }

    /**
     * v2 AI 처리 완료 신호 — DB ai_status(PROCESSING → COMPLETED) + (자연어 v2면) Redis Request COMPLETED.
     *
     * <p>{@code scheduleProvider.completeAiRemind} 는 종료상태 멱등 가드가 있어 수동 v2 의 자체 완료 전이와
     * 이중 호출돼도 무해하다. {@code requestId} 는 자연어 v2 만 보유하므로(수동 v2 는 null) null 일 때
     * Redis 전이를 건너뛴다. {@code completeRequest} 도 PROCESSING→COMPLETED CAS 라 재처리에 멱등이다.</p>
     */
    private void completeV2AiProcessing(AiSchedulingRemindersPlannedEvent event) {
        scheduleProvider.completeAiRemind(event.getScheduleId());
        if (event.getRequestId() != null) {
            aiTaskTrackingPort.completeRequest(event.getUserId(), event.getRequestId());
        }
    }

    private EReminderChannel parseV2Channel(String channel) {
        if (channel == null) return null;
        return switch (channel.trim().toUpperCase()) {
            case "PUSH" -> EReminderChannel.PUSH;
            case "PHONE_CALL" -> EReminderChannel.PHONE_CALL;
            default -> null;
        };
    }

    /**
     * 반복일정 인스턴스 삭제 → 해당 인스턴스 날짜의 per-instance Quartz 트리거 취소.
     */
    @AsyncTransactionalEventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onRecurrenceInstanceDeleted(RecurrenceInstanceDeletedEvent event) {
        List<Reminder> reminders = loadReminderPort.loadByScheduleId(event.getScheduleId());

        for (Reminder reminder : reminders) {
            scheduleReminderPort.cancelRecurringReminder(reminder.getId(), event.getTargetDate());
        }

        log.info("RecurrenceInstanceDeletedEvent 처리 완료: scheduleId={}, targetDate={}, reminderCount={}",
                event.getScheduleId(), event.getTargetDate(), reminders.size());
    }

    /**
     * 반복일정 범위 절단 → newEndDate 이후 per-instance Quartz 트리거 일괄 취소.
     */
    @AsyncTransactionalEventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onRecurrenceRangeTruncated(RecurrenceRangeTruncatedEvent event) {
        cancelRecurringRemindersAfterDate(event.getScheduleId(), event.getNewEndDate());

        log.info("RecurrenceRangeTruncatedEvent 처리 완료: scheduleId={}, newEndDate={}",
                event.getScheduleId(), event.getNewEndDate());
    }

    /**
     * 특정 일정의 모든 리마인더에 대해 afterDate 이후 per-instance Quartz 트리거를 취소하는 헬퍼.
     */
    private void cancelRecurringRemindersAfterDate(UUID scheduleId, LocalDate afterDate) {
        List<Reminder> reminders = loadReminderPort.loadByScheduleId(scheduleId);
        for (Reminder reminder : reminders) {
            scheduleReminderPort.cancelRecurringRemindersAfterDate(reminder.getId(), afterDate);
        }
    }

    /**
     * ScheduleDetailDto의 시작 날짜/시간을 LocalDateTime으로 합성한다.
     * 종일 일정이거나 startTime이 null이면 00:00으로 처리.
     */
    private LocalDateTime toScheduleStart(ScheduleDetailDto detail) {
        LocalTime startTime = detail.startTime() != null ? detail.startTime() : LocalTime.MIDNIGHT;
        return LocalDateTime.of(detail.startDate(), startTime);
    }

    /**
     * P118-5 — 비반복(절대 remindAt) 리마인더에 조용한 시간 shift 정책을 적용한다 (v1/v2 공용).
     * quietHours 가 null(설정 미조회/캐시 미스)·비활성·미해당이면 원본 remindAt 그대로,
     * 조용한 구간이면 quiet-end 로 이동한 시각, 이동 결과가 일정 시작 초과면 {@code null}(호출부에서 drop) 반환.
     */
    private LocalDateTime resolveQuietShift(LocalDateTime remindAtUtc, LocalDateTime eventStartUtc,
                                            QuietHoursDto quietHours) {
        if (quietHours == null) {
            return remindAtUtc;
        }
        return QuietHoursReminderPolicy.resolve(
                        remindAtUtc, eventStartUtc,
                        quietHours.enabled(), quietHours.start(), quietHours.end(), quietHours.timezone())
                .orElse(null);
    }

    /**
     * 반복일정 리마인더의 remindOffset(분)을 결정한다.
     * 1) AI가 이미 remindOffset을 채웠으면 그 값을 그대로 사용.
     * 2) 아니라면 scheduleStart - remindAt(분)으로 계산.
     *    remindAt이 scheduleStart 이후거나 음수 오프셋이 나오면 경고 로깅 후 null 반환(해당 리마인더 스킵).
     */
    private Integer resolveRecurringOffset(AiReminderData data, LocalDateTime scheduleStart, UUID scheduleId) {
        if (data.remindOffset() != null) {
            return data.remindOffset();
        }
        if (data.remindAt() == null) {
            log.warn("반복일정 리마인더에 remindAt/remindOffset이 모두 없음. 스킵: scheduleId={}", scheduleId);
            return null;
        }
        long minutes = Duration.between(data.remindAt(), scheduleStart).toMinutes();
        if (minutes <= 0) {
            log.warn("반복일정 리마인더 remindAt이 일정 시작 이후임. 스킵: scheduleId={}, remindAt={}, scheduleStart={}",
                    scheduleId, data.remindAt(), scheduleStart);
            return null;
        }
        if (minutes > Integer.MAX_VALUE) {
            log.warn("반복일정 리마인더 offset이 Integer 범위 초과. 스킵: scheduleId={}", scheduleId);
            return null;
        }
        return (int) minutes;
    }

    /**
     * AI 응답의 messageTitle/messageBody/reasonShort가 blank이면 schedule 기반 폴백 값으로 치환.
     * 폴백이 한 번이라도 적용되면 원본 AI 응답을 warn 로그로 남긴다 (원인 진단용).
     */
    private ResolvedAiMessage resolveAiMessage(EReminderChannel channel,
                                                String originalTitle,
                                                String originalBody,
                                                String originalReasonShort,
                                                String scheduleTitle,
                                                UUID scheduleId,
                                                String reason,
                                                EReminderLanguage language) {
        String title = originalTitle;
        String body = originalBody;
        String reasonShort = originalReasonShort;
        boolean fallbackApplied = false;

        if (channel == EReminderChannel.PUSH && !StringUtils.hasText(title)) {
            title = language.defaultPushTitle();
            fallbackApplied = true;
        } else if (channel == EReminderChannel.PHONE_CALL) {
            // PHONE_CALL은 messageTitle을 항상 null로 유지 (data-model 규약)
            title = null;
        }
        if (!StringUtils.hasText(body)) {
            body = StringUtils.hasText(scheduleTitle) ? scheduleTitle : language.defaultBodyWhenNoTitle();
            fallbackApplied = true;
        }
        if (!StringUtils.hasText(reasonShort)) {
            reasonShort = truncateForReasonShort(scheduleTitle, language);
            fallbackApplied = true;
        }

        if (fallbackApplied) {
            log.warn("AI 리마인더 메시지 누락 - scheduleId={}, channel={}, lang={}, origTitle={}, origBody={}, "
                            + "origReasonShort={}, reason={}",
                    scheduleId, channel, language, originalTitle, originalBody, originalReasonShort, reason);
        }
        return new ResolvedAiMessage(title, body, reasonShort);
    }

    private String truncateForReasonShort(String text, EReminderLanguage language) {
        if (!StringUtils.hasText(text)) {
            return language.defaultReasonShort();
        }
        return text.length() > REASON_SHORT_MAX_LENGTH
                ? text.substring(0, REASON_SHORT_MAX_LENGTH)
                : text;
    }

    private record ResolvedAiMessage(String messageTitle, String messageBody, String reasonShort) {}
}
