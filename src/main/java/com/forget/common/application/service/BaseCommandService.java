package com.forget.common.application.service;

import com.forget.common.domain.BaseDomain;
import com.forget.common.exception.definition.CommonErrorCode;
import com.forget.common.exception.type.CommonException;
import org.springframework.context.ApplicationEventPublisher;

import java.util.UUID;
import java.util.function.Function;

/**
 * 모든 Command Service가 상속하는 추상 클래스.
 * 도메인 이벤트의 저장+발행을 구조적으로 보장하여 누락을 방지한다.
 *
 * 사용법:
 * - Port.save() 직접 호출 대신 반드시 saveAndPublishEvents() 사용
 * - 이벤트 등록은 Aggregate의 create()/상태변경 메서드에서 자동으로 수행
 */
public abstract class BaseCommandService {

    private final ApplicationEventPublisher eventPublisher;

    protected BaseCommandService(ApplicationEventPublisher eventPublisher) {
        this.eventPublisher = eventPublisher;
    }

    /**
     * Aggregate 저장 후 등록된 도메인 이벤트를 자동으로 발행하고 클리어한다.
     *
     * @param aggregate    저장할 Aggregate (이벤트가 등록된 상태)
     * @param saveFunction Port의 save 메서드 참조
     * @return 저장된 Aggregate (ID 할당 완료)
     */
    /**
     * 리소스 소유자 검증. 요청자와 리소스 소유자가 다르면 ACCESS_DENIED (403) 예외 발생.
     *
     * @param accountId       요청자 ID (JWT에서 추출)
     * @param resourceOwnerId 리소스 소유자 ID (Aggregate의 userId)
     */
    public static void validateOwnership(UUID accountId, UUID resourceOwnerId) {
        if (!resourceOwnerId.equals(accountId)) {
            throw new CommonException(CommonErrorCode.ACCESS_DENIED);
        }
    }

    protected <T extends BaseDomain> T saveAndPublishEvents(
            T aggregate, Function<T, T> saveFunction) {
        T saved = saveFunction.apply(aggregate);
        // 이벤트는 원본 aggregate에서 읽어야 한다.
        // saveFunction이 reconstitute된 새 객체를 반환하면 domainEvents가 소실되기 때문이다.
        aggregate.getDomainEvents().forEach(eventPublisher::publishEvent);
        aggregate.clearDomainEvents();
        return saved;
    }

    /**
     * Aggregate를 저장하되 이벤트 발행은 지연한다.
     * 복수 엔티티를 원자적으로 저장한 뒤 publishEvents()로 이벤트를 발행할 때 사용한다.
     *
     * @param aggregate    저장할 Aggregate (이벤트가 등록된 상태)
     * @param saveFunction Port의 save 메서드 참조
     * @return 저장된 Aggregate (ID 할당 완료, 이벤트는 원본 aggregate에 남아 있음)
     */
    protected <T extends BaseDomain> T saveOnly(
            T aggregate, Function<T, T> saveFunction) {
        return saveFunction.apply(aggregate);
    }

    /**
     * Aggregate에 등록된 도메인 이벤트를 발행하고 클리어한다.
     * saveOnly()로 저장을 지연한 뒤, 모든 저장이 완료된 후 호출한다.
     *
     * @param aggregate 이벤트가 등록된 원본 Aggregate
     */
    protected void publishEvents(BaseDomain aggregate) {
        aggregate.getDomainEvents().forEach(eventPublisher::publishEvent);
        aggregate.clearDomainEvents();
    }
}
