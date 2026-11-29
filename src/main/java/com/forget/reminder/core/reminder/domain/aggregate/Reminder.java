package com.forget.reminder.core.reminder.domain.aggregate;

import com.forget.common.domain.BaseDomain;
import com.forget.common.exception.type.CommonException;
import com.forget.reminder.api.event.ReminderFiredEvent;
import com.forget.reminder.core.reminder.domain.type.EReminderChannel;
import com.forget.reminder.core.reminder.domain.type.EReminderLanguage;
import com.forget.reminder.core.reminder.domain.type.EReminderType;
import com.forget.reminder.core.reminder.domain.type.ReminderErrorCode;
import lombok.EqualsAndHashCode;
import lombok.Getter;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * 리마인더 Aggregate Root.
 * 일정에 대한 알림을 관리한다.
 *
 * - AI 추천 리마인드: push 또는 phone_call 채널, 토글 가능
 * - 커스텀 리마인드: push 채널만 허용, 토글 불가 (삭제만 가능)
 * - 비반복일정: remind_at (절대시각) 사용
 * - 반복일정: remind_offset (시작시간 대비 분 단위 오프셋) 사용
 */
@Getter
@EqualsAndHashCode(onlyExplicitlyIncluded = true, callSuper = false)
public class Reminder extends BaseDomain {

    // === Identity 필드 (불변) ===
    @EqualsAndHashCode.Include
    private final UUID id;

    private final UUID scheduleId;

    /**
     * 이벤트 idempotency key — 같은 이벤트(또는 사용자 액션)로부터 생성된 reminder는
     * 동일 eventId를 가져 DB UNIQUE 제약으로 중복 저장을 방지한다.
     */
    private final UUID eventId;

    // === 상태 필드 (가변 — 도메인 메서드를 통해서만 변경) ===
    private LocalDateTime remindAt;
    private Integer remindOffset;
    private String reason;
    private String reasonShort;
    private EReminderType type;
    private EReminderChannel channel;
    private Boolean isEnabled;
    private Boolean isFirstOnly;
    private String messageTitle;
    private String messageBody;
    /**
     * 리마인더 본문/TTS 언어 — 생성 시점에 감지되어 저장된다 (Reminder 생성 이후 불변).
     * Twilio TwiML {@code <Say>}의 voice/language가 이 값 기반으로 동적 선택된다.
     */
    private EReminderLanguage language;

    private Reminder(
            UUID id,
            UUID scheduleId,
            UUID eventId,
            LocalDateTime remindAt,
            Integer remindOffset,
            String reason,
            String reasonShort,
            EReminderType type,
            EReminderChannel channel,
            Boolean isEnabled,
            Boolean isFirstOnly,
            String messageTitle,
            String messageBody,
            EReminderLanguage language,
            Long version,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            LocalDateTime deletedAt
    ) {
        super(version, createdAt, updatedAt, deletedAt);
        this.id = id;
        this.scheduleId = scheduleId;
        this.eventId = eventId;
        this.remindAt = remindAt;
        this.remindOffset = remindOffset;
        this.reason = reason;
        this.reasonShort = reasonShort;
        this.type = type;
        this.channel = channel;
        this.isEnabled = isEnabled;
        this.isFirstOnly = isFirstOnly;
        this.messageTitle = messageTitle;
        this.messageBody = messageBody;
        this.language = language;
    }

    /**
     * AI 추천 리마인드 생성 — 비반복일정용 (절대시각).
     */
    public static Reminder createAi(UUID scheduleId, LocalDateTime remindAt,
                                     String reason, EReminderChannel channel,
                                     String reasonShort, Boolean isFirstOnly,
                                     String messageTitle, String messageBody,
                                     UUID eventId, EReminderLanguage language) {
        validateAiMessageFields(channel, messageTitle, messageBody, reasonShort);
        java.util.Objects.requireNonNull(eventId, "eventId는 필수입니다.");
        java.util.Objects.requireNonNull(language, "language는 필수입니다.");
        return new Reminder(
                null, scheduleId, eventId, remindAt, null,
                reason, reasonShort, EReminderType.AI_RECOMMENDED, channel, true,
                isFirstOnly != null ? isFirstOnly : false,
                messageTitle, messageBody, language,
                null, null, null, null
        );
    }

    /**
     * AI 추천 리마인드 생성 — 반복일정용 (오프셋).
     */
    public static Reminder createAiWithOffset(UUID scheduleId, Integer remindOffset,
                                               String reason, EReminderChannel channel,
                                               String reasonShort, Boolean isFirstOnly,
                                               String messageTitle, String messageBody,
                                               UUID eventId, EReminderLanguage language) {
        validateAiMessageFields(channel, messageTitle, messageBody, reasonShort);
        java.util.Objects.requireNonNull(eventId, "eventId는 필수입니다.");
        java.util.Objects.requireNonNull(language, "language는 필수입니다.");
        return new Reminder(
                null, scheduleId, eventId, null, remindOffset,
                reason, reasonShort, EReminderType.AI_RECOMMENDED, channel, true,
                isFirstOnly != null ? isFirstOnly : false,
                messageTitle, messageBody, language,
                null, null, null, null
        );
    }

    /**
     * AI 추천 리마인드 메시지 필드 방어선 (이중화).
     * Service/Handler 단계에서 fallback이 적용된 후 최종 안전장치로 호출된다.
     * - PUSH 채널: messageTitle은 반드시 non-blank (PHONE_CALL은 항상 null 허용)
     * - messageBody / reasonShort: 채널과 무관하게 non-blank 필수
     */
    private static void validateAiMessageFields(EReminderChannel channel,
                                                 String messageTitle,
                                                 String messageBody,
                                                 String reasonShort) {
        if (channel == EReminderChannel.PUSH && (messageTitle == null || messageTitle.isBlank())) {
            throw new IllegalArgumentException(
                    "AI 리마인더 messageTitle은 PUSH 채널에서 필수입니다.");
        }
        if (messageBody == null || messageBody.isBlank()) {
            throw new IllegalArgumentException(
                    "AI 리마인더 messageBody는 필수입니다.");
        }
        if (reasonShort == null || reasonShort.isBlank()) {
            throw new IllegalArgumentException(
                    "AI 리마인더 reasonShort는 필수입니다.");
        }
    }

    /**
     * 커스텀 리마인드 생성 — push 채널만 허용.
     * messageTitle/messageBody는 생성 시점에 확정 저장되어 발송 시점에 그대로 사용된다 (D04.2).
     */
    public static Reminder createCustom(UUID scheduleId, LocalDateTime remindAt,
                                         String messageTitle, String messageBody,
                                         UUID eventId, EReminderLanguage language) {
        validateCustomMessageFields(messageTitle, messageBody);
        java.util.Objects.requireNonNull(eventId, "eventId는 필수입니다.");
        java.util.Objects.requireNonNull(language, "language는 필수입니다.");
        return new Reminder(
                null, scheduleId, eventId, remindAt, null,
                null, null, EReminderType.CUSTOM, EReminderChannel.PUSH, true,
                false, messageTitle, messageBody, language,
                null, null, null, null
        );
    }

    /**
     * 커스텀 리마인드 생성 — 반복일정용 (오프셋, push 채널만 허용).
     * messageTitle/messageBody는 생성 시점에 확정 저장되어 발송 시점에 그대로 사용된다 (D04.2).
     */
    public static Reminder createCustomWithOffset(UUID scheduleId, Integer remindOffset,
                                                   String messageTitle, String messageBody,
                                                   UUID eventId, EReminderLanguage language) {
        validateCustomMessageFields(messageTitle, messageBody);
        java.util.Objects.requireNonNull(eventId, "eventId는 필수입니다.");
        java.util.Objects.requireNonNull(language, "language는 필수입니다.");
        return new Reminder(
                null, scheduleId, eventId, null, remindOffset,
                null, null, EReminderType.CUSTOM, EReminderChannel.PUSH, true,
                false, messageTitle, messageBody, language,
                null, null, null, null
        );
    }

    /**
     * 커스텀 리마인더 메시지 필드 방어선 — D04.2 메시지 확정 규칙 시행.
     * messageTitle/messageBody는 PUSH 채널 고정이므로 둘 다 non-blank 필수.
     */
    private static void validateCustomMessageFields(String messageTitle, String messageBody) {
        if (messageTitle == null || messageTitle.isBlank()) {
            throw new IllegalArgumentException("커스텀 리마인더 messageTitle은 필수입니다.");
        }
        if (messageBody == null || messageBody.isBlank()) {
            throw new IllegalArgumentException("커스텀 리마인더 messageBody는 필수입니다.");
        }
    }

    /**
     * 이벤트 idempotency key 파생 — 한 이벤트로 N건의 reminder를 저장할 때
     * 각 reminder마다 결정적(deterministic) UUID를 부여한다.
     * 이벤트 재처리 시 동일 인덱스 → 동일 UUID가 생성되어 UNIQUE 제약으로 자동 dedupe.
     */
    public static UUID deriveEventId(UUID parentEventId, int index) {
        return UUID.nameUUIDFromBytes(
                (parentEventId.toString() + ":" + index).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 복원 팩토리 메서드 — DB → 도메인 객체 재구성.
     */
    public static Reminder reconstitute(
            UUID id,
            UUID scheduleId,
            UUID eventId,
            LocalDateTime remindAt,
            Integer remindOffset,
            String reason,
            String reasonShort,
            EReminderType type,
            EReminderChannel channel,
            Boolean isEnabled,
            Boolean isFirstOnly,
            String messageTitle,
            String messageBody,
            EReminderLanguage language,
            Long version,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            LocalDateTime deletedAt
    ) {
        return new Reminder(
                id, scheduleId, eventId, remindAt, remindOffset,
                reason, reasonShort, type, channel, isEnabled,
                isFirstOnly, messageTitle, messageBody, language,
                version, createdAt, updatedAt, deletedAt
        );
    }

    /**
     * AI 추천 리마인드 활성화/비활성화 — 커스텀 알림은 토글 불가.
     * 클라이언트가 요청한 isEnabled 값을 그대로 반영한다.
     */
    public void setEnabled(boolean isEnabled) {
        if (this.type == EReminderType.CUSTOM) {
            throw new CommonException(ReminderErrorCode.NOT_AI_REMINDER);
        }
        this.isEnabled = isEnabled;
    }

    /**
     * 리마인드 발화 이벤트 등록.
     */
    public void fire(UUID userId) {
        registerEvent(ReminderFiredEvent.of(this.id, this.scheduleId, userId, this.channel));
    }

    /**
     * Soft Delete — 삭제 이벤트와 함께 처리.
     */
    @Override
    public void softDelete(LocalDateTime now) {
        super.softDelete(now);
    }

    /**
     * AI 추천 리마인드인지 판단.
     */
    public boolean isAiRecommended() {
        return this.type == EReminderType.AI_RECOMMENDED;
    }

    /**
     * 전화 채널인지 판단.
     */
    public boolean isPhoneCall() {
        return this.channel == EReminderChannel.PHONE_CALL;
    }

    /**
     * 활성화 상태인지 판단.
     */
    public boolean isActive() {
        return this.isEnabled && !isDeleted();
    }
}
