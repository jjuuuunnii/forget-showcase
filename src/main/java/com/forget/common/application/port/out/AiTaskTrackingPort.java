package com.forget.common.application.port.out;

import com.forget.common.domain.type.EAiTaskStatus;
import com.forget.common.domain.type.EAiTaskType;
import com.forget.common.domain.vo.AiRequestInfo;
import com.forget.common.domain.vo.AiTaskInfo;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * AI 작업 상태 추적 포트.
 * Redis를 통해 AI 작업의 실시간 상태를 관리한다.
 *
 * - Request: D02.1 자연어 일정 생성 (request_id 기반, 다중 일정 생성 가능)
 * - Task: D03.1/D03.3/D02.2 개별 일정 단위 AI 작업 (schedule_id 기반)
 */
public interface AiTaskTrackingPort {

    // === Request 관련 (D02.1 자연어 일정 생성) ===

    /**
     * AI 요청 생성 (상태: PENDING).
     */
    void createRequest(UUID userId, UUID requestId, EAiTaskType type,
                       String naturalText, String timezone, String currentDatetime);

    /**
     * AI 요청 상태 전환.
     */
    void updateRequestStatus(UUID userId, UUID requestId, EAiTaskStatus status, String errorMessage);

    /**
     * AI 완료 후 생성된 schedule 연결.
     */
    void addScheduleToRequest(UUID userId, UUID requestId, UUID scheduleId);

    /**
     * request 단건 조회.
     */
    Optional<AiRequestInfo> getRequest(UUID userId, UUID requestId);

    /**
     * 사용자별 활성 request 목록 조회.
     */
    List<AiRequestInfo> getActiveRequests(UUID userId);

    /**
     * PENDING → PROCESSING 원자적 상태 전환 (CAS).
     * 이미 PROCESSING/COMPLETED/FAILED이면 false를 반환하여 이벤트 중복 처리를 방지한다.
     */
    boolean tryStartProcessingRequest(UUID userId, UUID requestId);

    /**
     * PROCESSING → PENDING 원자적 상태 전환 (CAS).
     * 자연어 v2 비동기 처리의 <b>일시적(transient)</b> 실패 후, 요청을 회복 가능 상태로 되돌려
     * 향후 재처리(Phase 113 주기 스윕)가 {@link #tryStartProcessingRequest}로 다시 재획득할 수 있게 한다.
     * 멱등: 이미 PENDING/COMPLETED/FAILED이면 no-op.
     *
     * @return PENDING으로 복원되면 true (PROCESSING이 아니었으면 false)
     */
    boolean resetRequestToPending(UUID userId, UUID requestId);

    // === Task 관련 (D03.1/D03.3/D02.2 schedule 단위) ===

    /**
     * AI 작업 생성 (상태: PENDING).
     */
    void createTask(UUID userId, UUID scheduleId, EAiTaskType type);

    /**
     * AI 작업 상태 전환.
     */
    void updateTaskStatus(UUID userId, UUID scheduleId, EAiTaskStatus status, String errorMessage);

    /**
     * task 단건 조회.
     */
    Optional<AiTaskInfo> getTask(UUID userId, UUID scheduleId);

    /**
     * 사용자별 활성 task 목록 조회.
     */
    List<AiTaskInfo> getActiveTasks(UUID userId);

    /**
     * PENDING → PROCESSING 원자적 상태 전환 (CAS).
     * 이미 PROCESSING/COMPLETED/FAILED이면 false를 반환하여 이벤트 중복 처리를 방지한다.
     */
    boolean tryStartProcessingTask(UUID userId, UUID scheduleId);

    // === 조건부 생성 (P25-2) ===

    /**
     * 기존 task가 없거나 COMPLETED/FAILED일 때만 PENDING task를 생성한다 (CAS).
     * PENDING/PROCESSING 상태인 기존 task가 있으면 생성을 거부하여 경쟁 조건을 방지한다.
     *
     * @return true: 생성 성공, false: 이미 처리 중인 task 존재 (생성 거부)
     */
    boolean createTaskIfIdle(UUID userId, UUID scheduleId, EAiTaskType type);

    // === 상태 전이 검증 포함 완료/실패 (P25-4, P25-5) ===

    /**
     * Request를 COMPLETED로 전환한다 (PROCESSING → COMPLETED 원자적 CAS).
     * 현재 상태가 PROCESSING이 아니면 무시한다.
     *
     * @return true: 전환 성공, false: 상태가 PROCESSING이 아님
     */
    boolean completeRequest(UUID userId, UUID requestId);

    /**
     * Request를 FAILED로 전환한다 (PROCESSING → FAILED 원자적 CAS).
     */
    boolean failRequest(UUID userId, UUID requestId, String errorMessage);

    /**
     * Task를 COMPLETED로 전환한다.
     * 현재 상태가 COMPLETED가 아닌 모든 상태에서 COMPLETED로 전환한다 (P25-5 completeTaskIfExists 대체).
     * 이미 COMPLETED이면 false를 반환한다.
     *
     * @return true: 전환 성공, false: 이미 COMPLETED
     */
    boolean completeTask(UUID userId, UUID scheduleId);

    /**
     * Task를 FAILED로 전환한다 (PROCESSING → FAILED 원자적 CAS).
     */
    boolean failTask(UUID userId, UUID scheduleId, String errorMessage);
}
