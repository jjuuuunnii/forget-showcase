package com.forget.external.openai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forget.common.annotation.bean.OutboundAdapter;
import com.forget.common.config.jackson.AiResponseJsonModule;
import com.forget.common.domain.vo.TokenUsage;
import com.forget.common.exception.definition.CommonErrorCode;
import com.forget.common.exception.type.CommonException;
import com.forget.common.utility.AiTextSanitizer;
import com.forget.external.openai.dto.OpenAiChatResponse;
import com.forget.external.openai.dto.OpenAiRemindResultDto;
import com.forget.external.openai.dto.OpenAiScheduleAnalysisDto;
import com.forget.external.openai.dto.OpenAiScheduleAnalysisListDto;
import com.forget.reminder.core.reminder.application.port.out.ReminderOpenAiPort;
import com.forget.reminder.core.reminder.domain.type.EEffectiveLabelReason;
import com.forget.reminder.core.reminder.domain.type.EReminderChannel;
import com.forget.reminder.core.reminder.domain.type.EReminderReliabilityLabel;
import com.forget.reminder.core.reminder.domain.vo.UserReminderProfile;
import com.forget.schedule.api.dto.AiReminderData;
import com.forget.schedule.core.schedule.application.port.out.ScheduleOpenAiPort;
import com.forget.schedule.core.schedule.domain.type.EColorTag;
import com.forget.schedule.core.schedule.domain.type.ERecurrencePattern;
import com.forget.schedule.core.schedule.domain.type.EScheduleType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.retry.annotation.Backoff;
import org.springframework.retry.annotation.Recover;
import org.springframework.retry.annotation.Retryable;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

import com.fasterxml.jackson.core.type.TypeReference;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * OpenAI API 어댑터.
 * ScheduleOpenAiPort, ReminderOpenAiPort 구현체.
 * 재시도 3회 + 지수 백오프 적용.
 */
@Slf4j
@OutboundAdapter(type = "openai")
@EnableConfigurationProperties(OpenAiConfig.class)
public class OpenAiAdapter implements ScheduleOpenAiPort, ReminderOpenAiPort {

    private final OpenAiClient openAiClient;
    private final ObjectMapper objectMapper;

    public OpenAiAdapter(OpenAiClient openAiClient) {
        this.openAiClient = openAiClient;
        // AiResponseJsonModule — schedule 분석 + 리마인드 응답 전 텍스트 필드를 역직렬화 시점에 HTML/마크다운
        // strip + trim (Phase 116, Anthropic 어댑터와 가드 동등화). 길이 클램프는 매핑 단계. OpenAI 는 blocks=[] 라 블록 정화 무관.
        this.objectMapper = new ObjectMapper()
                .registerModule(new AiResponseJsonModule())
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    // === ScheduleOpenAiPort 구현 ===

    @Override
    @Retryable(
            retryFor = {HttpServerErrorException.class, ResourceAccessException.class},
            noRetryFor = {HttpClientErrorException.class, CommonException.class},
            maxAttempts = 3,
            backoff = @Backoff(delay = 1000, multiplier = 2.0)
    )
    public AiAnalysisResult analyzeNaturalLanguage(String text, String timezone, String currentDatetime,
                                                    String responseLanguage) {
        OpenAiChatResponse response = openAiClient.analyzeSchedule(text, timezone, currentDatetime, responseLanguage);
        String content = validateContent(response.getContent(), "통합 분석");
        List<OpenAiScheduleAnalysisDto> dtos = parseJsonList(content);
        // 각 analysis는 독립적으로 방어 매핑된다. 매핑 실패 항목은 Optional.empty()로 제외.
        // originalText는 종일 SINGLE/MULTIDAY 보정 휴리스틱에서 범위 마커("부터/까지/~/에서/-") 판별용으로 전달.
        List<AiScheduleAnalysis> analyses = dtos.stream()
                .map(dto -> toAiScheduleAnalysis(dto, text))
                .flatMap(Optional::stream)
                .toList();
        return AiAnalysisResult.of(analyses, toTokenUsage(response.usage()));
    }

    @Recover
    public AiAnalysisResult recoverAnalyzeNaturalLanguage(ResourceAccessException e, String text, String timezone,
                                                          String currentDatetime, String responseLanguage) {
        log.error("OpenAI 통합 분석 타임아웃 (재시도 정책 종료 후): text={}, lang={}, error={}",
                text, responseLanguage, e.getMessage());
        throw new CommonException(CommonErrorCode.AI_API_TIMEOUT);
    }

    @Recover
    public AiAnalysisResult recoverAnalyzeNaturalLanguage(Exception e, String text, String timezone,
                                                          String currentDatetime, String responseLanguage) {
        log.error("OpenAI 통합 분석 최종 실패 (재시도 정책 종료 후): text={}, lang={}, error={}",
                text, responseLanguage, e.getMessage());
        throw new CommonException(CommonErrorCode.AI_API_ERROR);
    }

    // === ReminderOpenAiPort 구현 ===

    @Override
    @Retryable(
            retryFor = {HttpServerErrorException.class, ResourceAccessException.class},
            noRetryFor = {HttpClientErrorException.class, CommonException.class},
            maxAttempts = 3,
            backoff = @Backoff(delay = 1000, multiplier = 2.0)
    )
    public AiRemindResult recommendReminders(String scheduleTitle,
                                              String timezone,
                                              LocalDateTime startDateTime,
                                              LocalDateTime endDateTime,
                                              String location,
                                              com.forget.reminder.core.reminder.domain.type.EReminderLanguage language,
                                              LocalDateTime currentDatetimeUtc,
                                              UserReminderProfile profile,
                                              EReminderReliabilityLabel effectiveLabel,
                                              EEffectiveLabelReason effectiveLabelReason) {
        OpenAiChatResponse response = openAiClient.recommendReminders(
                scheduleTitle,
                timezone,
                startDateTime.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME),
                endDateTime.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME),
                location,
                language != null ? language.name() : null,
                toUtcOffsetString(currentDatetimeUtc),
                profile,
                effectiveLabel,
                effectiveLabelReason);

        String content = validateContent(response.getContent(), "리마인드 추천");
        OpenAiRemindResultDto dto = parseJson(content, OpenAiRemindResultDto.class);
        return AiRemindResult.of(toAiRemindRecommendations(dto), toTokenUsage(response.usage()));
    }

    @Recover
    public AiRemindResult recoverRecommendReminders(ResourceAccessException e,
                                                    String scheduleTitle,
                                                    String timezone,
                                                    LocalDateTime startDateTime,
                                                    LocalDateTime endDateTime,
                                                    String location,
                                                    com.forget.reminder.core.reminder.domain.type.EReminderLanguage language,
                                                    LocalDateTime currentDatetimeUtc,
                                                    UserReminderProfile profile,
                                                    EReminderReliabilityLabel effectiveLabel,
                                                    EEffectiveLabelReason effectiveLabelReason) {
        log.error("OpenAI 리마인드 추천 타임아웃 (재시도 정책 종료 후): title={}, tz={}, lang={}, error={}",
                scheduleTitle, timezone, language, e.getMessage());
        throw new CommonException(CommonErrorCode.AI_API_TIMEOUT);
    }

    @Recover
    public AiRemindResult recoverRecommendReminders(Exception e,
                                                    String scheduleTitle,
                                                    String timezone,
                                                    LocalDateTime startDateTime,
                                                    LocalDateTime endDateTime,
                                                    String location,
                                                    com.forget.reminder.core.reminder.domain.type.EReminderLanguage language,
                                                    LocalDateTime currentDatetimeUtc,
                                                    UserReminderProfile profile,
                                                    EReminderReliabilityLabel effectiveLabel,
                                                    EEffectiveLabelReason effectiveLabelReason) {
        log.error("OpenAI 리마인드 추천 최종 실패 (재시도 정책 종료 후): title={}, tz={}, lang={}, error={}",
                scheduleTitle, timezone, language, e.getMessage());
        throw new CommonException(CommonErrorCode.AI_API_ERROR);
    }

    /**
     * UTC LocalDateTime을 오프셋 +00:00이 붙은 ISO 8601 문자열로 변환한다.
     * null은 null로 전파(프롬프트 단에서 null 가드).
     */
    private String toUtcOffsetString(LocalDateTime utc) {
        if (utc == null) {
            return null;
        }
        return OffsetDateTime.of(utc, ZoneOffset.UTC)
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    // === 공통 유틸 ===

    /**
     * OpenAI 응답 content가 null/blank인 경우 AI_API_ERROR를 던진다.
     */
    private String validateContent(String content, String operation) {
        if (content == null || content.isBlank()) {
            log.error("OpenAI 응답이 비어있음: operation={}", operation);
            throw new CommonException(CommonErrorCode.AI_API_ERROR,
                    "OpenAI 응답이 비어있습니다: " + operation);
        }
        return content;
    }

    // === 변환 메서드 ===

    /**
     * OpenAiScheduleAnalysisDto → AiScheduleAnalysis 변환.
     *
     * 방어 원칙:
     * - 핵심 필드(start/end_datetime)가 파싱 불가하면 해당 analysis를 통째로 스킵(Optional.empty).
     * - 그 외 필드는 프롬프트 폴백 규약에 따라 기본값으로 보정 + WARN 로그.
     * - 이 메서드는 예외를 던지지 않는다. 단일 analysis 오류가 전체 요청을 실패시키지 않도록 한다.
     */
    private Optional<AiScheduleAnalysis> toAiScheduleAnalysis(OpenAiScheduleAnalysisDto dto, String originalText) {
        // 1. start/end — 핵심 필드. parse 실패 시 스킵.
        OffsetDateTime startDateTime = tryParseOdt(dto.startDatetime(), "start_datetime");
        OffsetDateTime endDateTime = tryParseOdt(dto.endDatetime(), "end_datetime");
        if (startDateTime == null || endDateTime == null) {
            log.warn("start/end_datetime 파싱 실패로 analysis 스킵: title={}, start={}, end={}",
                    dto.title(), dto.startDatetime(), dto.endDatetime());
            return Optional.empty();
        }
        // start > end 자동 교정
        if (startDateTime.isAfter(endDateTime)) {
            log.warn("start_datetime이 end_datetime보다 늦음. end=start+1h로 교정: title={}", dto.title());
            endDateTime = startDateTime.plusHours(1);
        }

        // 종일 + AI가 SINGLE 의도 + endDate>startDate 인 경우의 모호성 해소.
        //   (a) 진짜 단일일이지만 AI가 ICS DTEND-exclusive(+1일)로 응답  → end=start 로 축소해야 함.
        //   (b) 진짜 멀티데이를 AI가 SINGLE로 오분류                      → 날짜는 보존하고 MULTIDAY로 재분류해야 함.
        // 두 경우의 단순 시그니처(SINGLE+all-day+end>start)는 동일하므로 추가 신호 2개로 (b)를 식별한다:
        //   - 날짜 차이 ≥ 2일                 → 명백한 멀티데이 오분류 (단일일을 +2일로 표기할 이유가 없음)
        //   - 자연어 입력에 범위 마커 존재     → 사용자가 기간을 명시했음 → 멀티데이 의도
        boolean isAllDayForCorrection = Boolean.TRUE.equals(dto.isAllDay());
        boolean aiSaidSingle = "SINGLE".equalsIgnoreCase(dto.scheduleType());
        // 보정 후 schedule_type 결정에 영향을 주기 위해 로컬 변수로 추적한다.
        String effectiveScheduleType = dto.scheduleType();
        if (isAllDayForCorrection && aiSaidSingle
                && endDateTime.toLocalDate().isAfter(startDateTime.toLocalDate())) {
            long dayDiff = ChronoUnit.DAYS.between(
                    startDateTime.toLocalDate(), endDateTime.toLocalDate());
            boolean inputSuggestsRange = containsRangeMarker(originalText);

            if (dayDiff >= 2 || inputSuggestsRange) {
                // (b) 멀티데이 오분류로 추정 — 날짜는 유지하고 타입만 MULTIDAY로 재분류.
                log.warn("종일 SINGLE 응답이 멀티데이로 보임. 날짜 보존 + MULTIDAY 재분류: title={}, dayDiff={}, inputSuggestsRange={}",
                        dto.title(), dayDiff, inputSuggestsRange);
                effectiveScheduleType = EScheduleType.MULTIDAY.name();
            } else {
                // (a) 범위 마커 없는 1일 차 → ICS DTEND-exclusive 추정, 기존 보정 유지.
                log.warn("종일 SINGLE 일정의 end_datetime이 +1일. ICS DTEND 관습 추정, end=start로 보정: title={}, start={}, end={}",
                        dto.title(), dto.startDatetime(), dto.endDatetime());
                endDateTime = startDateTime;
            }
        }

        // 2. title — null/blank 폴백 + VARCHAR(255) 길이 클램프(폴백 뒤). deserializer 가 strip/trim 선처리.
        String title = AiTextSanitizer.clampCodePoints(
                (dto.title() != null && !dto.title().isBlank()) ? dto.title() : "제목 없는 일정",
                AiTextSanitizer.VARCHAR_MAX);

        // 3. schedule_type — invalid/null 폴백. 위 보정에서 effectiveScheduleType이 MULTIDAY로 강제될 수 있다.
        EScheduleType scheduleType = tryParseEnum(
                EScheduleType.class,
                effectiveScheduleType,
                startDateTime.toLocalDate().equals(endDateTime.toLocalDate())
                        ? EScheduleType.SINGLE : EScheduleType.MULTIDAY);

        // 4. recurrence_pattern — invalid 시 null
        ERecurrencePattern recurrencePattern = (dto.recurrencePattern() != null && !dto.recurrencePattern().isBlank())
                ? tryParseEnum(ERecurrencePattern.class, dto.recurrencePattern(), null)
                : null;

        // 5. is_recurring + pattern 일관성 다운그레이드
        boolean isRecurring = Boolean.TRUE.equals(dto.isRecurring());
        String days = dto.days();
        Integer intervalDays = dto.intervalDays();
        if (isRecurring && recurrencePattern == null) {
            log.warn("is_recurring=true인데 recurrence_pattern이 없음. is_recurring=false로 다운그레이드: title={}", title);
            isRecurring = false;
        }
        // CUSTOM + days 누락 → WEEKLY 다운그레이드
        if (recurrencePattern == ERecurrencePattern.CUSTOM && (days == null || days.isBlank())) {
            log.warn("CUSTOM 패턴인데 days가 비어있음. WEEKLY로 다운그레이드: title={}", title);
            recurrencePattern = ERecurrencePattern.WEEKLY;
            days = null;
        }
        // WEEKLY + 복수 days → CUSTOM 업그레이드 (AI 비결정성 방어)
        if (recurrencePattern == ERecurrencePattern.WEEKLY
                && days != null && !days.isBlank() && days.contains(",")) {
            log.info("WEEKLY 패턴인데 복수 days 감지. CUSTOM으로 업그레이드: title={}, days={}", title, days);
            recurrencePattern = ERecurrencePattern.CUSTOM;
        }
        // INTERVAL + intervalDays 부적절 → is_recurring=false 다운그레이드
        if (recurrencePattern == ERecurrencePattern.INTERVAL
                && (intervalDays == null || intervalDays <= 0)) {
            log.warn("INTERVAL 패턴인데 interval_days가 부적절. is_recurring=false 다운그레이드: title={}, interval_days={}",
                    title, intervalDays);
            isRecurring = false;
            recurrencePattern = null;
            intervalDays = null;
        }

        // 5-A. monthly/yearly 4 필드 방어 매핑 (Phase 75)
        Integer monthDay = dto.monthDay();
        Integer monthWeek = dto.monthWeek();
        DayOfWeek monthWeekday = parseWeekdayToken(dto.monthWeekday());
        Integer yearMonth = dto.yearMonth();
        if (dto.monthWeekday() != null && !dto.monthWeekday().isBlank() && monthWeekday == null) {
            log.warn("month_weekday 토큰이 mon..sun 외 값. 무시: title={}, value={}", title, dto.monthWeekday());
        }

        // 5-B. 사용자 입력 원문에 명시적 반복 키워드가 없는데 AI 가 is_recurring=true 로 반환한 경우 강제 다운그레이드.
        // 프롬프트 가드(반복일정 판단 최우선 규칙)와 함께 이중 안전망 — 사용자가 명시하지 않은 반복 일정 생성을 차단.
        // "아버지 생신", "어버이날", "현충일" 같은 입력이 의미론적으로 YEARLY 로 추론되는 것을 막는다.
        if (isRecurring && !containsExplicitRecurrenceKeyword(originalText)) {
            log.warn("입력 원문에 명시적 반복 키워드 없음. is_recurring=true → false 강제 다운그레이드: text='{}', title={}",
                    originalText, title);
            isRecurring = false;
            recurrencePattern = null;
            days = null;
            intervalDays = null;
            monthDay = null;
            monthWeek = null;
            monthWeekday = null;
            yearMonth = null;
        }

        // MONTHLY_DATE
        if (recurrencePattern == ERecurrencePattern.MONTHLY_DATE) {
            if (monthDay == null) {
                int dtstartDay = startDateTime.toLocalDate().getDayOfMonth();
                log.warn("MONTHLY_DATE 패턴인데 month_day가 null. dtstart day로 자동 보완: title={}, day={}", title, dtstartDay);
                monthDay = dtstartDay;
            }
            if (monthDay == 0 || monthDay < -1 || monthDay > 31) {
                log.warn("MONTHLY_DATE 패턴인데 month_day가 부적절. 비반복 다운그레이드: title={}, month_day={}", title, monthDay);
                isRecurring = false;
                recurrencePattern = null;
                monthDay = null;
            }
        }

        // MONTHLY_WEEK
        if (recurrencePattern == ERecurrencePattern.MONTHLY_WEEK) {
            if (monthWeek == null || monthWeekday == null) {
                log.warn("MONTHLY_WEEK 패턴인데 month_week/month_weekday 누락. 비반복 다운그레이드: title={}, month_week={}, month_weekday={}",
                        title, monthWeek, dto.monthWeekday());
                isRecurring = false;
                recurrencePattern = null;
                monthWeek = null;
                monthWeekday = null;
            } else if (monthWeek == 0 || monthWeek < -1 || monthWeek > 5) {
                log.warn("MONTHLY_WEEK 패턴인데 month_week가 부적절. 비반복 다운그레이드: title={}, month_week={}", title, monthWeek);
                isRecurring = false;
                recurrencePattern = null;
                monthWeek = null;
                monthWeekday = null;
            }
        }

        // YEARLY
        if (recurrencePattern == ERecurrencePattern.YEARLY) {
            if (yearMonth == null || monthDay == null
                    || yearMonth < 1 || yearMonth > 12
                    || monthDay == 0 || monthDay < -1 || monthDay > 31) {
                log.warn("YEARLY 패턴인데 year_month/month_day가 누락 또는 범위 외. 비반복 다운그레이드: title={}, year_month={}, month_day={}",
                        title, yearMonth, monthDay);
                isRecurring = false;
                recurrencePattern = null;
                yearMonth = null;
                monthDay = null;
            }
        }

        // recurrencePattern이 신규 3 패턴이 아니면 4 필드는 무시 (DAILY/WEEKLY/CUSTOM/INTERVAL 또는 null)
        if (recurrencePattern != ERecurrencePattern.MONTHLY_DATE
                && recurrencePattern != ERecurrencePattern.MONTHLY_WEEK
                && recurrencePattern != ERecurrencePattern.YEARLY) {
            monthDay = null;
            monthWeek = null;
            monthWeekday = null;
            yearMonth = null;
        }

        // 6. repeat_end_date — 포맷 오류 시 null 폴백 (datetime 문자열은 LocalDate로 복구 시도)
        LocalDate repeatEndDate = tryParseLocalDate(dto.repeatEndDate());

        // 7. reminders — 개별 항목 파싱 실패는 toAiReminderData가 흡수
        List<AiReminderData> reminders = dto.reminders() != null
                ? dto.reminders().stream()
                        .map(this::toAiReminderData)
                        .toList()
                : List.of();

        // colorTag 정규화 — OpenAI 응답이 hex("#4285F4") 또는 enum 이름("WORK") 두 형식 모두
        // 들어올 수 있으므로 EColorTag.normalize()로 hex 문자열 단일 표현으로 통일한다.
        // (Phase 119 프롬프트 변경으로 카탈로그 hex 가 표준 출력이 되며, 이름 응답은 normalize 가 흡수하는 백스톱.)
        String normalizedColorTag = EColorTag.normalize(dto.colorTag());

        return Optional.of(new AiScheduleAnalysis(
                dto.isSchedulable() != null ? dto.isSchedulable() : true,
                title,
                scheduleType,
                dto.isAllDay() != null ? dto.isAllDay() : false,
                dto.isTimeInferred() != null ? dto.isTimeInferred() : false,
                startDateTime,
                endDateTime,
                // location VARCHAR(255) 길이 클램프 (deserializer 가 strip/trim 선처리).
                AiTextSanitizer.clampCodePoints(dto.location(), AiTextSanitizer.VARCHAR_MAX),
                dto.latitude(),
                dto.longitude(),
                normalizedColorTag,
                isRecurring,
                recurrencePattern,
                days,
                intervalDays,
                repeatEndDate,
                monthDay,
                monthWeek,
                monthWeekday,
                yearMonth,
                reminders
        ));
    }

    private static final Map<String, DayOfWeek> WEEKDAY_TOKENS = Map.of(
            "mon", DayOfWeek.MONDAY,
            "tue", DayOfWeek.TUESDAY,
            "wed", DayOfWeek.WEDNESDAY,
            "thu", DayOfWeek.THURSDAY,
            "fri", DayOfWeek.FRIDAY,
            "sat", DayOfWeek.SATURDAY,
            "sun", DayOfWeek.SUNDAY
    );

    // 자연어 입력에 멀티데이(범위) 의도 마커가 포함되어 있는지 판별.
    // 종일 SINGLE/MULTIDAY 모호 케이스(end-start=1일)에서 사용자 의도를 가늠하는 보조 신호.
    // 범위 마커 종류:
    //   - 한국어: "부터", "까지", "에서"
    //   - 기호: "~", "−" (날짜 사이의 하이픈 — 예: "5/5-5/6", "5월 5일-5월 6일")
    // 단순 "-"는 차감/하이픈 등 false positive를 만들 수 있으므로 숫자 사이에 끼인 경우만 본다.
    private boolean containsRangeMarker(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        if (text.contains("부터") || text.contains("까지")
                || text.contains("~") || text.contains("에서")) {
            return true;
        }
        return text.matches(".*\\d+\\s*[월일]?\\s*-\\s*\\d+.*");
    }

    // 사용자 입력 본문에 "명시적" 반복 키워드가 포함되어 있는지 판별.
    // "생신"/"기념일"/"어버이날" 같은 단어가 있어도 명시 키워드(매년/매월/매주/매일/N일마다/격주/격월/every/weekly/...)가 없으면
    // 사용자가 반복을 요청한 것이 아니므로 단발성 일정으로만 처리한다.
    // 프롬프트의 [반복일정 판단 최우선 규칙] 카탈로그와 정확히 일치해야 한다.
    private static final Pattern EXPLICIT_RECURRENCE_PATTERN = Pattern.compile(
            // 한국어 키워드
            "매년|매월|매달|매주|매일|매번|격주|격월|"
                    + "월말마다|분기마다|주기적|정기적|반복|"
                    + "\\d+\\s*일마다|\\d+\\s*주마다|\\d+\\s*개월마다|\\d+\\s*달마다|"
                    // 영어 키워드 (대소문자 무관)
                    + "(?i)\\bevery\\b|\\bweekly\\b|\\bmonthly\\b|\\byearly\\b|\\bannually\\b|\\bdaily\\b|"
                    + "\\bbiweekly\\b|\\bbimonthly\\b|\\brecurring\\b"
    );

    private boolean containsExplicitRecurrenceKeyword(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        return EXPLICIT_RECURRENCE_PATTERN.matcher(text).find();
    }

    /**
     * "mon".."sun" 소문자 3글자 토큰을 DayOfWeek로 변환.
     * 대소문자 무관 + 앞뒤 공백 허용. 잘못된 토큰은 null 반환.
     */
    private DayOfWeek parseWeekdayToken(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        return WEEKDAY_TOKENS.get(token.trim().toLowerCase(Locale.ROOT));
    }

    private OffsetDateTime tryParseOdt(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value);
        } catch (DateTimeParseException e) {
            log.warn("{} 파싱 실패: value={}, error={}", fieldName, value, e.getMessage());
            return null;
        }
    }

    private <E extends Enum<E>> E tryParseEnum(Class<E> enumType, String value, E fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Enum.valueOf(enumType, value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            log.warn("{} 파싱 실패: value={}. 폴백={}", enumType.getSimpleName(), value, fallback);
            return fallback;
        }
    }

    private LocalDate tryParseLocalDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            // "yyyy-MM-ddTHH:mm:ss±HH:MM" 같은 datetime 문자열은 LocalDate로 복구 시도
            try {
                return OffsetDateTime.parse(value).toLocalDate();
            } catch (DateTimeParseException e2) {
                log.warn("repeat_end_date 파싱 실패: value={}", value);
                return null;
            }
        }
    }

    /**
     * 통합 응답의 리마인더 항목을 AiReminderData로 변환.
     * remind_at은 OffsetDateTime → UTC LocalDateTime으로 변환.
     * PHONE_CALL 채널이면 message.body 가 고정 인사말로 시작하도록 보장한다(P76-3).
     */
    private AiReminderData toAiReminderData(OpenAiScheduleAnalysisDto.ReminderDto dto) {
        // message.title 은 VARCHAR(255), reason_short 는 ≤ 10 컬럼 — 길이 클램프. body 는 TEXT 라 클램프 불필요.
        String messageTitle = dto.message() != null
                ? AiTextSanitizer.clampCodePoints(dto.message().title(), AiTextSanitizer.VARCHAR_MAX)
                : null;
        String messageBody = dto.message() != null ? dto.message().body() : null;
        return AiReminderData.of(
                parseRemindAtToUtc(dto.remindAt()),
                dto.remindOffset(),
                dto.reason(),
                AiTextSanitizer.clampCodePoints(dto.reasonShort(), AiTextSanitizer.SHORT_LABEL_MAX),
                dto.channel(),
                messageTitle,
                ensurePhoneCallGreeting(dto.channel(), messageBody)
        );
    }

    private List<AiRemindRecommendation> toAiRemindRecommendations(OpenAiRemindResultDto dto) {
        if (dto.reminders() == null || dto.reminders().isEmpty()) {
            return List.of();
        }
        return dto.reminders().stream()
                .map(rec -> {
                    // message.title 은 VARCHAR(255), reason_short 는 ≤ 10 컬럼 — 길이 클램프. body 는 TEXT 라 클램프 불필요.
                    String messageTitle = rec.message() != null
                            ? AiTextSanitizer.clampCodePoints(rec.message().title(), AiTextSanitizer.VARCHAR_MAX)
                            : null;
                    String messageBody = rec.message() != null ? rec.message().body() : null;
                    return new AiRemindRecommendation(
                            parseRemindAtToUtc(rec.remindAt()),
                            rec.remindOffset(),
                            rec.reason(),
                            AiTextSanitizer.clampCodePoints(rec.reasonShort(), AiTextSanitizer.SHORT_LABEL_MAX),
                            rec.channel() != null ? EReminderChannel.valueOf(rec.channel()) : EReminderChannel.PUSH,
                            messageTitle,
                            ensurePhoneCallGreeting(rec.channel(), messageBody)
                    );
                })
                .toList();
    }

    // === Token usage / PHONE_CALL 인사말 정규화 (P76-3) ===

    private static final String PHONE_CALL_GREETING_KO = "안녕하세요. 포게티에이아이입니다.";
    private static final String PHONE_CALL_GREETING_EN = "Hello, this is ForGetee eiai.";
    private static final String PHONE_CALL_CHANNEL = "PHONE_CALL";

    /**
     * OpenAI 응답의 usage 필드를 도메인 어휘 TokenUsage로 매핑한다.
     * usage 누락 시 빈 TokenUsage를 반환해 호출 측에서 일관 처리 가능.
     */
    private TokenUsage toTokenUsage(OpenAiChatResponse.Usage usage) {
        if (usage == null) {
            return TokenUsage.empty();
        }
        return TokenUsage.of(
                usage.prompt_tokens(),
                usage.completion_tokens(),
                usage.total_tokens()
        );
    }

    /**
     * PHONE_CALL 채널이면 message.body 가 고정 인사말로 시작하도록 보장한다.
     * 프롬프트 SELF-CHECK가 어겨질 경우를 대비한 서버측 결정화 가드.
     *
     * <p>판정 규칙:
     * <ul>
     *   <li>PUSH 채널이거나 body가 blank이면 원본 그대로 반환.</li>
     *   <li>body에 한글 음절(U+AC00~U+D7A3)이 1자 이상이면 KO 인사말, 그 외 EN 인사말 사용.</li>
     *   <li>이미 인사말로 시작하면(공백/구두점 변형 무시) 그대로 반환 — idempotent.</li>
     *   <li>그 외에는 인사말 + 공백 + 원본 trim 으로 prepend.</li>
     * </ul>
     */
    private String ensurePhoneCallGreeting(String channel, String body) {
        if (!PHONE_CALL_CHANNEL.equals(channel)) {
            return body;
        }
        if (body == null || body.isBlank()) {
            return body;
        }
        boolean isKorean = containsHangul(body);
        String greeting = isKorean ? PHONE_CALL_GREETING_KO : PHONE_CALL_GREETING_EN;
        if (startsWithGreeting(body, greeting)) {
            return body;
        }
        log.info("PHONE_CALL message.body에 인사말 누락. 자동 prepend 적용: lang={}, original={}",
                isKorean ? "ko" : "en",
                body.length() > 60 ? body.substring(0, 60) + "..." : body);
        return greeting + " " + body.trim();
    }

    private boolean containsHangul(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0xAC00 && c <= 0xD7A3) {
                return true;
            }
        }
        return false;
    }

    /**
     * body 가 인사말로 시작하는지 검사한다. 점·쉼표·따옴표·공백·하이픈 등 표면 변형은
     * normalizeForGreetingCompare 에서 일괄 제거 후 비교하여 idempotent 를 보장.
     */
    private boolean startsWithGreeting(String body, String greeting) {
        return normalizeForGreetingCompare(body)
                .startsWith(normalizeForGreetingCompare(greeting));
    }

    private String normalizeForGreetingCompare(String text) {
        return text.replaceAll("[\\s.,!?\\-\"'()]", "").toLowerCase(Locale.ROOT);
    }

    /**
     * AI 응답의 remind_at 문자열을 UTC LocalDateTime으로 변환한다.
     * 오프셋이 포함된 ISO 8601 형식(예: 2026-04-01T08:30:00+09:00)이면 UTC로 변환하고,
     * 오프셋이 없는 형식(예: 2026-04-01T08:30:00)이면 이미 UTC로 간주한다.
     */
    private LocalDateTime parseRemindAtToUtc(String remindAt) {
        if (remindAt == null || remindAt.isBlank()) {
            return null;
        }
        try {
            OffsetDateTime odt = OffsetDateTime.parse(remindAt);
            return odt.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
        } catch (java.time.format.DateTimeParseException e) {
            // 오프셋 없는 형식 → UTC로 간주
            return LocalDateTime.parse(remindAt);
        }
    }

    /**
     * AI 응답 JSON 을 OpenAiScheduleAnalysisDto 리스트로 파싱한다.
     *
     * <p>표준 형식은 wrapper 객체 {@code { "schedules": [ ... ] }} 이며 P77-4 부터 도입.
     * 하위 호환을 위해 다음 두 비표준 형태도 흡수한다 (구 프롬프트 잔여 응답 / OpenAI 변동 대응):
     * <ul>
     *   <li>최상위 배열 {@code [ { ... } ]} — 구 프롬프트 응답</li>
     *   <li>단일 객체 (schedules 키 없는 평면 형태) — AI 일탈 응답</li>
     * </ul>
     */
    private List<OpenAiScheduleAnalysisDto> parseJsonList(String json) {
        try {
            String trimmed = json.trim();
            // 표준: wrapper 객체
            if (trimmed.startsWith("{")) {
                if (trimmed.contains("\"schedules\"")) {
                    OpenAiScheduleAnalysisListDto wrapped = objectMapper.readValue(trimmed,
                            OpenAiScheduleAnalysisListDto.class);
                    return wrapped.schedules() != null ? wrapped.schedules() : List.of();
                }
                // 비표준: 평면 단일 객체
                log.warn("OpenAI 응답이 wrapper 객체 형태가 아님(평면 단일 객체). 리스트로 래핑.");
                OpenAiScheduleAnalysisDto single = objectMapper.readValue(trimmed,
                        OpenAiScheduleAnalysisDto.class);
                return List.of(single);
            }
            // 비표준: 최상위 배열
            if (trimmed.startsWith("[")) {
                log.warn("OpenAI 응답이 wrapper 객체 형태가 아님(최상위 배열). 직접 파싱.");
                return objectMapper.readValue(trimmed,
                        new TypeReference<List<OpenAiScheduleAnalysisDto>>() {});
            }
            throw new CommonException(CommonErrorCode.AI_API_ERROR,
                    "JSON 응답이 객체/배열 형태가 아님");
        } catch (JsonProcessingException e) {
            // 파싱 실패는 운영 사고 경로이므로 rawContent 전체를 남겨 다음 재현 시 원인 식별을 보장한다.
            log.error("OpenAI 응답 JSON 리스트 파싱 실패: rawContent={}, error={}", json, e.getMessage());
            throw new CommonException(CommonErrorCode.AI_API_ERROR,
                    "JSON 리스트 파싱 실패: OpenAiScheduleAnalysisDto");
        }
    }

    private <T> T parseJson(String json, Class<T> clazz) {
        try {
            return objectMapper.readValue(json, clazz);
        } catch (JsonProcessingException e) {
            // 파싱 실패는 운영 사고 경로이므로 rawContent 전체를 남겨 다음 재현 시 원인 식별을 보장한다.
            log.error("OpenAI 응답 JSON 파싱 실패: targetType={}, rawContent={}, error={}",
                    clazz.getSimpleName(), json, e.getMessage());
            throw new CommonException(CommonErrorCode.AI_API_ERROR,
                    "JSON 파싱 실패: " + clazz.getSimpleName());
        }
    }
}
