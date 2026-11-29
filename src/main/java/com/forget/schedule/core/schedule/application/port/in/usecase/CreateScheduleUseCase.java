package com.forget.schedule.core.schedule.application.port.in.usecase;

import com.forget.common.annotation.bean.UseCase;
import com.forget.schedule.core.schedule.application.port.in.command.CreateScheduleCommand;
import com.forget.schedule.core.schedule.application.port.in.result.CreateScheduleResult;

/**
 * 일정 생성 UseCase.
 * 자연어 텍스트를 수신하여 크레딧 차감 → Redis PENDING → AI 분석 이벤트 발행 → requestId 즉시 반환.
 * 실제 AI 파싱 및 일정 생성은 비동기 이벤트 핸들러에서 수행한다.
 */
@UseCase
public interface CreateScheduleUseCase {

    CreateScheduleResult execute(CreateScheduleCommand command);
}
