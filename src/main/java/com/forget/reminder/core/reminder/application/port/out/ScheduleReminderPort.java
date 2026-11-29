package com.forget.reminder.core.reminder.application.port.out;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Quartz 리마인드 알림 스케줄링 포트.
 * 구현체: ReminderSchedulerService (adapter/out/)
 */
public interface ScheduleReminderPort {

    /**
     * 리마인드 알림 스케줄링 — SimpleTrigger (절대 시각 기반).
     *
     * @param reminderId 리마인더 ID
     * @param userId     사용자 ID
     * @param remindAt   알림 시각 (UTC)
     * @param channel    알림 채널 (push / phone_call)
     */
    void scheduleReminder(UUID reminderId, UUID userId, LocalDateTime remindAt, String channel);

    /**
     * 리마인드 알림 취소 — Job 및 연관 Trigger 삭제.
     *
     * @param reminderId 리마인더 ID
     */
    void cancelReminder(UUID reminderId);

    /**
     * 리마인드 스케줄 존재 여부 확인.
     *
     * @param reminderId 리마인더 ID
     * @return 스케줄이 존재하면 true
     */
    boolean isScheduled(UUID reminderId);

    // --- 반복일정 인스턴스별 Trigger 관리 ---

    /**
     * 반복일정 인스턴스별 리마인드 알림 스케줄링.
     * Job/Trigger identity: reminder-{reminderId}-{yyyy-MM-dd} / trigger-reminder-{reminderId}-{yyyy-MM-dd}
     *
     * @param reminderId   리마인더 ID
     * @param instanceDate 반복 인스턴스 날짜
     * @param userId       사용자 ID
     * @param remindAt     알림 시각 (UTC)
     * @param channel      알림 채널 (push / phone_call)
     */
    void scheduleRecurringReminder(UUID reminderId, LocalDate instanceDate,
                                    UUID userId, LocalDateTime remindAt, String channel);

    /**
     * 반복일정 인스턴스별 Trigger 존재 여부 확인.
     *
     * @param reminderId   리마인더 ID
     * @param instanceDate 반복 인스턴스 날짜
     * @return 해당 인스턴스의 Trigger가 이미 등록되어 있으면 true
     */
    boolean isRecurringReminderScheduled(UUID reminderId, LocalDate instanceDate);

    /**
     * 특정 리마인더의 모든 반복 인스턴스 Trigger 일괄 삭제.
     * prefix 매칭으로 reminder-{reminderId}-* 패턴의 모든 Job을 삭제한다.
     *
     * @param reminderId 리마인더 ID
     */
    void cancelAllRecurringReminders(UUID reminderId);

    /**
     * 특정 인스턴스 날짜의 반복일정 Trigger 취소.
     * Job identity: reminder-{reminderId}-{yyyy-MM-dd}
     *
     * @param reminderId   리마인더 ID
     * @param instanceDate 취소할 인스턴스 날짜
     */
    void cancelRecurringReminder(UUID reminderId, LocalDate instanceDate);

    /**
     * 특정 날짜 이후의 반복일정 인스턴스 Trigger 일괄 취소.
     * prefix 매칭 후 날짜 비교로 afterDate 이후(exclusive) 인스턴스만 삭제한다.
     *
     * @param reminderId 리마인더 ID
     * @param afterDate  이 날짜 이후의 트리거를 취소 (이 날짜는 포함하지 않음)
     */
    void cancelRecurringRemindersAfterDate(UUID reminderId, LocalDate afterDate);
}
