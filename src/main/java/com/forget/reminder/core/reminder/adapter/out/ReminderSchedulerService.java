package com.forget.reminder.core.reminder.adapter.out;

import com.forget.reminder.core.reminder.application.port.out.ScheduleReminderPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.SimpleScheduleBuilder;
import org.quartz.SimpleTrigger;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.impl.matchers.GroupMatcher;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.Set;
import java.util.UUID;

/**
 * Quartz Scheduler를 통한 리마인드 알림 스케줄링 어댑터.
 * 비반복일정: SimpleTrigger (절대 시각 기반 1회 발화)
 * 반복일정: 인스턴스별 SimpleTrigger (배치 Job이 remindOffset → remindAt 변환 후 동적 등록)
 * 리마인드 취소: Job 삭제 (반복일정은 prefix 매칭으로 일괄 삭제)
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReminderSchedulerService implements ScheduleReminderPort {

    private final Scheduler scheduler;

    static final String JOB_PREFIX = "reminder-";
    static final String TRIGGER_PREFIX = "trigger-reminder-";
    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ISO_LOCAL_DATE;

    // --- JobKey/TriggerKey 네이밍 유틸 (contract test 대상) ---

    static String jobName(UUID reminderId) {
        return JOB_PREFIX + reminderId;
    }

    static String triggerName(UUID reminderId) {
        return TRIGGER_PREFIX + reminderId;
    }

    static String recurringJobName(UUID reminderId, LocalDate instanceDate) {
        return JOB_PREFIX + reminderId + "-" + instanceDate.format(DATE_FORMATTER);
    }

    static String recurringTriggerName(UUID reminderId, LocalDate instanceDate) {
        return TRIGGER_PREFIX + reminderId + "-" + instanceDate.format(DATE_FORMATTER);
    }

    static String recurringJobPrefix(UUID reminderId) {
        return JOB_PREFIX + reminderId + "-";
    }

    // 동일 reminderId 재호출 시 기존 Job/Trigger를 replace하므로 멱등 (Phase 65 보강, 사유: outer tx 롤백 + 이벤트 재처리 시 중복 등록 방지)
    @Override
    public void scheduleReminder(UUID reminderId, UUID userId,
                                  LocalDateTime remindAt, String channel) {
        try {
            JobDetail jobDetail = JobBuilder.newJob(ReminderJob.class)
                    .withIdentity(jobName(reminderId))
                    .usingJobData("reminderId", reminderId.toString())
                    .usingJobData("userId", userId.toString())
                    .usingJobData("channel", channel)
                    .storeDurably()
                    .build();

            Date triggerTime = Date.from(remindAt.toInstant(ZoneOffset.UTC));

            SimpleTrigger trigger = TriggerBuilder.newTrigger()
                    .withIdentity(triggerName(reminderId))
                    .startAt(triggerTime)
                    .withSchedule(SimpleScheduleBuilder.simpleSchedule()
                            .withMisfireHandlingInstructionFireNow())
                    .build();

            scheduler.scheduleJob(jobDetail, Set.<Trigger>of(trigger), true);
            log.info("리마인드 스케줄 등록: reminderId={}, remindAt={}, channel={}",
                    reminderId, remindAt, channel);
        } catch (SchedulerException e) {
            log.error("리마인드 스케줄 등록 실패: reminderId={}, error={}", reminderId, e.getMessage(), e);
            throw new IllegalStateException("Quartz 스케줄 등록 실패", e);
        }
    }

    @Override
    public void cancelReminder(UUID reminderId) {
        try {
            boolean deleted = scheduler.deleteJob(JobKey.jobKey(jobName(reminderId)));
            if (deleted) {
                log.info("리마인드 스케줄 취소: reminderId={}", reminderId);
            } else {
                log.debug("취소할 리마인드 스케줄 없음: reminderId={}", reminderId);
            }
        } catch (SchedulerException e) {
            log.error("리마인드 스케줄 취소 실패: reminderId={}, error={}", reminderId, e.getMessage(), e);
        }
    }

    @Override
    public boolean isScheduled(UUID reminderId) {
        try {
            return scheduler.checkExists(JobKey.jobKey(jobName(reminderId)));
        } catch (SchedulerException e) {
            log.error("리마인드 스케줄 확인 실패: reminderId={}", reminderId, e);
            return false;
        }
    }

    // 동일 reminderId+instanceDate 재호출 시 기존 Job/Trigger를 replace하므로 멱등 (Phase 65 보강)
    @Override
    public void scheduleRecurringReminder(UUID reminderId, LocalDate instanceDate,
                                           UUID userId, LocalDateTime remindAt, String channel) {
        try {
            JobDetail jobDetail = JobBuilder.newJob(ReminderJob.class)
                    .withIdentity(recurringJobName(reminderId, instanceDate))
                    .usingJobData("reminderId", reminderId.toString())
                    .usingJobData("userId", userId.toString())
                    .usingJobData("channel", channel)
                    .usingJobData("instanceDate", instanceDate.format(DATE_FORMATTER))
                    .storeDurably()
                    .build();

            Date triggerTime = Date.from(remindAt.toInstant(ZoneOffset.UTC));

            SimpleTrigger trigger = TriggerBuilder.newTrigger()
                    .withIdentity(recurringTriggerName(reminderId, instanceDate))
                    .startAt(triggerTime)
                    .withSchedule(SimpleScheduleBuilder.simpleSchedule()
                            .withMisfireHandlingInstructionFireNow())
                    .build();

            scheduler.scheduleJob(jobDetail, Set.<Trigger>of(trigger), true);
            log.info("반복일정 리마인드 스케줄 등록: reminderId={}, instanceDate={}, remindAt={}, channel={}",
                    reminderId, instanceDate, remindAt, channel);
        } catch (SchedulerException e) {
            log.error("반복일정 리마인드 스케줄 등록 실패: reminderId={}, instanceDate={}, error={}",
                    reminderId, instanceDate, e.getMessage(), e);
            throw new IllegalStateException("Quartz 반복일정 스케줄 등록 실패", e);
        }
    }

    @Override
    public boolean isRecurringReminderScheduled(UUID reminderId, LocalDate instanceDate) {
        try {
            return scheduler.checkExists(JobKey.jobKey(recurringJobName(reminderId, instanceDate)));
        } catch (SchedulerException e) {
            log.error("반복일정 리마인드 스케줄 확인 실패: reminderId={}, instanceDate={}",
                    reminderId, instanceDate, e);
            return false;
        }
    }

    @Override
    public void cancelAllRecurringReminders(UUID reminderId) {
        String prefix = recurringJobPrefix(reminderId);

        try {
            Set<JobKey> allJobKeys = scheduler.getJobKeys(GroupMatcher.anyGroup());
            int deletedCount = 0;

            for (JobKey jobKey : allJobKeys) {
                if (jobKey.getName().startsWith(prefix)) {
                    scheduler.deleteJob(jobKey);
                    deletedCount++;
                }
            }

            if (deletedCount > 0) {
                log.info("반복일정 리마인드 스케줄 일괄 취소: reminderId={}, 삭제 건수={}",
                        reminderId, deletedCount);
            } else {
                log.debug("취소할 반복일정 리마인드 스케줄 없음: reminderId={}", reminderId);
            }
        } catch (SchedulerException e) {
            log.error("반복일정 리마인드 스케줄 일괄 취소 실패: reminderId={}, error={}",
                    reminderId, e.getMessage(), e);
        }
    }

    @Override
    public void cancelRecurringReminder(UUID reminderId, LocalDate instanceDate) {
        try {
            boolean deleted = scheduler.deleteJob(JobKey.jobKey(recurringJobName(reminderId, instanceDate)));
            if (deleted) {
                log.info("반복일정 인스턴스 리마인드 취소: reminderId={}, instanceDate={}",
                        reminderId, instanceDate);
            } else {
                log.debug("취소할 반복일정 인스턴스 리마인드 없음: reminderId={}, instanceDate={}",
                        reminderId, instanceDate);
            }
        } catch (SchedulerException e) {
            log.error("반복일정 인스턴스 리마인드 취소 실패: reminderId={}, instanceDate={}, error={}",
                    reminderId, instanceDate, e.getMessage(), e);
        }
    }

    @Override
    public void cancelRecurringRemindersAfterDate(UUID reminderId, LocalDate afterDate) {
        String prefix = recurringJobPrefix(reminderId);

        try {
            Set<JobKey> allJobKeys = scheduler.getJobKeys(GroupMatcher.anyGroup());
            int deletedCount = 0;

            for (JobKey jobKey : allJobKeys) {
                if (jobKey.getName().startsWith(prefix)) {
                    String datePart = jobKey.getName().substring(prefix.length());
                    LocalDate instanceDate = LocalDate.parse(datePart, DATE_FORMATTER);
                    if (instanceDate.isAfter(afterDate)) {
                        scheduler.deleteJob(jobKey);
                        deletedCount++;
                    }
                }
            }

            if (deletedCount > 0) {
                log.info("반복일정 범위 이후 리마인드 일괄 취소: reminderId={}, afterDate={}, 삭제 건수={}",
                        reminderId, afterDate, deletedCount);
            } else {
                log.debug("취소할 반복일정 범위 이후 리마인드 없음: reminderId={}, afterDate={}",
                        reminderId, afterDate);
            }
        } catch (SchedulerException e) {
            log.error("반복일정 범위 이후 리마인드 일괄 취소 실패: reminderId={}, afterDate={}, error={}",
                    reminderId, afterDate, e.getMessage(), e);
        }
    }
}
