package com.forget.analytics.core.analytics.application.port.out;

import com.forget.analytics.core.analytics.domain.aggregate.AiCostLog;
import com.forget.common.annotation.bean.Port;

/**
 * AiCostLog 저장 포트.
 */
@Port
public interface SaveAiCostLogPort {
    AiCostLog save(AiCostLog aiCostLog);
}
