package com.forget.schedule.api.event;

import com.forget.common.domain.vo.TokenUsage;
import com.forget.common.dto.SelfValidating;
import com.forget.schedule.api.dto.AiReminderData;
import com.forget.schedule.api.type.ECreationMode;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.Getter;

import java.util.List;
import java.util.UUID;

/**
 * 일정 생성 이벤트.
 * 수신: reminder (AI 리마인드 생성 + Quartz Trigger 등록)
 * 수신: analytics (AiCostLog: NATURAL은 parse/remind/color_tag 3건, MANUAL은 remind 1건)
 *
 * api/ 패키지에 위치하여 다른 도메인에서 참조 가능.
 */
@Getter
public class ScheduleCreatedEvent extends SelfValidating<ScheduleCreatedEvent> {

    @NotNull(message = "scheduleId는 필수 값입니다.")
    private final UUID scheduleId;

    @NotNull(message = "userId는 필수 값입니다.")
    private final UUID userId;

    private final List<AiReminderData> aiReminders;

    /**
     * delete+create 경유로 생성된 Schedule의 원본(삭제된) Schedule id.
     * 신규 생성 경로에서는 null, 수정 경로(P53 delete+create)에서는 old schedule id를 담는다.
     * analytics 핸들러가 이 값을 기준으로 "수정에 의한 재생성"을 구분한다.
     */
    private final UUID parentScheduleId;

    /**
     * 이벤트 idempotency key — 이벤트 발행 시 1회 생성되어 직렬화/역직렬화 시 보존된다.
     * 이벤트 재처리(RetryFailedEventsJob) 시 동일 UUID가 유지되어 reminder 중복 생성을 DB UNIQUE 제약으로 방지한다.
     */
    @NotNull(message = "eventId는 필수 값입니다.")
    private final UUID eventId;

    /**
     * Schedule 생성 경로 (NATURAL/MANUAL).
     * analytics가 AiCostLog 기록 종류를 결정하고, reminder가 catch 환불 호출 시 schedule provider에서 모드를 분기 판단한다.
     */
    @NotNull(message = "creationMode는 필수 값입니다.")
    private final ECreationMode creationMode;

    /**
     * 통합 분석(analyzeNaturalLanguage) 호출의 토큰 사용량 (Phase 76).
     * <p>NATURAL 자연어 등록 경로에서, 단일 호출에서 생성되는 여러 일정 중 **첫 번째 일정의 이벤트에만**
     * 전체 usage가 부여되고 나머지 일정에는 null이 부여된다 (단일 호출의 토큰을 분할해 기록할 수 없으므로).</p>
     * <p>analytics가 본 필드를 받아 PARSE/REMIND AiCostLog의 inputTokens/outputTokens로 기록한다.</p>
     * <p>nullable — MANUAL 등록, ICS import, 멀티 일정 중 두 번째 이후 일정에서는 null.</p>
     */
    private final TokenUsage tokenUsage;

    @Builder
    private ScheduleCreatedEvent(UUID scheduleId, UUID userId,
                                 List<AiReminderData> aiReminders, UUID parentScheduleId,
                                 UUID eventId, ECreationMode creationMode,
                                 TokenUsage tokenUsage) {
        this.scheduleId = scheduleId;
        this.userId = userId;
        this.aiReminders = aiReminders;
        this.parentScheduleId = parentScheduleId;
        this.eventId = eventId;
        this.creationMode = creationMode;
        this.tokenUsage = tokenUsage;
        this.validateSelf();
    }

    public static ScheduleCreatedEvent of(UUID scheduleId, UUID userId, UUID eventId) {
        return ScheduleCreatedEvent.builder()
                .scheduleId(scheduleId)
                .userId(userId)
                .eventId(eventId)
                .creationMode(ECreationMode.NATURAL)
                .build();
    }

    public static ScheduleCreatedEvent of(UUID scheduleId, UUID userId,
                                          List<AiReminderData> aiReminders, UUID eventId) {
        return ScheduleCreatedEvent.builder()
                .scheduleId(scheduleId)
                .userId(userId)
                .aiReminders(aiReminders)
                .eventId(eventId)
                .creationMode(ECreationMode.NATURAL)
                .build();
    }

    /**
     * parentScheduleId를 포함한 팩토리 — delete+create 경유 생성 경로에서 사용.
     */
    public static ScheduleCreatedEvent of(UUID scheduleId, UUID userId,
                                          List<AiReminderData> aiReminders, UUID parentScheduleId,
                                          UUID eventId) {
        return ScheduleCreatedEvent.builder()
                .scheduleId(scheduleId)
                .userId(userId)
                .aiReminders(aiReminders)
                .parentScheduleId(parentScheduleId)
                .eventId(eventId)
                .creationMode(ECreationMode.NATURAL)
                .build();
    }

    /**
     * creationMode를 명시한 팩토리 — Schedule.registerCreatedEvent()가 자기 모드(NATURAL/MANUAL)를 실어 보낸다.
     * 자연어/ICS/delete+create 경로는 자동으로 NATURAL, D02.4 수동 등록 경로는 MANUAL.
     */
    public static ScheduleCreatedEvent of(UUID scheduleId, UUID userId,
                                          List<AiReminderData> aiReminders, UUID parentScheduleId,
                                          UUID eventId, ECreationMode creationMode) {
        return ScheduleCreatedEvent.builder()
                .scheduleId(scheduleId)
                .userId(userId)
                .aiReminders(aiReminders)
                .parentScheduleId(parentScheduleId)
                .eventId(eventId)
                .creationMode(creationMode)
                .build();
    }

    /**
     * tokenUsage 까지 명시한 팩토리 (Phase 76) — 통합 분석 호출의 토큰 사용량을 첫 번째 일정 이벤트에 실어 전달.
     */
    public static ScheduleCreatedEvent of(UUID scheduleId, UUID userId,
                                          List<AiReminderData> aiReminders, UUID parentScheduleId,
                                          UUID eventId, ECreationMode creationMode,
                                          TokenUsage tokenUsage) {
        return ScheduleCreatedEvent.builder()
                .scheduleId(scheduleId)
                .userId(userId)
                .aiReminders(aiReminders)
                .parentScheduleId(parentScheduleId)
                .eventId(eventId)
                .creationMode(creationMode)
                .tokenUsage(tokenUsage)
                .build();
    }

    /**
     * AI 리마인더 데이터가 존재하는지 확인 (1개 이상).
     * null(데이터 미제공)과 빈 리스트(AI가 "리마인더 불필요" 판단)를 구분한다.
     */
    public boolean hasAiReminders() {
        return aiReminders != null && !aiReminders.isEmpty();
    }

    /**
     * AI가 명시적으로 "리마인더 불필요"로 판단한 경우 (빈 리스트 반환).
     * null(데이터 미제공)과 구분하여, 빈 리스트면 AI 재호출 없이 COMPLETED 처리해야 한다.
     */
    public boolean isAiRemindersEmpty() {
        return aiReminders != null && aiReminders.isEmpty();
    }
}
