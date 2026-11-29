package com.forget.schedule.core.schedule.application.port.out;

import com.forget.common.domain.vo.TokenUsage;
import com.forget.schedule.api.dto.AiReminderData;
import com.forget.schedule.core.schedule.domain.type.ERecurrencePattern;
import com.forget.schedule.core.schedule.domain.type.EScheduleType;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * AI 자연어 통합 분석 외부 연동 포트.
 * 단일 호출로 일정 파싱 + 리마인더 추천 + 색상 태그를 반환한다.
 * 구현체는 external/openai/ 에 위치한다.
 */
public interface ScheduleOpenAiPort {

    /**
     * 자연어 텍스트를 통합 분석하여 일정 정보 + 리마인더 추천 + 색상 태그를 추출한다.
     *
     * @param text             자연어 일정 텍스트
     * @param timezone         사용자 타임존 (IANA 형식)
     * @param currentDatetime  클라이언트 현재 시각 (ISO 8601 with offset)
     * @param responseLanguage 응답 언어 토큰 ({@code "KO"} | {@code "EN"}). 호출자가 User.language와
     *                         입력 텍스트 감지를 결합해 결정한 값으로, AI 프롬프트의 OUTPUT LANGUAGE
     *                         OVERRIDE에 주입되어 title/reason/reason_short/message.* 필드 언어를
     *                         결정적으로 고정한다.
     * @return AI 통합 분석 결과 + 토큰 사용량
     */
    AiAnalysisResult analyzeNaturalLanguage(String text, String timezone, String currentDatetime,
                                             String responseLanguage);

    /**
     * AI 통합 분석 호출 결과 wrapper.
     * 분석 항목 목록과 토큰 사용량(AiCostLog 기록용)을 함께 반환한다.
     */
    record AiAnalysisResult(
            List<AiScheduleAnalysis> analyses,
            TokenUsage usage
    ) {
        public static AiAnalysisResult of(List<AiScheduleAnalysis> analyses, TokenUsage usage) {
            return new AiAnalysisResult(analyses, usage);
        }
    }

    /**
     * AI 통합 분석 결과.
     * 일정 파싱 + 리마인더 추천 + 색상 태그를 단일 호출로 반환한다.
     * startDateTime/endDateTime은 사용자 타임존 기반 OffsetDateTime이며,
     * 소비자(Service)에서 UTC 변환하여 저장한다.
     * isSchedulable이 false이면 일정 생성 대상에서 제외한다.
     */
    record AiScheduleAnalysis(
            Boolean isSchedulable,
            String title,
            EScheduleType scheduleType,
            Boolean isAllDay,
            Boolean isTimeInferred,
            OffsetDateTime startDateTime,
            OffsetDateTime endDateTime,
            String location,
            String latitude,
            String longitude,
            String colorTag,
            Boolean isRecurring,
            // 반복 규칙 (isRecurring=true일 때만 사용)
            ERecurrencePattern recurrencePattern,
            String days,
            Integer intervalDays,
            LocalDate repeatEndDate,
            // monthly/yearly 패턴 전용 (Phase 75)
            Integer monthDay,
            Integer monthWeek,
            DayOfWeek monthWeekday,
            Integer yearMonth,
            // AI 리마인더 추천 결과
            List<AiReminderData> reminders
    ) {}
}
