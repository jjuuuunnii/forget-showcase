package com.forget.analytics.core.analytics.domain.aggregate;

import com.forget.analytics.core.analytics.domain.type.EApiType;
import lombok.EqualsAndHashCode;
import lombok.Getter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * AI 비용 추적 Aggregate Root.
 * 이벤트 수신 전용 도메인 — 다른 도메인이 analytics에 의존하지 않음.
 */
@Getter
@EqualsAndHashCode(onlyExplicitlyIncluded = true, callSuper = false)
public class AiCostLog {

    @EqualsAndHashCode.Include
    private final UUID id;

    private final UUID userId;
    private final UUID scheduleId;
    private final EApiType apiType;
    private final String modelName;
    private final Integer inputTokens;
    private final Integer outputTokens;
    private final BigDecimal costKrw;
    private final Integer callDuration;
    private final LocalDateTime createdAt;

    private AiCostLog(UUID id, UUID userId, UUID scheduleId, EApiType apiType,
                      String modelName, Integer inputTokens, Integer outputTokens,
                      BigDecimal costKrw, Integer callDuration, LocalDateTime createdAt) {
        this.id = id;
        this.userId = userId;
        this.scheduleId = scheduleId;
        this.apiType = apiType;
        this.modelName = modelName;
        this.inputTokens = inputTokens;
        this.outputTokens = outputTokens;
        this.costKrw = costKrw;
        this.callDuration = callDuration;
        this.createdAt = createdAt;
    }

    /**
     * 새 AiCostLog 생성 (일정 관련 AI 호출).
     */
    public static AiCostLog create(UUID userId, UUID scheduleId, EApiType apiType,
                                    String modelName, Integer inputTokens, Integer outputTokens,
                                    BigDecimal costKrw, LocalDateTime now) {
        return new AiCostLog(null, userId, scheduleId, apiType, modelName,
                inputTokens, outputTokens, costKrw, null, now);
    }

    /**
     * 전화 통화 AiCostLog 생성 (call_duration + 토큰/비용 포함).
     * inputTokens/outputTokens는 TTS·STT가 토큰을 보고하지 않는 채널에서는 null 허용.
     */
    public static AiCostLog createPhoneCall(UUID userId, UUID scheduleId, EApiType apiType,
                                             String modelName,
                                             Integer inputTokens, Integer outputTokens,
                                             BigDecimal costKrw,
                                             Integer callDuration, LocalDateTime now) {
        return new AiCostLog(null, userId, scheduleId, apiType, modelName,
                inputTokens, outputTokens, costKrw, callDuration, now);
    }

    /**
     * DB에서 복원.
     */
    public static AiCostLog reconstitute(UUID id, UUID userId, UUID scheduleId, EApiType apiType,
                                          String modelName, Integer inputTokens, Integer outputTokens,
                                          BigDecimal costKrw, Integer callDuration, LocalDateTime createdAt) {
        return new AiCostLog(id, userId, scheduleId, apiType, modelName,
                inputTokens, outputTokens, costKrw, callDuration, createdAt);
    }
}
