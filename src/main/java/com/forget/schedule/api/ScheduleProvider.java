package com.forget.schedule.api;

import com.forget.schedule.api.dto.AiBlocksPayloadDto;
import com.forget.schedule.api.dto.AiRequestStatusDto;
import com.forget.schedule.api.dto.AiTaskStatusBatchDto;
import com.forget.schedule.api.dto.AiTaskStatusDto;
import com.forget.schedule.api.dto.RecurringInstanceDto;
import com.forget.schedule.api.dto.ScheduleDetailDto;
import com.forget.schedule.api.dto.ScheduleRecurrenceDto;
import com.forget.schedule.api.type.ECreationMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 다른 도메인 모듈이 일정 데이터에 접근할 때 사용하는 Provider 인터페이스.
 * 구현체는 core/schedule/adapter/in/provider/ScheduleProviderImpl에 위치.
 */
public interface ScheduleProvider {

    /**
     * 일정 존재 여부 확인.
     * Reminder 도메인에서 Quartz Job 실행 시 삭제된 일정 가드로 사용.
     */
    boolean existsById(UUID scheduleId);

    /**
     * 일정 상세 조회.
     * Reminder/Presentation 계층에서 일정 데이터 필요 시 사용.
     */
    ScheduleDetailDto getScheduleDetail(UUID scheduleId);

    /**
     * 날짜 범위 기반 일정 목록 조회.
     * Presentation 계층(월별/주별 캘린더 뷰)에서 사용.
     */
    List<ScheduleDetailDto> getSchedulesByUserIdAndDateRange(UUID userId, LocalDate rangeStart, LocalDate rangeEnd);

    /**
     * 과거 일정 여부 판정.
     * Reminder 도메인에서 알림 발송 전 확인 시 사용.
     */
    boolean isPastSchedule(UUID scheduleId);

    /**
     * 반복일정 인스턴스의 과거 여부 판정.
     * Presentation 계층에서 target_date 기반 과거 판정 시 사용.
     */
    boolean isPastSchedule(UUID scheduleId, LocalDate targetDate);

    /**
     * 일정 상세 "처음 조회" 여부 판정 (Phase 109).
     *
     * <p>{@code firstDetailViewedAt == null}(아직 조회된 적 없음)이면 {@code true}.
     * presentation 계층(S04.1v2 일정 상세)이 응답 최상위 {@code is_first_detail_view} 필드를 채워
     * 바텀시트 기본 펼침/접힘을 분기하는 데 사용한다. {@code isPastSchedule} 과 동일하게
     * {@link #getScheduleDetail}/{@code ReadScheduleDetailUseCase} 읽기 경로를 미러링한다.</p>
     *
     * @param scheduleId 일정 ID
     * @return 아직 한 번도 상세 조회되지 않았으면 true
     */
    boolean isFirstDetailView(UUID scheduleId);

    /**
     * 반복 설정 조회.
     * Presentation 계층(일정 상세/수정 뷰)에서 반복 정보 표시 시 사용.
     *
     * @return 반복 설정 정보, 반복일정이 아니면 null
     */
    ScheduleRecurrenceDto getRecurrence(UUID scheduleId);

    /**
     * AI 리마인드 처리 완료 상태로 전환.
     * Reminder 도메인에서 AI 리마인드 생성/재추천 완료 후 호출.
     */
    void completeAiRemind(UUID scheduleId);

    /**
     * D02.4 수동 일정의 AI 리마인더 실패 시 환불 진입점.
     *
     * <p>Schedule이 MANUAL 모드이고 아직 FAILED 상태가 아니면 1크레딧 환불(AI_FAILURE_REFUND)
     * + {@code Schedule.failAiProcessing()} 호출. NATURAL이거나 이미 FAILED면 no-op.</p>
     *
     * <p>NATURAL은 자연어 흐름(AiAnalysisEventHandler)이 별도 환불 책임을 지므로 본 진입점은
     * 호출만 안전하게 받고 작업하지 않는다. 이미 FAILED인 경우는 재처리 멱등성 보호.</p>
     *
     * <p>호출처: reminder 도메인 {@code ScheduleEventHandler.onScheduleCreated} fallback catch 블록.
     * reminder 도메인이 {@code creationMode}를 직접 의식하지 않도록 환불 결정 책임을
     * schedule 도메인 내부에 캡슐화한 진입점이다.</p>
     */
    void failManualScheduleAiRemindWithRefund(UUID scheduleId);

    /**
     * Phase 110 P110-2 — v2(Claude) 일정의 AI 처리를 터미널 실패(FAILED)로 확정한다.
     *
     * <p>Schedule이 {@link ECreationMode#CLAUDE_V2}/{@link ECreationMode#MANUAL_V2} 모드이고
     * 아직 종료 상태(FAILED/COMPLETED)가 아니면 {@code Schedule.failAiProcessing()} 호출 → FAILED.
     * v1 모드(NATURAL/MANUAL)이거나 이미 종료 상태이면 no-op (멱등).</p>
     *
     * <p>{@link #failManualScheduleAiRemindWithRefund}(v1 MANUAL 전용)와 별개 진입점이다.
     * 수동 v2 일정의 비동기 AI 작업이 재시도를 모두 소진해 영구 실패(DEAD)했을 때,
     * common의 generic 실패 이벤트를 schedule 모듈 리스너가 받아 호출한다(ArchUnit common→도메인 금지 우회).
     * 그 결과 DB {@code ai_status}가 PROCESSING에 영구히 머물지 않고 FAILED로 확정된다.</p>
     *
     * <p>비동기 컨텍스트에서 호출되므로 구현체에 {@code @ConcurrencySafe}(REQUIRES_NEW +
     * Optimistic Lock 자동 재시도)가 부착된다 — {@code CLAUDE.md §9}.</p>
     *
     * @param scheduleId 일정 ID
     */
    void failV2AiProcessing(UUID scheduleId);

    /**
     * INT1 AI 요청 상태 조회 (request_id 기반 polling).
     * presentation/internal 계층에서 사용.
     */
    AiRequestStatusDto getAiRequestStatus(UUID userId, UUID requestId);

    /**
     * INT2 단건 AI 상태 조회 (schedule_id 기반 polling).
     * presentation/internal 계층에서 사용.
     */
    AiTaskStatusDto getAiTaskStatus(UUID userId, UUID scheduleId);

    /**
     * INT3 활성 AI 작업 배치 조회.
     * presentation/internal 계층에서 사용.
     */
    AiTaskStatusBatchDto getActiveAiTasks(UUID userId);

    /**
     * INT11 일정 생성 경로(creation_mode) 조회.
     *
     * <p>일정 상세 화면이 v1(`/api/v1/.../schedule-detail/info`)·v2(`/api/v2/...`, `ai_blocks` 포함)로
     * 분리되어, 프론트가 상세 진입 직전 어느 화면으로 열지 분기하는 데 사용한다.
     * {@link ECreationMode#CLAUDE_V2}=v2 상세, {@link ECreationMode#NATURAL}/{@link ECreationMode#MANUAL}=v1 상세.
     * 운영 DB의 기존 일정은 {@code creation_mode} 기본값 NATURAL 이므로 자동으로 v1 로 응답된다.</p>
     *
     * <p>presentation/internal 계층(INT11)에서 사용. 저장값을 그대로 노출만 한다.</p>
     *
     * @param scheduleId 일정 ID
     * @return 생성 경로
     */
    ECreationMode getCreationMode(UUID scheduleId);

    /**
     * Phase 119 — FE 색상 팔레트(color_options) 노출.
     *
     * <p>S05.1 수정 폼이 사용자가 선택 가능한 색상 목록을 hex 배열로 받기 위해 사용한다.
     * 팔레트는 {@code EColorTag} 7색(WORK..OTHER)의 hex를 선언 순서대로 반환한다.
     * presentation 계층(Assembler)이 schedule {@code core/} 의 {@code EColorTag} 를 직접 참조하지
     * 못하도록(ArchUnit {@code core_should_not_access_other_core}) 본 Provider 메서드를 경유한다.</p>
     *
     * @return 색상 팔레트 hex 리스트 (예: {@code ["#4285F4", ..., "#757575"]})
     */
    List<String> getColorPalette();

    /**
     * 반복일정의 가상 인스턴스 목록 조회.
     * Reminder 도메인에서 remindOffset → remindAt 변환 시 사용.
     *
     * @param scheduleId 마스터 Schedule.id
     * @param rangeStart 조회 범위 시작
     * @param rangeEnd   조회 범위 끝
     * @return 가상 인스턴스 목록 (예외 반영 완료)
     */
    List<RecurringInstanceDto> getRecurringInstances(UUID scheduleId, LocalDate rangeStart, LocalDate rangeEnd);

    /**
     * Phase 103 — AI 응답의 12종 layout blocks raw JSON 을 schedule 에 부여한다.
     *
     * <p>Reminder 도메인의 비동기 이벤트 핸들러({@code ScheduleEventHandler.onScheduleCreated})에서
     * {@code GenerateAiRemindUseCase} 호출 직후 결과의 {@code aiBlocksJson} 을 그대로 전달한다.
     * {@code blocksJson} 이 {@code null} 이면 이전 값을 보존하는 graceful no-op (도메인 가드).</p>
     *
     * <p>구현체는 비동기 컨텍스트에서 호출되므로 {@code @ConcurrencySafe}(REQUIRES_NEW +
     * Optimistic Lock 자동 재시도) 가 부착된다 — {@code CLAUDE.md §9}.</p>
     *
     * @param scheduleId 일정 ID
     * @param blocksJson Anthropic / OpenAI 응답의 blocks[] 직렬화 JSON (nullable)
     * @param now        생성 시각(UTC) — 호출자가 {@code Clock} 주입을 통해 전달
     */
    void attachAiBlocks(UUID scheduleId, String blocksJson, LocalDateTime now);

    /**
     * Phase 103 — 저장된 AI blocks raw JSON 을 조회한다.
     *
     * <p>v2 endpoint({@code INT2v2}, {@code S04.1v2})에서 raw passthrough 로 응답에 포함한다.
     * schedule 이 존재하지 않거나 ai_blocks 가 NULL 이면 {@link Optional#empty()} 를 반환한다.</p>
     *
     * <p>{@code generated_at} 까지 함께 노출이 필요한 호출자는 {@link #getAiBlocksPayload(UUID)} 를 사용한다.</p>
     *
     * @param scheduleId 일정 ID
     * @return blocks JSON 문자열 (생성되지 않았으면 empty)
     */
    Optional<String> getAiBlocks(UUID scheduleId);

    /**
     * Phase 106 P106-8 — 저장된 AI blocks raw JSON + 생성 시각을 단일 조회로 묶어 반환한다.
     *
     * <p>v2 endpoint {@code S04.1v2 일정 상세} 의 Assembler 가 {@code ai_blocks} + {@code ai_generated_at}
     * 응답 필드를 단일 DB 조회로 채우기 위해 도입. {@link #getAiBlocks(UUID)} 와 별개 유지 — 기존 호출자는
     * blocksJson 단독만 필요하므로 안전 호환을 위해 두 메서드를 공존시킨다.</p>
     *
     * <p>schedule 이 존재하지 않으면 {@link Optional#empty()}. schedule 은 존재하지만 ai_blocks/generated_at
     * 이 모두 null 이면 null 필드만 채워진 record 를 반환할 수 있다 (호출자가 isPresent + 필드 nullable 분기).</p>
     *
     * @param scheduleId 일정 ID
     * @return {@link AiBlocksPayloadDto} — blocksJson(nullable) + generatedAt(nullable, UTC)
     */
    Optional<AiBlocksPayloadDto> getAiBlocksPayload(UUID scheduleId);
}
