package com.forget.schedule.core.schedule.adapter.in.web.command;

import com.forget.common.annotation.bean.WebAdapter;
import com.forget.common.annotation.parameter.AccountID;
import com.forget.common.dto.ResponseDto;
import com.forget.common.exception.definition.CommonErrorCode;
import com.forget.common.exception.type.CommonException;
import com.forget.common.utility.DateTimeUtil;
import com.forget.user.api.UserProvider;
import com.forget.schedule.core.schedule.adapter.in.web.dto.request.CreateManualScheduleRequestDto;
import com.forget.schedule.core.schedule.adapter.in.web.dto.request.CreateScheduleRequestDto;
import com.forget.schedule.core.schedule.adapter.in.web.dto.request.UpdateRecurrenceInstanceRequestDto;
import com.forget.schedule.core.schedule.adapter.in.web.dto.request.UpdateScheduleColorTagRequestDto;
import com.forget.schedule.core.schedule.adapter.in.web.dto.request.UpdateScheduleMemoRequestDto;
import com.forget.schedule.core.schedule.adapter.in.web.dto.request.UpdateScheduleRequestDto;
import com.forget.schedule.core.schedule.adapter.in.web.dto.response.CreateManualScheduleResponseDto;
import com.forget.schedule.core.schedule.adapter.in.web.dto.response.CreateScheduleResponseDto;
import com.forget.schedule.core.schedule.adapter.in.web.dto.response.DeleteScheduleResponseDto;
import com.forget.schedule.core.schedule.adapter.in.web.dto.response.ExportIcsScheduleResponseDto;
import com.forget.schedule.core.schedule.adapter.in.web.dto.response.ImportIcsScheduleResponseDto;
import com.forget.schedule.core.schedule.adapter.in.web.dto.response.MarkScheduleDetailViewedResponseDto;
import com.forget.schedule.core.schedule.adapter.in.web.dto.response.UpdateRecurrenceInstanceResponseDto;
import com.forget.schedule.core.schedule.adapter.in.web.dto.response.UpdateScheduleColorTagResponseDto;
import com.forget.schedule.core.schedule.adapter.in.web.dto.response.UpdateScheduleMemoResponseDto;
import com.forget.schedule.core.schedule.adapter.in.web.dto.response.UpdateScheduleResponseDto;
import com.forget.schedule.core.schedule.application.port.in.command.CreateManualScheduleCommand;
import com.forget.schedule.core.schedule.application.port.in.command.CreateScheduleCommand;
import com.forget.schedule.core.schedule.application.port.in.command.DeleteScheduleCommand;
import com.forget.schedule.core.schedule.application.port.in.command.ImportIcsScheduleCommand;
import com.forget.schedule.core.schedule.application.port.in.command.MarkScheduleDetailViewedCommand;
import com.forget.schedule.core.schedule.application.port.in.command.UpdateRecurrenceInstanceCommand;
import com.forget.schedule.core.schedule.application.port.in.command.UpdateScheduleColorTagCommand;
import com.forget.schedule.core.schedule.application.port.in.command.UpdateScheduleCommand;
import com.forget.schedule.core.schedule.application.port.in.command.UpdateScheduleMemoCommand;
import com.forget.schedule.core.schedule.application.port.in.query.ExportIcsScheduleQuery;
import com.forget.schedule.core.schedule.application.port.in.result.CreateManualScheduleResult;
import com.forget.schedule.core.schedule.application.port.in.result.CreateScheduleResult;
import com.forget.schedule.core.schedule.application.port.in.result.DeleteScheduleResult;
import com.forget.schedule.core.schedule.application.port.in.result.ExportIcsScheduleResult;
import com.forget.schedule.core.schedule.application.port.in.result.ImportIcsScheduleResult;
import com.forget.schedule.core.schedule.application.port.in.result.MarkScheduleDetailViewedResult;
import com.forget.schedule.core.schedule.application.port.in.result.UpdateRecurrenceInstanceResult;
import com.forget.schedule.core.schedule.application.port.in.result.UpdateScheduleColorTagResult;
import com.forget.schedule.core.schedule.application.port.in.result.UpdateScheduleMemoResult;
import com.forget.schedule.core.schedule.application.port.in.result.UpdateScheduleResult;
import com.forget.schedule.core.schedule.application.port.in.usecase.CreateManualScheduleUseCase;
import com.forget.schedule.core.schedule.application.port.in.usecase.CreateScheduleUseCase;
import com.forget.schedule.core.schedule.application.port.in.usecase.DeleteScheduleUseCase;
import com.forget.schedule.core.schedule.application.port.in.usecase.ExportIcsScheduleUseCase;
import com.forget.schedule.core.schedule.application.port.in.usecase.ImportIcsScheduleUseCase;
import com.forget.schedule.core.schedule.application.port.in.usecase.MarkScheduleDetailViewedUseCase;
import com.forget.schedule.core.schedule.application.port.in.usecase.UpdateRecurrenceInstanceUseCase;
import com.forget.schedule.core.schedule.application.port.in.usecase.UpdateScheduleColorTagUseCase;
import com.forget.schedule.core.schedule.application.port.in.usecase.UpdateScheduleMemoUseCase;
import com.forget.schedule.core.schedule.application.port.in.usecase.UpdateScheduleUseCase;
import com.forget.schedule.core.schedule.adapter.in.web.dto.request.UpdateScheduleRequestDto.RecurrenceRequestDto;
import com.forget.schedule.core.schedule.domain.type.EDeleteType;
import com.forget.schedule.core.schedule.domain.type.ERecurrencePattern;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

/**
 * 일정 Command API 컨트롤러.
 * D02.1 자연어 일정 등록, D02.2 ICS 가져오기, D02.4 수동 일정 등록,
 * D03.1 일정 수정, D03.2 일정 삭제, D03.3 반복일정 인스턴스 수정,
 * D03.4 ICS 내보내기, D03.6 메모 수정, D03.7 색상 태그 수정.
 */
@Slf4j
@WebAdapter
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/user/schedule")
public class ScheduleUserCommandController {

    private final UserProvider userProvider;
    private final CreateScheduleUseCase createScheduleUseCase;
    private final CreateManualScheduleUseCase createManualScheduleUseCase;
    private final UpdateScheduleUseCase updateScheduleUseCase;
    private final DeleteScheduleUseCase deleteScheduleUseCase;
    private final UpdateRecurrenceInstanceUseCase updateRecurrenceInstanceUseCase;
    private final ImportIcsScheduleUseCase importIcsScheduleUseCase;
    private final ExportIcsScheduleUseCase exportIcsScheduleUseCase;
    private final UpdateScheduleMemoUseCase updateScheduleMemoUseCase;
    private final UpdateScheduleColorTagUseCase updateScheduleColorTagUseCase;
    private final MarkScheduleDetailViewedUseCase markScheduleDetailViewedUseCase;
    /**
     * D02.1 자연어 일정 등록 (비동기 — requestId 즉시 반환).
     * 클라이언트는 INT1 polling API로 AI 분석 결과를 확인한다.
     */
    @PostMapping
    public ResponseEntity<ResponseDto<CreateScheduleResponseDto>> createSchedule(
            @AccountID UUID accountId,
            @Valid @RequestBody CreateScheduleRequestDto request) {

        // device_info는 analytics/로깅 목적 — Command에 전달하지 않고 Controller에서 로깅
        log.info("D02.1 일정 생성 요청: accountId={}, os={}, appVersion={}",
                accountId, request.deviceInfo().os(), request.deviceInfo().appVersion());

        CreateScheduleCommand command = CreateScheduleCommand.of(
                accountId, request.naturalText(), request.timezone(), request.currentDatetime());
        CreateScheduleResult result = createScheduleUseCase.execute(command);

        return ResponseEntity.ok(ResponseDto.ok(CreateScheduleResponseDto.from(result)));
    }

    /**
     * D02.4 수동 일정 등록 (동기 — schedule_id 즉시 반환).
     * 폼 입력 기반이므로 서버 추가 파싱이 불필요. AI 리마인더는 ScheduleCreatedEvent(creationMode=MANUAL)
     * 를 수신한 reminder 핸들러가 비동기로 생성하며, 클라이언트는 INT2(schedule_id) polling으로 ai_status 전이를 확인한다.
     */
    @PostMapping("/manual")
    public ResponseEntity<ResponseDto<CreateManualScheduleResponseDto>> createManualSchedule(
            @AccountID UUID accountId,
            @Valid @RequestBody CreateManualScheduleRequestDto request) {

        log.info("D02.4 수동 일정 생성 요청: accountId={}, isRecurring={}, os={}, appVersion={}",
                accountId, request.isRecurring(),
                request.deviceInfo().os(), request.deviceInfo().appVersion());

        CreateManualScheduleCommand command = request.toCommand(accountId);
        CreateManualScheduleResult result = createManualScheduleUseCase.execute(command);

        return ResponseEntity.ok(ResponseDto.ok(CreateManualScheduleResponseDto.from(result)));
    }

    /**
     * D02.2 .ics 파일 가져오기.
     */
    @PostMapping("/import-ics")
    public ResponseEntity<ResponseDto<ImportIcsScheduleResponseDto>> importIcs(
            @AccountID UUID accountId,
            @RequestParam("ics_file") MultipartFile icsFile) throws IOException {

        ImportIcsScheduleCommand command = ImportIcsScheduleCommand.of(
                accountId, icsFile.getBytes());
        ImportIcsScheduleResult result = importIcsScheduleUseCase.execute(command);

        return ResponseEntity.ok(ResponseDto.ok(ImportIcsScheduleResponseDto.from(result)));
    }

    /**
     * D03.1 일정 수정.
     * 시간 필드(start_date/start_time/end_date/end_time)는 사용자 로컬 시각으로 수신하며,
     * Controller에서 timezone 기준으로 UTC 변환 후 Command에 전달한다.
     */
    @PatchMapping("/{schedule_id}")
    public ResponseEntity<ResponseDto<UpdateScheduleResponseDto>> updateSchedule(
            @AccountID UUID accountId,
            @PathVariable("schedule_id") UUID scheduleId,
            @Valid @RequestBody UpdateScheduleRequestDto request) {

        // 1. 사용자 타임존 결정: request에 명시되었으면 사용, 아니면 User.timezone fallback
        ZoneId userZone = resolveUserZone(request.timezone(), accountId);

        // 2. isAllDay 결정: request에 명시되었으면 그 값 사용, 아니면 timed로 간주하고 변환.
        //    기존 schedule이 종일이고 request에 시간 필드만 있는 비정상 케이스는
        //    Service의 변경 감지 단계에서 처리됨.
        boolean isAllDay = Boolean.TRUE.equals(request.isAllDay());

        // 3. 사용자 로컬 시각 → UTC 변환
        var startParts = DateTimeUtil.toUtcParts(request.startDate(), request.startTime(), isAllDay, userZone);
        var endParts = DateTimeUtil.toUtcParts(request.endDate(), request.endTime(), isAllDay, userZone);

        // recurrence 필드 추출 (Phase 75: monthly/yearly 패턴용 4 필드 포함)
        boolean hasRecurrence = request.recurrence() != null;
        ERecurrencePattern recPattern = null;
        String recDays = null;
        Integer recIntervalDays = null;
        java.time.LocalDate recRepeatEndDate = null;
        Integer recMonthDay = null;
        Integer recMonthWeek = null;
        java.time.DayOfWeek recMonthWeekday = null;
        Integer recYearMonth = null;

        if (hasRecurrence) {
            RecurrenceRequestDto rec = request.recurrence();
            recPattern = rec.pattern();
            recDays = rec.days();
            recIntervalDays = rec.intervalDays();
            recRepeatEndDate = rec.repeatEndDate();
            recMonthDay = rec.monthDay();
            recMonthWeek = rec.monthWeek();
            recMonthWeekday = parseMonthWeekday(rec.monthWeekday());
            recYearMonth = rec.yearMonth();
        }

        UpdateScheduleCommand command = UpdateScheduleCommand.of(
                accountId, scheduleId,
                request.title(), request.isAllDay(),
                startParts.date(), startParts.time(),
                endParts.date(), endParts.time(),
                request.location(), request.latitude(), request.longitude(),
                hasRecurrence, recPattern, recDays, recIntervalDays, recRepeatEndDate,
                recMonthDay, recMonthWeek, recMonthWeekday, recYearMonth);
        UpdateScheduleResult result = updateScheduleUseCase.execute(command);

        return ResponseEntity.ok(ResponseDto.ok(UpdateScheduleResponseDto.from(result)));
    }

    /**
     * D03.2 일정 삭제.
     */
    @DeleteMapping("/{schedule_id}")
    public ResponseEntity<ResponseDto<DeleteScheduleResponseDto>> deleteSchedule(
            @AccountID UUID accountId,
            @PathVariable("schedule_id") UUID scheduleId,
            @RequestParam(value = "delete_type", required = false) EDeleteType deleteType,
            @RequestParam(value = "target_date", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate targetDate) {

        DeleteScheduleCommand command = DeleteScheduleCommand.of(
                accountId, scheduleId, deleteType, targetDate);
        DeleteScheduleResult result = deleteScheduleUseCase.execute(command);

        return ResponseEntity.ok(ResponseDto.ok(DeleteScheduleResponseDto.from(result)));
    }

    /**
     * D03.3 반복일정 개별 인스턴스 수정.
     * 시간 필드(start_date/start_time/end_date/end_time)는 사용자 로컬 시각으로 수신하며,
     * Controller에서 timezone 기준으로 UTC 변환 후 Command에 전달한다.
     * targetDate는 인스턴스 식별 키(UTC 기준)이므로 변환하지 않는다.
     */
    @PatchMapping("/{schedule_id}/instance")
    public ResponseEntity<ResponseDto<UpdateRecurrenceInstanceResponseDto>> updateRecurrenceInstance(
            @AccountID UUID accountId,
            @PathVariable("schedule_id") UUID scheduleId,
            @Valid @RequestBody UpdateRecurrenceInstanceRequestDto request) {

        // 1. 사용자 타임존 결정: request에 명시되었으면 사용, 아니면 User.timezone fallback
        ZoneId userZone = resolveUserZone(request.timezone(), accountId);

        // 2. isAllDay 결정: request에 명시되었으면 그 값 사용, 아니면 timed로 간주하고 변환
        boolean isAllDay = Boolean.TRUE.equals(request.isAllDay());

        // 3. 사용자 로컬 시각 → UTC 변환 (targetDate는 인스턴스 식별 키이므로 변환 없음)
        var startParts = DateTimeUtil.toUtcParts(request.startDate(), request.startTime(), isAllDay, userZone);
        var endParts = DateTimeUtil.toUtcParts(request.endDate(), request.endTime(), isAllDay, userZone);

        // 반복 규칙 파라미터 추출 (this_and_future에서만 유효, Phase 75: monthly/yearly 4 필드 포함)
        ERecurrencePattern pattern = null;
        String days = null;
        Integer intervalDays = null;
        LocalDate repeatEndDate = null;
        Integer monthDay = null;
        Integer monthWeek = null;
        java.time.DayOfWeek monthWeekday = null;
        Integer yearMonth = null;

        if (request.recurrence() != null) {
            var rec = request.recurrence();
            pattern = rec.pattern();
            days = rec.days();
            intervalDays = rec.intervalDays();
            repeatEndDate = rec.repeatEndDate();
            monthDay = rec.monthDay();
            monthWeek = rec.monthWeek();
            monthWeekday = parseMonthWeekday(rec.monthWeekday());
            yearMonth = rec.yearMonth();
        }

        UpdateRecurrenceInstanceCommand command = UpdateRecurrenceInstanceCommand.of(
                accountId, scheduleId,
                request.targetDate(), request.editScope(),
                request.title(), request.isAllDay(),
                startParts.date(), startParts.time(),
                endParts.date(), endParts.time(),
                request.location(), request.latitude(), request.longitude(),
                pattern, days, intervalDays, repeatEndDate,
                monthDay, monthWeek, monthWeekday, yearMonth);
        UpdateRecurrenceInstanceResult result = updateRecurrenceInstanceUseCase.execute(command);

        return ResponseEntity.ok(ResponseDto.ok(UpdateRecurrenceInstanceResponseDto.from(result)));
    }

    /**
     * D03.4 .ics 파일 내보내기.
     */
    @PostMapping("/{schedule_id}/export-ics")
    public ResponseEntity<ResponseDto<ExportIcsScheduleResponseDto>> exportIcs(
            @AccountID UUID accountId,
            @PathVariable("schedule_id") UUID scheduleId) {

        ExportIcsScheduleQuery query = ExportIcsScheduleQuery.of(accountId, scheduleId);
        ExportIcsScheduleResult result = exportIcsScheduleUseCase.execute(query);

        return ResponseEntity.ok(ResponseDto.ok(ExportIcsScheduleResponseDto.from(result)));
    }

    /**
     * D03.6 메모 수정.
     * AI 재추천 없음, 크레딧 소비 없음. ScheduleMetaUpdatedEvent(MEMO) 발행.
     */
    @PatchMapping("/{schedule_id}/memo")
    public ResponseEntity<ResponseDto<UpdateScheduleMemoResponseDto>> updateScheduleMemo(
            @AccountID UUID accountId,
            @PathVariable("schedule_id") UUID scheduleId,
            @Valid @RequestBody UpdateScheduleMemoRequestDto request) {

        UpdateScheduleMemoCommand command = UpdateScheduleMemoCommand.of(
                accountId, scheduleId, request.memo());
        UpdateScheduleMemoResult result = updateScheduleMemoUseCase.execute(command);

        return ResponseEntity.ok(ResponseDto.ok(UpdateScheduleMemoResponseDto.from(result)));
    }

    /**
     * D03.7 색상 태그 수정.
     * AI 재추천 없음, 크레딧 소비 없음. ScheduleMetaUpdatedEvent(COLOR) 발행.
     */
    @PatchMapping("/{schedule_id}/color-tag")
    public ResponseEntity<ResponseDto<UpdateScheduleColorTagResponseDto>> updateScheduleColorTag(
            @AccountID UUID accountId,
            @PathVariable("schedule_id") UUID scheduleId,
            @Valid @RequestBody UpdateScheduleColorTagRequestDto request) {

        UpdateScheduleColorTagCommand command = UpdateScheduleColorTagCommand.of(
                accountId, scheduleId, request.colorTag());
        UpdateScheduleColorTagResult result = updateScheduleColorTagUseCase.execute(command);

        return ResponseEntity.ok(ResponseDto.ok(UpdateScheduleColorTagResponseDto.from(result)));
    }

    /**
     * D03.8 일정 상세 "처음 조회" 기록.
     * 멱등 호출(최초 1회만 조회 시각 기록, 이후 no-op). 이벤트 미발행, 크레딧 소비 없음.
     * FE 는 일정 상세를 처음 연 직후 본 API 를 호출하여 다음 조회부터 바텀시트가 접히도록 한다.
     */
    @PatchMapping("/{schedule_id}/detail-viewed")
    public ResponseEntity<ResponseDto<MarkScheduleDetailViewedResponseDto>> markScheduleDetailViewed(
            @AccountID UUID accountId,
            @PathVariable("schedule_id") UUID scheduleId) {

        MarkScheduleDetailViewedCommand command = MarkScheduleDetailViewedCommand.of(accountId, scheduleId);
        MarkScheduleDetailViewedResult result = markScheduleDetailViewedUseCase.execute(command);

        return ResponseEntity.ok(ResponseDto.ok(MarkScheduleDetailViewedResponseDto.from(result)));
    }

    /**
     * 사용자 타임존을 결정한다.
     * request에 timezone이 명시되었으면 해당 값을 사용하고,
     * 미전송(null)이면 UserProvider를 통해 서버에 저장된 사용자 기본 타임존을 조회한다.
     *
     * @throws CommonException 잘못된 timezone 문자열인 경우 INVALID_ARGUMENT
     */
    private ZoneId resolveUserZone(String timezone, UUID accountId) {
        if (timezone != null) {
            try {
                return ZoneId.of(timezone);
            } catch (Exception e) {
                throw new CommonException(CommonErrorCode.INVALID_ARGUMENT);
            }
        }
        return userProvider.getTimezone(accountId);
    }

    /**
     * MONTHLY_WEEK 패턴의 month_weekday("mon".."sun") 토큰을 DayOfWeek 로 변환한다.
     * null/blank/미지원 토큰은 INVALID_ARGUMENT 로 떨어뜨려 클라이언트에 잘못된 입력을 즉시 알린다.
     */
    private static java.time.DayOfWeek parseMonthWeekday(String token) {
        if (token == null || token.isBlank()) return null;
        return switch (token.trim().toLowerCase()) {
            case "mon" -> java.time.DayOfWeek.MONDAY;
            case "tue" -> java.time.DayOfWeek.TUESDAY;
            case "wed" -> java.time.DayOfWeek.WEDNESDAY;
            case "thu" -> java.time.DayOfWeek.THURSDAY;
            case "fri" -> java.time.DayOfWeek.FRIDAY;
            case "sat" -> java.time.DayOfWeek.SATURDAY;
            case "sun" -> java.time.DayOfWeek.SUNDAY;
            default -> throw new CommonException(CommonErrorCode.INVALID_ARGUMENT,
                    "month_weekday는 mon/tue/wed/thu/fri/sat/sun 만 허용됩니다.");
        };
    }
}
