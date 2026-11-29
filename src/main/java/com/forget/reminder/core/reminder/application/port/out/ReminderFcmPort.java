package com.forget.reminder.core.reminder.application.port.out;

import java.util.UUID;

/**
 * FCM 푸시 알림 발송 포트.
 * 구현체는 external/fcm/ 패키지에 위치 (P4-2에서 구현).
 */
public interface ReminderFcmPort {

    /**
     * 사용자에게 리마인드 푸시 알림 발송.
     *
     * <p>{@code preBuiltTitle}/{@code preBuiltBody}는 AI 추천 시점에 사전 생성되어 Reminder에 저장된 메시지로,
     * 둘 중 하나라도 비어 있으면 어댑터가 기존 Schedule 기반 조립 로직으로 폴백한다 (커스텀 리마인더 등 대응).
     *
     * @param userId        대상 사용자 ID
     * @param reminderId    리마인더 ID
     * @param scheduleId    일정 ID
     * @param preBuiltTitle 사전 저장된 푸시 제목 (nullable)
     * @param preBuiltBody  사전 저장된 푸시 본문 (nullable)
     */
    void sendPushNotification(UUID userId, UUID reminderId, UUID scheduleId,
                              String preBuiltTitle, String preBuiltBody);
}
