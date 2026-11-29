package com.forget.reminder.core.reminder.adapter.out;

import com.forget.reminder.core.reminder.application.port.out.LoadReminderPort;
import com.forget.reminder.core.reminder.application.port.out.ReminderFcmPort;
import com.forget.reminder.core.reminder.application.port.out.ReminderVoipPort;
import com.forget.reminder.core.reminder.application.port.out.SaveReminderPort;
import com.forget.reminder.core.reminder.domain.aggregate.Reminder;
import com.forget.reminder.core.reminder.domain.type.EReminderChannel;
import com.forget.schedule.api.ScheduleProvider;
import com.forget.user.api.UserProvider;
import lombok.extern.slf4j.Slf4j;
import org.quartz.Job;
import org.quartz.JobDataMap;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;

import java.util.UUID;

/**
 * Quartz 리마인드 발송 Job.
 * Quartz Job은 Spring Bean이 아니므로 Setter 주입을 사용한다 (생성자 주입 불가).
 *
 * 실행 흐름:
 * 1. JobDataMap에서 reminderId, userId, channel 추출
 * 2. Reminder 조회 (활성 상태 확인)
 * 3. 조용한 시간 판정 → 차단 시 스킵
 * 4. 채널별 분기: push → FCM, phone_call → VoIP Push
 * 5. ReminderFiredEvent 발행
 */
@Slf4j
public class ReminderJob implements Job {

    private LoadReminderPort loadReminderPort;
    private SaveReminderPort saveReminderPort;
    private UserProvider userProvider;
    private ScheduleProvider scheduleProvider;
    private ReminderFcmPort reminderFcmPort;
    private ReminderVoipPort reminderVoipPort;
    private ApplicationEventPublisher eventPublisher;

    @Autowired
    public void setLoadReminderPort(LoadReminderPort loadReminderPort) {
        this.loadReminderPort = loadReminderPort;
    }

    @Autowired
    public void setSaveReminderPort(SaveReminderPort saveReminderPort) {
        this.saveReminderPort = saveReminderPort;
    }

    @Autowired
    public void setUserProvider(UserProvider userProvider) {
        this.userProvider = userProvider;
    }

    @Autowired
    public void setScheduleProvider(ScheduleProvider scheduleProvider) {
        this.scheduleProvider = scheduleProvider;
    }

    @Autowired
    public void setReminderFcmPort(ReminderFcmPort reminderFcmPort) {
        this.reminderFcmPort = reminderFcmPort;
    }

    @Autowired
    public void setReminderVoipPort(ReminderVoipPort reminderVoipPort) {
        this.reminderVoipPort = reminderVoipPort;
    }

    @Autowired
    public void setEventPublisher(ApplicationEventPublisher eventPublisher) {
        this.eventPublisher = eventPublisher;
    }

    @Override
    public void execute(JobExecutionContext context) throws JobExecutionException {
        JobDataMap dataMap = context.getJobDetail().getJobDataMap();
        UUID reminderId = UUID.fromString(dataMap.getString("reminderId"));
        UUID userId = UUID.fromString(dataMap.getString("userId"));
        String channel = dataMap.getString("channel");

        log.info("ReminderJob 실행: reminderId={}, userId={}, channel={}", reminderId, userId, channel);

        // 1. Reminder 조회 + 활성 상태 확인
        Reminder reminder = loadReminderPort.loadById(reminderId).orElse(null);
        if (reminder == null || !reminder.isActive()) {
            log.info("비활성 또는 삭제된 리마인더, 스킵: reminderId={}", reminderId);
            return;
        }

        // 1-1. 삭제된 일정 가드 — 고아 리마인더 발송 방지.
        // 존재 확인 자체가 실패하면(예: DB 일시 장애) fail-CLOSED 로 발송을 중단하고
        // JobExecutionException(refire=true) 로 Quartz misfire 정책에 재시도를 위임한다.
        // (관대한 catch 로 발송을 진행하면 일시 장애가 deleted 일정 오발송으로 이어진다.)
        try {
            if (!scheduleProvider.existsById(reminder.getScheduleId())) {
                log.warn("일정이 삭제됨, 리마인드 스킵: reminderId={}, scheduleId={}", reminderId, reminder.getScheduleId());
                return;
            }
        } catch (Exception ex) {
            log.error("일정 존재 확인 실패, 발송 중단(재시도): reminderId={}, scheduleId={}, error={}",
                    reminderId, reminder.getScheduleId(), ex.getMessage(), ex);
            throw new JobExecutionException(ex, true);
        }

        // 2. 조용한 시간 판정
        if (userProvider.isInQuietTime(userId)) {
            log.info("조용한 시간대, 알림 스킵: reminderId={}, userId={}", reminderId, userId);
            return;
        }

        // 3. 채널별 분기
        EReminderChannel reminderChannel = EReminderChannel.valueOf(channel);
        UUID scheduleId = reminder.getScheduleId();

        // 사전 저장된 메시지(AI 추천 시 OpenAI가 생성)를 우선 사용. 없으면 어댑터가 폴백 처리.
        String preBuiltTitle = reminder.getMessageTitle();
        String preBuiltBody = reminder.getMessageBody();

        try {
            switch (reminderChannel) {
                case PUSH -> {
                    reminderFcmPort.sendPushNotification(userId, reminderId, scheduleId, preBuiltTitle, preBuiltBody);
                    log.info("푸시 알림 발송 완료: reminderId={}", reminderId);
                }
                case PHONE_CALL -> {
                    try {
                        reminderVoipPort.sendVoipPush(userId, reminderId, scheduleId,
                                reminder.getReasonShort(), reminder.getMessageBody(),
                                reminder.getLanguage());
                        log.info("VoIP 전화 알림 발송 완료: reminderId={}", reminderId);
                    } catch (Exception voipEx) {
                        log.error("VoIP 발송 실패, FCM 푸시로 폴백: reminderId={}, error={}", reminderId, voipEx.getMessage(), voipEx);
                        reminderFcmPort.sendPushNotification(userId, reminderId, scheduleId, preBuiltTitle, preBuiltBody);
                        log.info("VoIP 폴백 FCM 푸시 발송 완료: reminderId={}", reminderId);
                    }
                }
            }
        } catch (Exception ex) {
            log.error("알림 발송 최종 실패: reminderId={}, channel={}, error={}", reminderId, channel, ex.getMessage(), ex);
            return;
        }

        // 4. ReminderFiredEvent 발행
        reminder.fire(userId);
        reminder.getDomainEvents().forEach(eventPublisher::publishEvent);
        reminder.clearDomainEvents();
    }
}
