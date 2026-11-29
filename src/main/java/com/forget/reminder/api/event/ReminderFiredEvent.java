package com.forget.reminder.api.event;

import com.forget.common.dto.SelfValidating;
import com.forget.reminder.core.reminder.domain.type.EReminderChannel;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.Getter;

import java.util.UUID;

/**
 * 리마인드 발화 이벤트.
 * 수신: external (FCM 푸시 발송 또는 VoIP Push 전화 알림 — 채널별 분기)
 * 수신: analytics (ReminderFiredEvent 기록)
 *
 * api/ 패키지에 위치하여 다른 도메인에서 참조 가능.
 */
@Getter
public class ReminderFiredEvent extends SelfValidating<ReminderFiredEvent> {

    @NotNull(message = "reminderId는 필수 값입니다.")
    private final UUID reminderId;

    @NotNull(message = "scheduleId는 필수 값입니다.")
    private final UUID scheduleId;

    @NotNull(message = "userId는 필수 값입니다.")
    private final UUID userId;

    @NotNull(message = "channel은 필수 값입니다.")
    private final EReminderChannel channel;

    @Builder
    private ReminderFiredEvent(UUID reminderId, UUID scheduleId, UUID userId, EReminderChannel channel) {
        this.reminderId = reminderId;
        this.scheduleId = scheduleId;
        this.userId = userId;
        this.channel = channel;
        this.validateSelf();
    }

    public static ReminderFiredEvent of(UUID reminderId, UUID scheduleId, UUID userId, EReminderChannel channel) {
        return ReminderFiredEvent.builder()
                .reminderId(reminderId)
                .scheduleId(scheduleId)
                .userId(userId)
                .channel(channel)
                .build();
    }
}
