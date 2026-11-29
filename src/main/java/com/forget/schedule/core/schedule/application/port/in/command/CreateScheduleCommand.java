package com.forget.schedule.core.schedule.application.port.in.command;

import com.forget.common.dto.SelfValidating;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import java.util.UUID;

/**
 * 일정 생성 요청 객체.
 * 자연어 텍스트 + 타임존을 전달하여 AI 파싱을 트리거한다.
 */
@Getter
public class CreateScheduleCommand extends SelfValidating<CreateScheduleCommand> {

    @NotNull(message = "accountId는 필수 값입니다.")
    private final UUID accountId;

    @NotBlank(message = "자연어 입력 텍스트는 필수 값입니다.")
    @Size(max = 500, message = "자연어 입력 텍스트는 최대 500자까지 가능합니다.")
    private final String naturalText;

    @NotBlank(message = "타임존은 필수 값입니다.")
    private final String timezone;

    @NotBlank(message = "현재 시각은 필수 값입니다.")
    private final String currentDatetime;

    private CreateScheduleCommand(UUID accountId, String naturalText, String timezone, String currentDatetime) {
        this.accountId = accountId;
        this.naturalText = naturalText;
        this.timezone = timezone;
        this.currentDatetime = currentDatetime;
        this.validateSelf();
    }

    public static CreateScheduleCommand of(UUID accountId, String naturalText, String timezone, String currentDatetime) {
        return new CreateScheduleCommand(accountId, naturalText, timezone, currentDatetime);
    }
}
