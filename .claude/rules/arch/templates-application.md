---
paths:
  - "**/application/**/*.java"
---

# 계층별 코드 템플릿 — Application + Port 계층

관련 문서: [templates-domain.md](.claude/rules/arch/templates-domain.md) | [templates-adapter.md](.claude/rules/arch/templates-adapter.md)

### 3.2 Application 계층

#### UseCase 인터페이스

```java
// 모듈 내부에서만 사용하는 UseCase
@UseCase
public interface CreateScheduleUseCase {
    CreateScheduleResult execute(CreateScheduleCommand command);
}

// 다른 모듈에서도 호출 가능한 UseCase
@ProviderUseCase
public interface ReadScheduleDetailUseCase {
    ReadScheduleDetailResult execute(ReadScheduleDetailQuery query);
}
```

#### Command (쓰기 요청 객체)

```java
@Getter
public class CreateScheduleCommand extends SelfValidating<CreateScheduleCommand> {

    @NotNull(message = "accountId는 필수 값입니다.")
    private final Long accountId;

    @NotBlank(message = "자연어 입력 텍스트는 필수 값입니다.")
    private final String naturalLanguageText;

    private CreateScheduleCommand(Long accountId, String naturalLanguageText) {
        this.accountId = accountId;
        this.naturalLanguageText = naturalLanguageText;
        this.validateSelf();
    }

    public static CreateScheduleCommand of(Long accountId, String naturalLanguageText) {
        return new CreateScheduleCommand(accountId, naturalLanguageText);
    }
}
```

**규칙:**

- `SelfValidating<T>` 상속 필수
- 생성자 `private` + `of()` 팩토리 메서드
- 생성자 마지막에 `this.validateSelf()` 호출
- Jakarta Validation 어노테이션으로 제약조건 정의

#### Query (읽기 요청 객체)

```java
@Getter
public class ReadScheduleDetailByScheduleIdQuery extends SelfValidating<ReadScheduleDetailByScheduleIdQuery> {

    @NotNull(message = "scheduleId는 필수 값입니다.")
    private final Long scheduleId;

    private ReadScheduleDetailByScheduleIdQuery(Long scheduleId) {
        this.scheduleId = scheduleId;
        this.validateSelf();
    }

    public static ReadScheduleDetailByScheduleIdQuery of(Long scheduleId) {
        return new ReadScheduleDetailByScheduleIdQuery(scheduleId);
    }
}
```

#### Result (응답 객체 — record 사용)

```java
public record ReadScheduleDetailResult(
        Long scheduleId,
        Long userId,
        String title,
        EAiStatus aiStatus,
        String colorTag
) {
    public static ReadScheduleDetailResult of(Long scheduleId, Long userId,
                                                String title, EAiStatus aiStatus, String colorTag) {
        return new ReadScheduleDetailResult(scheduleId, userId, title, aiStatus, colorTag);
    }
}
```

#### Service 구현체

```java
// BaseCommandService — 모든 Command Service가 상속하는 추상 클래스
// 도메인 이벤트의 저장+발행을 구조적으로 보장하여 누락을 방지
public abstract class BaseCommandService {

    private final ApplicationEventPublisher eventPublisher;

    protected BaseCommandService(ApplicationEventPublisher eventPublisher) {
        this.eventPublisher = eventPublisher;
    }

    /**
     * Aggregate 저장 후 등록된 도메인 이벤트를 자동으로 발행하고 클리어한다.
     * 모든 Command Service에서 Port.save() 대신 이 메서드를 사용할 것.
     *
     * @param aggregate 저장할 Aggregate (이벤트가 등록된 상태)
     * @param saveFunction Port의 save 메서드 참조
     * @return 저장된 Aggregate (ID 할당 완료)
     */
    protected <T extends BaseDomain> T saveAndPublishEvents(
            T aggregate, java.util.function.Function<T, T> saveFunction) {
        T saved = saveFunction.apply(aggregate);
        saved.getDomainEvents().forEach(eventPublisher::publishEvent);
        saved.clearDomainEvents();
        return saved;
    }
}
```

```java
@Service
public class CreateScheduleService extends BaseCommandService
        implements CreateScheduleUseCase {

    private final SaveSchedulePort saveSchedulePort;
    private final Clock clock;

    public CreateScheduleService(ApplicationEventPublisher eventPublisher,
                                  SaveSchedulePort saveSchedulePort,
                                  Clock clock) {
        super(eventPublisher);
        this.saveSchedulePort = saveSchedulePort;
        this.clock = clock;
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CreateScheduleResult execute(CreateScheduleCommand command) {
        // 1. 도메인 객체 생성 (이벤트는 create() 내부에서 자동 등록됨)
        Schedule schedule = Schedule.create(
                command.getAccountId(),
                command.getTitle(),
                command.getStartDate(),
                command.getStartTime(),
                command.getEndDate(),
                command.getEndTime(),
                command.getLocation(),
                command.getColorTag()
        );

        // 2. 저장 + 이벤트 발행 (한 줄로 완료 — 이벤트 누락 불가)
        Schedule saved = saveAndPublishEvents(schedule, saveSchedulePort::save);

        return CreateScheduleResult.of(saved.getId());
    }
}
```

> **주의:** 이벤트 발행은 반드시 `save()` 이후에 수행해야 합니다. `saveAndPublishEvents()`가 이를 구조적으로 보장합니다.
> 트랜잭션 롤백 시 이벤트가 발행되지 않도록 `@TransactionalEventListener(phase = AFTER_COMMIT)`과 함께 사용합니다.

**규칙:**
- 모든 Command Service는 `BaseCommandService`를 상속
- `Port.save()` 직접 호출 대신 반드시 `saveAndPublishEvents()` 사용
- 이벤트 등록은 Aggregate의 `create()`/상태변경 메서드에서 자동으로 수행
- Service에서 `registerXxxEvent()` 같은 별도 이벤트 등록 메서드를 호출하지 않음

**읽기 전용 Service:**

```java
@Service
@RequiredArgsConstructor
public class ReadScheduleDetailService implements ReadScheduleDetailUseCase {

    private final LoadSchedulePort loadSchedulePort;

    @Override
    @Transactional(readOnly = true)
    public ReadScheduleDetailResult execute(ReadScheduleDetailByScheduleIdQuery query) {
        Schedule schedule = loadSchedulePort.loadByIdOrElseThrow(query.getScheduleId());

        return new ReadScheduleDetailResult(
                schedule.getId(),
                schedule.getUserId(),
                schedule.getTitle(),
                schedule.getAiStatus(),
                schedule.getColorTag()
        );
    }
}
```

**규칙:**

- 네이밍: `[Action][Entity]Service`
- `@RequiredArgsConstructor` + `private final` 필드로 DI
- 도메인 이벤트: `ApplicationEventPublisher.publishEvent()` 사용

**@Transactional 전파 전략:**

| 컨텍스트 | propagation | readOnly | isolation |
| --- | --- | --- | --- |
| **일반 Command Service** | `REQUIRED` (기본값, 생략) | `false` | `READ_COMMITTED` |
| **Query Service** | `REQUIRED` (기본값, 생략) | `true` | - (생략) |
| **Event Handler 내 UseCase** | `REQUIRES_NEW` | `false` | `READ_COMMITTED` |

- 일반 Command/Query Service는 `REQUIRED`(기본값)를 사용하여 호출자의 트랜잭션에 참여
- `REQUIRES_NEW`는 **Event Handler에서 호출되는 Service에만** 적용 (이벤트가 별도 트랜잭션에서 실행되어야 하므로)
- 읽기 전용 Service는 `@Transactional(readOnly = true)`만 선언 (불필요한 설정 생략)

#### Event Handler

```java
@Component
@RequiredArgsConstructor
public class ScheduleEventHandler {

    private final GenerateAiRemindUseCase generateAiRemindUseCase;

    // 트랜잭션 커밋 후 비동기 실행 (AI 리마인드 생성)
    // 호출되는 Service(GenerateAiRemindService)는 @Transactional(propagation = REQUIRES_NEW) 사용
    @AsyncTransactionalEventListener
    public void onScheduleCreated(ScheduleCreatedEvent event) {
        generateAiRemindUseCase.execute(
                GenerateAiRemindCommand.of(event.getScheduleId(), event.getUserId())
        );
    }

    // 트랜잭션 커밋 후 동기 실행
    @SyncTransactionalEventListener
    public void onScheduleDeleted(ScheduleDeletedEvent event) {
        // 동기 처리 로직
    }
}
```

**이벤트 핸들러 멱등성 보장 규칙:**

비동기 이벤트 핸들러는 실패 후 재처리될 수 있으므로, **멱등성(Idempotency)**을 반드시 보장해야 합니다.

```java
// 멱등성 보장 패턴 — 상태 확인 후 처리
@AsyncTransactionalEventListener
public void onScheduleCreated(ScheduleCreatedEvent event) {
    // 이미 처리된 이벤트인지 확인 (멱등성 보장)
    if (checkReminderPort.existsByScheduleId(event.getScheduleId())) {
        log.info("이미 처리된 이벤트, 스킵: scheduleId={}", event.getScheduleId());
        return;
    }
    generateAiRemindUseCase.execute(
            GenerateAiRemindCommand.of(event.getScheduleId(), event.getUserId())
    );
}
```

### 3.3 Port 계층

#### Outbound Port 분류

| Port 타입    | 네이밍                   | 책임                  | 예시                                    |
| ------------ | ------------------------ | --------------------- | --------------------------------------- |
| **읽기**     | `Load{Domain}Port`       | 데이터 조회           | `LoadSchedulePort`                      |
| **쓰기**     | `Save{Domain}Port`       | 데이터 저장/수정/삭제 | `SaveSchedulePort`                      |
| **존재확인** | `Check{Domain}Port`      | 존재 여부 확인        | `CheckSchedulePort`                     |
| **외부연동** | `{Domain}{External}Port` | 외부 서비스 호출      | `ScheduleFcmPort`, `ScheduleOpenAiPort` |

```java
// 읽기 포트
@Port
public interface LoadSchedulePort {
    Optional<Schedule> loadById(Long scheduleId);
    Schedule loadByIdOrElseThrow(Long scheduleId);
    List<Schedule> loadByUserId(Long userId);
}

// 쓰기 포트
@Port
public interface SaveSchedulePort {
    Schedule save(Schedule schedule);
    void delete(Schedule schedule);  // Soft Delete — 도메인에서 softDelete() 호출 후 영속화
}

// 존재 확인 포트
@Port
public interface CheckSchedulePort {
    boolean existsById(Long scheduleId);
    boolean existsByUserIdAndSource(Long userId, EScheduleSource source);
}

// 외부 연동 포트
@Port
public interface ScheduleOpenAiPort {
    AiParseResult parseNaturalLanguage(String text);
}
```
