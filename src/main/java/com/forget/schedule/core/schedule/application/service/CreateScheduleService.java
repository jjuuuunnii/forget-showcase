package com.forget.schedule.core.schedule.application.service;

import com.forget.common.application.port.out.AiTaskTrackingPort;
import com.forget.common.application.service.BaseCommandService;
import com.forget.common.domain.type.EAiTaskType;
import com.forget.common.utility.LanguageDetector;
import com.forget.schedule.api.event.ManualSchedulingRequestedEventV2;
import com.forget.schedule.api.event.ScheduleAiAnalysisRequestedEvent;
import com.forget.schedule.api.type.ECreationMode;
import com.forget.schedule.core.schedule.domain.type.EAiStatus;
import com.forget.user.api.UserProvider;
import com.forget.schedule.core.schedule.application.port.in.command.CreateScheduleCommand;
import com.forget.schedule.core.schedule.application.port.in.command.InternalCreateScheduleCommand;
import com.forget.schedule.core.schedule.application.port.in.result.CreateScheduleResult;
import com.forget.schedule.core.schedule.application.port.in.usecase.CreateScheduleUseCase;
import com.forget.schedule.core.schedule.application.port.out.SaveRecurrenceRulePort;
import com.forget.schedule.core.schedule.application.port.out.SaveSchedulePort;
import com.forget.schedule.core.schedule.domain.aggregate.Schedule;
import com.forget.schedule.core.schedule.domain.entity.RecurrenceRule;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * 일정 생성 서비스.
 *
 * <p>두 가지 생성 경로를 제공한다.</p>
 * <ul>
 *   <li><b>{@link #execute(CreateScheduleCommand)}</b> — 외부 API(D02.1)의 자연어 입력 경로.
 *       Redis PENDING 추적 생성 + {@link ScheduleAiAnalysisRequestedEvent} 발행.
 *       실제 Schedule은 {@link com.forget.schedule.core.schedule.application.event.AiAnalysisEventHandler}
 *       가 비동기로 AI 파싱 후 생성한다.</li>
 *   <li><b>{@link #executeInternal(InternalCreateScheduleCommand)}</b> — 일정 수정(D03.1) delete+create 경로 전용.
 *       구조화된 필드가 이미 병합된 상태로 전달되므로 AI 호출 없이 {@link Schedule#create} 로 즉시 저장한다.
 *       리마인더는 event에 null로 실려서, reminder 도메인의 fallback 경로가
 *       {@code GenerateAiRemindUseCase}를 호출해 새 Schedule의 최신 필드를 기반으로 AI 재추천한다.</li>
 * </ul>
 */
@Slf4j
@Service
public class CreateScheduleService extends BaseCommandService implements CreateScheduleUseCase {

    private final AiTaskTrackingPort aiTaskTrackingPort;
    private final ApplicationEventPublisher eventPublisher;
    private final SaveSchedulePort saveSchedulePort;
    private final SaveRecurrenceRulePort saveRecurrenceRulePort;
    private final UserProvider userProvider;

    public CreateScheduleService(ApplicationEventPublisher eventPublisher,
                                  AiTaskTrackingPort aiTaskTrackingPort,
                                  SaveSchedulePort saveSchedulePort,
                                  SaveRecurrenceRulePort saveRecurrenceRulePort,
                                  UserProvider userProvider) {
        super(eventPublisher);
        this.eventPublisher = eventPublisher;
        this.aiTaskTrackingPort = aiTaskTrackingPort;
        this.saveSchedulePort = saveSchedulePort;
        this.saveRecurrenceRulePort = saveRecurrenceRulePort;
        this.userProvider = userProvider;
    }

    @Override
    @Transactional
    public CreateScheduleResult execute(CreateScheduleCommand command) {
        // 1. requestId 생성
        UUID requestId = UUID.randomUUID();

        // 2. Redis에 PENDING 상태 생성
        aiTaskTrackingPort.createRequest(
                command.getAccountId(), requestId, EAiTaskType.CREATE,
                command.getNaturalText(), command.getTimezone(), command.getCurrentDatetime());

        // 3. 응답 언어 결정 — 사용자 설정(SYSTEM/EN/KO) 우선, SYSTEM이면 자연어 입력으로 자동 감지.
        //    이 값은 이벤트를 통해 AiAnalysisEventHandler → OpenAiClient의 OUTPUT LANGUAGE OVERRIDE로 전달되어
        //    AI 응답 텍스트 필드(title/reason/reason_short/message.*) 언어를 결정적으로 고정한다.
        String userLangPref = userProvider.getLanguagePreference(command.getAccountId());
        String responseLanguage = LanguageDetector.resolve(userLangPref, null, command.getNaturalText());

        // 4. ScheduleAiAnalysisRequestedEvent 발행 (비동기 핸들러에서 OpenAI 호출)
        eventPublisher.publishEvent(ScheduleAiAnalysisRequestedEvent.of(
                requestId, command.getAccountId(),
                command.getNaturalText(), command.getTimezone(), command.getCurrentDatetime(),
                responseLanguage));

        log.info("AI 분석 요청 생성: requestId={}, userId={}", requestId, command.getAccountId());

        // 5. requestId + status 즉시 반환
        return CreateScheduleResult.pending(requestId);
    }

    /**
     * 일정 수정(delete+create) 경로 전용 — 구조화된 필드를 그대로 저장.
     *
     * <p>AI 호출/크레딧 차감 없음. 호출측(UpdateScheduleService)이 이미 SCHEDULE_EDIT 크레딧을 차감했고,
     * 새 Schedule의 리마인더는 {@code ScheduleCreatedEvent}(aiReminders=null) 발행 후
     * reminder 도메인 핸들러의 null fallback 경로에서 {@code GenerateAiRemindUseCase}가
     * 새 Schedule 상태를 조회해 AI 재추천을 수행한다.</p>
     */
    @Transactional
    public CreateScheduleResult executeInternal(InternalCreateScheduleCommand command) {
        // 1. 생성 모드 결정 — old 일정의 creationMode를 SchedulePatchMerger가 패스스루(v2-origin은 MANUAL_V2로
        //    정규화). null이면 기본 NATURAL(v1)로 처리한다. (Phase 114 — v2 다운그레이드 방지)
        ECreationMode mode = command.getCreationMode() != null
                ? command.getCreationMode() : ECreationMode.NATURAL;

        // 2. Schedule 도메인 객체 생성 — parentScheduleId + creationMode + memo 주입
        Schedule schedule = Schedule.create(
                command.getAccountId(), command.getTitle(), command.getScheduleType(),
                command.getIsAllDay(), command.getIsTimeInferred(),
                command.getStartDate(), command.getStartTime(),
                command.getEndDate(), command.getEndTime(),
                command.getLocation(), command.getLatitude(), command.getLongitude(),
                command.getColorTag(), command.getIsRecurring(),
                command.getOriginalText(),
                command.getParentScheduleId(),
                mode, command.getMemo()
        );

        boolean claudeMode = mode == ECreationMode.CLAUDE_V2 || mode == ECreationMode.MANUAL_V2;

        if (claudeMode) {
            // v2 보존 경로 — Claude 비동기 리마인드/blocks 재생성.
            // CLAUDE_V2/MANUAL_V2 경로이므로 registerCreatedEvent()는 no-op(ScheduleCreatedEvent 미발행).
            schedule.startAiProcessing();                 // PENDING → PROCESSING (저장 전 전이)
            Schedule saved = saveSchedulePort.save(schedule);
            saveRecurrenceRuleIfNeeded(saved, command);

            // 응답 언어 LOCK 결정 — User.language 우선, SYSTEM이면 title/originalText 감지
            String userLangPref = userProvider.getLanguagePreference(command.getAccountId());
            String language = LanguageDetector.resolve(userLangPref, saved.getTitle(), saved.getOriginalText());
            eventPublisher.publishEvent(ManualSchedulingRequestedEventV2.of(
                    saved.getId(), saved.getUserId(), language));

            log.info("내부 경로 Schedule 생성(v2 보존): newScheduleId={}, parentScheduleId={}, userId={}, mode={}",
                    saved.getId(), command.getParentScheduleId(), command.getAccountId(), mode);

            return CreateScheduleResult.direct(saved.getId(), EAiStatus.PROCESSING);
        }

        // v1 경로(NATURAL/MANUAL) — 현행 OpenAI 리마인드 재추천 유지
        Schedule saved = saveSchedulePort.save(schedule);
        saveRecurrenceRuleIfNeeded(saved, command);

        // ScheduleCreatedEvent 등록 + 발행 — aiReminders=null로 설정하여 reminder 핸들러의
        // fallback 경로를 타도록 유도 → 새 Schedule 상태 기반 AI 재추천
        saved.registerCreatedEvent();
        saved.getDomainEvents().forEach(eventPublisher::publishEvent);
        saved.clearDomainEvents();

        log.info("내부 경로 Schedule 생성: newScheduleId={}, parentScheduleId={}, userId={}",
                saved.getId(), command.getParentScheduleId(), command.getAccountId());

        return CreateScheduleResult.direct(saved.getId(), EAiStatus.PENDING);
    }

    /**
     * 반복일정이면 RecurrenceRule을 새 schedule_id 기준 신규 레코드로 저장한다(v1/v2 분기 공유).
     *
     * <p>monthly/yearly 전용 4 필드(Phase 75)는 {@link InternalCreateScheduleCommand}가
     * {@code SchedulePatchMerger}에서 oldRule 또는 patch 값을 그대로 패스스루한 결과이다.</p>
     */
    private void saveRecurrenceRuleIfNeeded(Schedule saved, InternalCreateScheduleCommand command) {
        if (Boolean.TRUE.equals(command.getIsRecurring()) && command.getRecurrencePattern() != null) {
            RecurrenceRule rule = RecurrenceRule.create(
                    saved.getId(),
                    command.getRecurrencePattern(),
                    command.getRecurrenceDays(),
                    command.getRecurrenceIntervalDays(),
                    command.getRecurrenceRepeatEndDate(),
                    command.getRecurrenceMonthDay(),
                    command.getRecurrenceMonthWeek(),
                    command.getRecurrenceMonthWeekday(),
                    command.getRecurrenceYearMonth()
            );
            saveRecurrenceRulePort.save(rule);
        }
    }
}
