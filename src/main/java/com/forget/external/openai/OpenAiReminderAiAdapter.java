package com.forget.external.openai;

import com.forget.common.annotation.bean.OutboundAdapter;
import com.forget.common.domain.type.EAiProvider;
import com.forget.external.ai.AiRemind;
import com.forget.external.ai.AiRemindBlock;
import com.forget.external.ai.AiRemindRequest;
import com.forget.external.ai.AiRemindResult;
import com.forget.reminder.core.reminder.application.port.out.ReminderAiPort;
import com.forget.reminder.core.reminder.application.port.out.ReminderOpenAiPort;
import com.forget.reminder.core.reminder.domain.type.EEffectiveLabelReason;
import com.forget.reminder.core.reminder.domain.type.EReminderLanguage;
import com.forget.reminder.core.reminder.domain.type.EReminderReliabilityLabel;
import com.forget.reminder.core.reminder.domain.vo.UserReminderProfile;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Phase 103 신설 — {@link ReminderAiPort} 의 OpenAI 구현 어댑터.
 *
 * <p>기존 {@link ReminderOpenAiPort} 호출 결과를 벤더-중립 {@link AiRemindResult} 로 어댑팅한다.
 * OpenAI 는 12종 layout(blocks) 카탈로그를 반환하지 않으므로 {@code blocks=[]},
 * {@code webSearchInvocations=0} 으로 둔다. provider/modelName 만 추가로 채워 호출자가
 * AiCostLog provider 분기에 사용할 수 있게 한다.
 *
 * <p>빈 등록 게이팅: {@code forget.ai.remind.provider=openai} 일 때만 등록 (기본 anthropic →
 * matchIfMissing=false 로 닫힘). plan §6.1 ⑤ 의 "OpenAi*.java 코드 전체 보존" 정책에 따라 본 클래스도
 * 보존되며, 운영 회귀 시 yml 키만 토글해 fallback 경로를 살릴 수 있다.
 *
 * <p>{@code AiRemindRequest} 의 사용자 프로파일 필드는 String userProfileLabel / Boolean
 * userProfileLowConfidence 두 개로 압축되어 있어, 차원별(시간 슬롯·카테고리) 프로파일은 본 어댑터에서
 * 표현할 수 없다. 따라서 OpenAi 측 프롬프트로 전달할 프로파일은 {@link UserReminderProfile#empty()}
 * 로 우회한다 — effectiveLabel/effectiveLabelReason 만 사전 산정 결과를 그대로 흘려보내므로,
 * 사후 필터의 일관성은 호출자({@code GenerateAiRemindService}) 가 책임진다.
 */
@Slf4j
@OutboundAdapter(type = "openai-remind")
@ConditionalOnProperty(prefix = "forget.ai.remind", name = "provider", havingValue = "openai", matchIfMissing = false)
public class OpenAiReminderAiAdapter implements ReminderAiPort {

    private final ReminderOpenAiPort reminderOpenAiPort;
    private final OpenAiConfig config;

    public OpenAiReminderAiAdapter(ReminderOpenAiPort reminderOpenAiPort, OpenAiConfig config) {
        this.reminderOpenAiPort = reminderOpenAiPort;
        this.config = config;
    }

    @Override
    public AiRemindResult recommendReminders(AiRemindRequest request) {
        EReminderLanguage language = request.language() != null
                ? EReminderLanguage.valueOf(request.language())
                : EReminderLanguage.KO;
        EReminderReliabilityLabel effectiveLabel = request.effectiveLabel() != null
                ? EReminderReliabilityLabel.valueOf(request.effectiveLabel())
                : null;
        EEffectiveLabelReason effectiveLabelReason = request.effectiveLabelReason() != null
                ? EEffectiveLabelReason.valueOf(request.effectiveLabelReason().toUpperCase())
                : EEffectiveLabelReason.FALLBACK;

        ReminderOpenAiPort.AiRemindResult legacy = reminderOpenAiPort.recommendReminders(
                request.scheduleTitle(),
                request.timezone(),
                request.startDateTimeUtc(),
                request.endDateTimeUtc(),
                request.location(),
                language,
                request.currentDatetimeUtc(),
                UserReminderProfile.empty(),
                effectiveLabel,
                effectiveLabelReason
        );

        // 텍스트 정화(HTML/마크다운 strip+trim)와 길이 클램프(reason_short≤10, message.title≤255)는 모두
        // 상류 OpenAiAdapter(ReminderOpenAiPort 구현 + AiResponseJsonModule 보유 ObjectMapper)에서 선처리되어
        // legacy.recommendations() 가 이미 정화·클램프된 값을 담는다 (Phase 116, Anthropic 경로와 가드 동등화).
        List<AiRemind> reminders = legacy.recommendations().stream()
                .map(rec -> new AiRemind(
                        rec.remindAt() != null ? OffsetDateTime.of(rec.remindAt(), ZoneOffset.UTC) : null,
                        rec.remindOffset(),
                        rec.channel() != null ? rec.channel().name() : null,
                        rec.reason(),
                        rec.reasonShort(),
                        rec.messageTitle(),
                        rec.messageBody()
                ))
                .toList();

        return new AiRemindResult(
                reminders,
                List.<AiRemindBlock>of(),
                legacy.usage(),
                0,
                EAiProvider.OPENAI,
                config.model()
        );
    }
}
