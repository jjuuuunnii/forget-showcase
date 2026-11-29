package com.forget.reminder.core.reminder.application.port.out;

import com.forget.reminder.core.reminder.domain.type.EReminderLanguage;
import com.forget.schedule.api.dto.ScheduleDetailDto;

import java.util.UUID;

/**
 * VoIP 전화 알림 발송 포트.
 * 구현체는 external/voip/ 패키지에 위치.
 */
public interface ReminderVoipPort {

    /**
     * 사용자에게 VoIP Push 전화 알림 발송.
     * PhoneCallLog 생성(status=INITIATED→RINGING) 후 FCM data message로 VoIP Push 전송.
     * 30초 타임아웃 스케줄링 포함.
     *
     * <p>{@code preBuiltCallLabel}은 인커밍콜 UI에 표시할 짧은 부제(reason_short 등)이며,
     * null/blank이면 어댑터가 일정 정보 기반으로 폴백 라벨을 생성한다.
     * {@code ttsScript}는 TwiML {@code <Say>}로 재생할 TTS 스크립트로,
     * Reminder 생성 시점에 사전 확정된 {@code messageBody}가 전달된다.
     * null/blank이면 어댑터가 일정 정보 기반으로 폴백 스크립트를 조립한다.
     *
     * <p>{@code language}에 따라 Twilio TwiML {@code <Say>}의 voice/language가 동적으로 선택된다
     * (KO → Polly.Seoyeon-Neural/ko-KR, EN → Polly.Joanna-Neural/en-US).
     *
     * @param userId            대상 사용자 ID
     * @param reminderId        리마인더 ID
     * @param scheduleId        일정 ID
     * @param preBuiltCallLabel 인커밍콜 UI 표시용 짧은 라벨 (nullable, AI 추천 시 사전 생성)
     * @param ttsScript         TTS 스크립트 (nullable) — Reminder.messageBody
     * @param language          TTS 음성 언어 — Reminder.language (KO/EN)
     */
    void sendVoipPush(UUID userId, UUID reminderId, UUID scheduleId,
                      String preBuiltCallLabel, String ttsScript,
                      EReminderLanguage language);

    /**
     * 신규 가입 유저 환영 전화 발신 (Phase 120).
     *
     * <p>{@link #sendVoipPush}와 달리 일정/리마인더에 종속되지 않는 단독 발신이다.
     * {@code reminderId}/{@code scheduleId} 없이 PhoneCallLog를 생성하며(reminderId=null),
     * 어댑터는 일정 정보를 조회하지 않고 정적 TTS 스크립트로 통화를 구성한다.
     *
     * <p>발신 전제: 해당 사용자의 {@code (VOIP)} active 디바이스 identity가 등록되어 있어야 한다
     * (앱 첫 진입 INT4 이후). identity가 비어 있으면 어댑터가 예외를 던지며,
     * 호출 측(환영 전화 핸들러)은 선점한 플래그를 release하여 다음 진입 시 재시도하게 한다.
     *
     * @param userId    대상 사용자 ID
     * @param callLabel 인커밍콜 UI 표시용 짧은 라벨 (reason_short, 예: "환영합니다")
     * @param ttsScript TwiML {@code <Say>}로 재생할 정적 환영 TTS 스크립트
     * @param language  TTS 음성 언어 (KO/EN)
     */
    void sendWelcomeCall(UUID userId, String callLabel, String ttsScript, EReminderLanguage language);

    /**
     * Telnyx WebRTC/SIP 세션 생성 — 사용자가 전화를 수락한 후 호출.
     *
     * <p>{@code preBuiltTtsScript}가 있으면 그 값을 그대로 TTS 스크립트로 사용하고,
     * null/blank이면 일정 정보 + {@code reminderReason}을 {@code TtsMessageBuilder}로 조립하여 폴백한다.
     * Telnyx 응답의 call_control_id를 PhoneCallLog에 저장하여 이후 통화 제어(hangup 등)에 사용한다.
     *
     * @param callLogId         PhoneCallLog ID (call_control_id 저장 대상)
     * @param userId            대상 사용자 ID
     * @param schedule          일정 상세 정보 (제목, 날짜, 시간, 장소)
     * @param reminderReason    AI 리마인드 사유 (폴백 조립 시 사용)
     * @param preBuiltTtsScript AI 추천 시 사전 생성된 TTS 스크립트 (nullable)
     */
    void createCallSession(UUID callLogId, UUID userId, ScheduleDetailDto schedule,
                           String reminderReason, String preBuiltTtsScript);

    /**
     * Telnyx 통화 세션 종료 — 사용자가 통화를 종료한 후 호출.
     * PhoneCallLog에서 call_control_id를 조회하여 Telnyx hangup API를 호출한다.
     * call_control_id가 null이면 스킵 (stub 시절 데이터 호환).
     *
     * @param callLogId PhoneCallLog ID
     */
    void hangupCallSession(UUID callLogId);

}
