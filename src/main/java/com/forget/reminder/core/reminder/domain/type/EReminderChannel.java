package com.forget.reminder.core.reminder.domain.type;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 리마인더 알림 채널.
 * 커스텀 알림은 PUSH만 허용, PHONE_CALL은 AI 추천 전용.
 */
@Getter
@RequiredArgsConstructor
public enum EReminderChannel {

    PUSH("푸시 알림"),
    PHONE_CALL("전화 알림");

    private final String description;
}
