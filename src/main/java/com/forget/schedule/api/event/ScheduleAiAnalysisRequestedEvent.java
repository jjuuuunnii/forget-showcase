package com.forget.schedule.api.event;

import com.forget.common.domain.event.AiTrackableEvent;
import com.forget.common.dto.SelfValidating;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.Getter;

import java.util.UUID;

/**
 * AI 분석 요청 이벤트.
 * CreateScheduleService에서 크레딧 차감 + Redis PENDING 생성 후 발행.
 * 비동기 이벤트 핸들러가 수신하여 OpenAI 호출 → 일정 생성 → Redis COMPLETED 갱신.
 *
 * api/ 패키지에 위치하여 다른 도메인에서 참조 가능.
 * AiTrackableEvent 구현으로 실패 시 EventExceptionAop가 Redis FAILED 상태를 자동 업데이트.
 *
 * <p>{@code responseLanguage}는 AI 응답의 텍스트 필드(title/reason/reason_short/message.*) 언어를
 * 결정적으로 고정하는 토큰("KO" | "EN")이다. CreateScheduleService에서 User.language(SYSTEM/EN/KO)와
 * 자연어 입력 감지를 결합해 결정한 결과를 그대로 운반한다.
 */
@Getter
public class ScheduleAiAnalysisRequestedEvent extends SelfValidating<ScheduleAiAnalysisRequestedEvent>
        implements AiTrackableEvent {

    @NotNull(message = "requestId는 필수 값입니다.")
    private final UUID requestId;

    @NotNull(message = "userId는 필수 값입니다.")
    private final UUID userId;

    @NotBlank(message = "naturalText는 필수 값입니다.")
    private final String naturalText;

    @NotBlank(message = "timezone은 필수 값입니다.")
    private final String timezone;

    @NotBlank(message = "currentDatetime은 필수 값입니다.")
    private final String currentDatetime;

    @NotBlank(message = "responseLanguage는 필수 값입니다.")
    private final String responseLanguage;

    @Builder
    private ScheduleAiAnalysisRequestedEvent(UUID requestId, UUID userId,
                                              String naturalText, String timezone,
                                              String currentDatetime, String responseLanguage) {
        this.requestId = requestId;
        this.userId = userId;
        this.naturalText = naturalText;
        this.timezone = timezone;
        this.currentDatetime = currentDatetime;
        this.responseLanguage = responseLanguage;
        this.validateSelf();
    }

    public static ScheduleAiAnalysisRequestedEvent of(UUID requestId, UUID userId,
                                                       String naturalText, String timezone,
                                                       String currentDatetime, String responseLanguage) {
        return ScheduleAiAnalysisRequestedEvent.builder()
                .requestId(requestId)
                .userId(userId)
                .naturalText(naturalText)
                .timezone(timezone)
                .currentDatetime(currentDatetime)
                .responseLanguage(responseLanguage)
                .build();
    }
}
