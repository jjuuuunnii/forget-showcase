---
paths:
  - "**/core/**"
  - "**/api/**"
  - "**/presentation/**"
  - "**/external/**"
---

# 디렉토리 구조 가이드

## 2. 디렉토리 구조 가이드

### 2.1 전체 프로젝트 구조

```
project-root/
├── src/
│   ├── main/
│   │   ├── java/com/{company}/{project}/
│   │   │   ├── common/              # 공유 인프라 모듈
│   │   │   ├── external/            # 외부 서비스 연동 모듈
│   │   │   ├── presentation/        # 복합 뷰 계층 (여러 도메인 조합)
│   │   │   │
│   │   │   ├── {domain-a}/          # 도메인 모듈 A
│   │   │   ├── {domain-b}/          # 도메인 모듈 B
│   │   │   └── ...
│   │   │
│   │   └── resources/
│   │       ├── application.yml
│   │       ├── application-local.yml
│   │       ├── application-dev.yml
│   │       └── application-prod.yml
│   │
│   └── test/
│       ├── java/                    # main 구조 미러링
│       └── resources/
│           └── application-test.yml
│
├── build.gradle
├── Dockerfile.dev
├── Dockerfile.prod
├── docker-compose.yml
├── build.dev.sh
├── build.prod.sh
└── CLAUDE.md
```

### 2.2 도메인 모듈 표준 구조

모든 도메인 모듈은 **api/ + core/ 이중 계층**을 따릅니다.

```
{domain}/
│
├── api/                                  # [공개 계층] 다른 모듈이 참조 가능
│   ├── {Domain}Provider.java             # 다른 모듈에 데이터를 제공하는 인터페이스 (구현체는 core/ 내부)
│   └── dto/                              # 공개 DTO (모듈간 통신용)
│       └── {Domain}DetailDto.java
│
└── core/{domain}/                        # [내부 계층] 이 모듈 내부에서만 사용
    │
    ├── domain/                           # 도메인 모델
    │   ├── aggregate/                    # DDD Aggregate Root
    │   │   └── {Domain}.java
    │   ├── entity/                       # 도메인 엔티티 (Aggregate 하위)
    │   ├── event/                        # 도메인 이벤트
    │   │   └── {Action}{Domain}Event.java
    │   ├── policy/                       # 도메인 정책 (비즈니스 규칙)
    │   ├── type/                         # 도메인 Enum
    │   │   └── E{TypeName}.java
    │   └── vo/                           # Value Object (record 권장)
    │       └── {Name}.java
    │
    ├── application/                      # 애플리케이션 서비스
    │   ├── port/
    │   │   ├── in/                       # Inbound Port
    │   │   │   ├── usecase/              # UseCase 인터페이스
    │   │   │   │   └── {Action}{Domain}UseCase.java
    │   │   │   ├── command/              # 쓰기 요청 객체
    │   │   │   │   └── {Action}{Domain}Command.java
    │   │   │   ├── query/                # 읽기 요청 객체
    │   │   │   │   └── {Read}{Domain}{Criteria}Query.java
    │   │   │   └── result/               # 응답 객체
    │   │   │       └── {Action}{Domain}Result.java
    │   │   │
    │   │   └── out/                      # Outbound Port
    │   │       ├── Load{Domain}Port.java       # 읽기 전용
    │   │       ├── Save{Domain}Port.java       # 쓰기 전용
    │   │       ├── Check{Domain}Port.java      # 존재 확인
    │   │       └── {Domain}ExternalPort.java   # 외부 서비스 연동
    │   │
    │   ├── service/                      # UseCase 구현체
    │   │   └── {Action}{Domain}Service.java
    │   │
    │   ├── event/                        # 도메인 이벤트 핸들러
    │   │   └── {Domain}EventHandler.java
    │   │
    │   └── helper/                       # 유틸/헬퍼 (선택적)
    │
    └── adapter/                          # 어댑터 구현
        ├── in/                           # Inbound Adapter
        │   ├── web/                      # REST Controller
        │   │   ├── command/              # Command API (POST/PATCH/DELETE — DB 쓰기)
        │   │   │   └── {Domain}UserCommandController.java
        │   │   ├── internal/             # Internal API (GET — 검증/판단용, UI 노출 안됨)
        │   │   │   └── {Domain}UserInternalController.java
        │   │   └── dto/
        │   │       ├── request/
        │   │       │   └── {Action}{Domain}RequestDto.java
        │   │       └── response/
        │   │           └── {Action}{Domain}ResponseDto.java
        │   │
        │   └── provider/                 # api/{Domain}Provider 인터페이스의 구현체
        │       └── {Domain}ProviderImpl.java
        │
        └── out/                          # Outbound Adapter
            └── persistence/              # 영속성 어댑터
                ├── {Domain}PersistenceAdapter.java  # Port 구현체
                ├── {Domain}Mapper.java              # Domain ↔ JPA Entity 변환
                └── jpa/
                    ├── {Domain}JpaEntity.java
                    └── SpringData{Domain}Repository.java
```

### 2.3 api/ 디렉토리 가이드

`api/` 디렉토리는 **모듈 간 통신**을 위한 공개 인터페이스입니다.

| 배치 대상               | 설명                                                       |
| ----------------------- | ---------------------------------------------------------- |
| `{Domain}Provider.java` | 다른 모듈이 이 도메인의 데이터를 조회할 때 사용하는 **인터페이스** |
| `dto/`                  | 모듈 간 데이터 전달용 DTO                                  |

**배치하면 안 되는 것**: Controller, Service, Port, Adapter, **Provider 구현체** (이들은 `core/` 내부에 위치)

> **Provider는 인터페이스**로 `api/`에, **구현체(ProviderImpl)**는 `core/{domain}/adapter/in/provider/`에 위치합니다. 이렇게 하면 다른 모듈이 구체 클래스가 아닌 인터페이스에 의존하여 헥사고날 아키텍처 원칙(DIP)을 준수합니다.

### 2.4 common/ 모듈 구조

```
common/
├── config/                           # 설정 클래스
│   ├── security/                     # SecurityConfig, OAuth2Config
│   ├── database/
│   │   └── jpa/                      # JpaConfig
│   ├── quartz/                       # QuartzConfig (스케줄러 설정)
│   ├── clock/                        # ClockConfig (시간 제어, 테스트 용이성)
│   ├── async/                        # AsyncConfig (비동기 스레드 풀 설정)
│   ├── retry/                        # RetryConfig (Spring Retry 활성화)
│   ├── external/                     # ExternalConfig
│   └── restclient/                   # RestClientConfig
│
├── dto/                              # 공통 DTO
│   ├── ResponseDto.java              # API 표준 응답
│   ├── ExceptionDto.java             # 에러 응답
│   ├── ArgumentNotValidExceptionDto.java
│   ├── PageInfoDto.java              # 페이징 정보
│   └── SelfValidating.java           # 자체 검증 기본 클래스
│
├── domain/                           # 공통 도메인
│   ├── BaseDomain.java               # 도메인 기본 클래스
│   ├── vo/                           # 공통 Value Object
│   │   └── Coordinate.java
│   └── entity/
│       └── JpaBaseEntity.java        # JPA 기본 엔티티
│
├── exception/                        # 예외 처리
│   ├── definition/
│   │   └── ErrorCode.java            # 에러 코드 인터페이스 + CommonErrorCode enum
│   ├── handler/
│   │   └── GlobalExceptionHandler.java
│   ├── type/                         # 커스텀 예외 클래스
│   │   └── CommonException.java
│   └── aop/
│       └── EventExceptionAop.java
│
├── annotation/                       # 커스텀 어노테이션
│   └── bean/
│       ├── Port.java
│       ├── UseCase.java
│       ├── ProviderUseCase.java
│       ├── PersistenceAdapter.java
│       ├── WebAdapter.java
│       ├── OutboundAdapter.java
│       ├── SecurityAdapter.java
│       ├── Provider.java
│       ├── AsyncTransactionalEventListener.java
│       └── SyncTransactionalEventListener.java
│
├── constant/                         # 상수
│   ├── SecurityUrlPatterns.java
│   └── JwtConstants.java
│
├── utility/                          # 유틸리티
│   ├── DateTimeUtil.java
│   ├── JsonParseUtil.java
│   └── ...
│
├── resolver/                         # 파라미터 리졸버
│   ├── AccountIdArgumentResolver.java
│   └── RoleArgumentResolver.java
│
└── type/                             # 글로벌 enum
    └── ESecurityRole.java
```

### 2.5 external/ 모듈 구조

```
external/
├── openai/              # OpenAI API (자연어 파싱, 리마인드 추천, TTS, 날씨 안내, 색상 추천)
│   ├── OpenAiConfig.java           # record 기반 설정
│   ├── OpenAiClient.java           # API 클라이언트
│   └── OpenAiAdapter.java          # Port 구현체
│
├── weather/             # OpenWeatherMap API (날씨 데이터 조회)
│   ├── WeatherConfig.java
│   ├── WeatherClient.java
│   └── WeatherAdapter.java
│
├── google-calendar/     # Google Calendar API (양방향 동기화)
│   ├── GoogleCalendarConfig.java
│   ├── GoogleCalendarClient.java
│   └── GoogleCalendarAdapter.java
│
├── fcm/                 # Firebase Cloud Messaging (푸시 알림)
│   ├── FcmConfig.java
│   ├── FcmClient.java
│   └── FcmAdapter.java
│
└── voip/                # VoIP 전화 알림
    ├── VoipConfig.java
    ├── VoipClient.java
    └── VoipPhoneCallAdapter.java
```

### 2.6 도메인 간 의존성 규칙

#### 핵심 규칙

1. **`core/` 패키지 간 직접 참조 금지**: 도메인 A의 `core/`가 도메인 B의 `core/`를 직접 import할 수 없음
2. **다른 도메인 데이터 접근은 반드시 `api/{Domain}Provider` 경유**: Provider는 공개 계층(`api/`)에 위치하므로 참조 가능
3. **`common/`은 모든 도메인에서 참조 가능**, 어떤 도메인도 참조하지 않음
4. **`external/`은 도메인의 Outbound Port 구현체로만 접근**: 도메인 core에서 external을 직접 참조 불가
5. **순환 의존 절대 금지**: A → B → A 형태의 의존 불허
6. **도메인 간 통신은 Provider(동기) 또는 Domain Event(비동기) 사용**: 용도에 따라 적절한 방식 선택 (아래 판단 기준 참조)

#### 도메인 간 통신 방식 판단 기준

| 기준 | Provider (동기) | Domain Event (비동기) |
| --- | --- | --- |
| 호출 결과가 즉시 필요 | O | X |
| 호출 실패 시 원래 작업도 실패해야 함 | O | X |
| 부수 효과 (side effect) | X | O |
| 응답 시간에 민감하지 않음 | X | O |

**크로스 도메인 이벤트 핸들러 위치:**

이벤트를 발행하는 도메인이 아닌, **수신하는 도메인**의 `application/event/`에 핸들러를 배치합니다.

> **주의:** 수신 측 도메인은 발행 측의 `core/`를 직접 참조할 수 없으므로, 이벤트 클래스는 `common/` 또는 발행 측의 `api/` 패키지에 위치시킵니다.

> **ForGet 도메인 구성**: 도메인 모듈 매핑, 의존성 방향, use case 분류, 이벤트 카탈로그는
> [.claude/rules/domain/domain-overview.md](.claude/rules/domain/domain-overview.md)을 참조하세요.

#### ArchUnit 아키텍처 테스트

```java
@AnalyzeClasses(packages = "com.forget")
class ArchitectureTest {

    // core/ 패키지 간 직접 참조 금지
    @ArchTest
    static final ArchRule core_should_not_access_other_core_directly =
        slices().matching("..(*).core..")
            .should().notDependOnEachOther();

    // domain 계층은 adapter 계층에 의존하지 않음
    @ArchTest
    static final ArchRule domain_should_not_depend_on_adapter =
        noClasses().that().resideInAPackage("..domain..")
            .should().dependOnClassesThat().resideInAPackage("..adapter..");

    // application 계층은 adapter 계층에 의존하지 않음
    @ArchTest
    static final ArchRule application_should_not_depend_on_adapter =
        noClasses().that().resideInAPackage("..application..")
            .should().dependOnClassesThat().resideInAPackage("..adapter..");

    // ProviderImpl mutation 메서드(void return)는 @ConcurrencySafe 또는 @Transactional 필수
    @ArchTest
    static final ArchRule provider_mutation_methods_should_be_concurrency_safe =
        methods().that().areDeclaredInClassesThat().haveSimpleNameEndingWith("ProviderImpl")
            .and().arePublic()
            .and().haveRawReturnType(void.class)
            .should(HAVE_TRANSACTION_ANNOTATION);
}
```

### 2.7 presentation/ 계층 가이드

`presentation/`은 **2개 이상의 도메인 데이터를 조합하는 복합 뷰**를 처리하는 계층입니다.

#### 배치 기준

| 조건 | 위치 |
| --- | --- |
| 단일 도메인 CRUD | `{domain}/core/{domain}/adapter/in/web/` |
| 2개 이상 도메인 데이터 조합 뷰 | `presentation/` |
| View API (S01~S10 화면 단위 응답) | `presentation/` |

#### 디렉토리 구조

```
presentation/
├── query/                              # 복합 조회 컨트롤러 (화면 단위)
│   └── {Screen}ViewController.java
├── dto/
│   ├── request/
│   └── response/
│       └── {Screen}ViewResponseDto.java
└── assembler/                          # 여러 Provider 데이터 조합
    └── {Screen}ViewAssembler.java
```

#### 코드 예시

```java
// 복합 뷰 컨트롤러 — 홈 화면 (오늘의 일정 + 리마인드 + 날씨 조합)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/user/view")
public class HomeViewController {

    private final HomeViewAssembler homeViewAssembler;

    @GetMapping("/home")
    public ResponseDto<HomeViewResponseDto> getHomeView(@AccountID Long accountId) {
        return ResponseDto.ok(homeViewAssembler.assemble(accountId));
    }
}

// Assembler — 여러 Provider에서 데이터를 조합
@Component
@RequiredArgsConstructor
public class HomeViewAssembler {

    private final ScheduleProvider scheduleProvider;
    private final ReminderProvider reminderProvider;
    private final WeatherProvider weatherProvider;

    public HomeViewResponseDto assemble(Long accountId) {
        List<ScheduleDetailDto> todaySchedules = scheduleProvider.getTodaySchedules(accountId);
        List<ReminderDetailDto> upcomingReminders = reminderProvider.getUpcoming(accountId);
        WeatherDetailDto weather = weatherProvider.getCurrentWeather(accountId);

        return HomeViewResponseDto.of(todaySchedules, upcomingReminders, weather);
    }
}
```

**규칙:**
- 컨트롤러 네이밍: `{Screen}ViewController` (화면 단위)
- Assembler 네이밍: `{Screen}ViewAssembler`
- Assembler는 비즈니스 로직을 포함하지 않고, Provider에서 데이터를 가져와 조합만 담당
- Assembler에서 다른 도메인의 `core/`를 직접 참조하지 않고, 반드시 `api/{Domain}Provider` 경유
- **독립적인 Provider 호출은 병렬 실행으로 응답 시간 최적화** (아래 병렬 조회 패턴 참조)

```java
@Component
@RequiredArgsConstructor
public class HomeViewAssembler {

    private final ScheduleProvider scheduleProvider;
    private final ReminderProvider reminderProvider;
    private final WeatherProvider weatherProvider;
    private final TaskExecutor viewTaskExecutor;

    public HomeViewResponseDto assemble(Long accountId) {
        // 독립적인 3개 조회를 병렬 실행 — 응답 시간 = max(각 조회 시간)
        CompletableFuture<List<ScheduleDetailDto>> schedulesFuture =
            CompletableFuture.supplyAsync(
                () -> scheduleProvider.getTodaySchedules(accountId), viewTaskExecutor);
        CompletableFuture<List<ReminderDetailDto>> remindersFuture =
            CompletableFuture.supplyAsync(
                () -> reminderProvider.getUpcoming(accountId), viewTaskExecutor);
        CompletableFuture<WeatherDetailDto> weatherFuture =
            CompletableFuture.supplyAsync(
                () -> weatherProvider.getCurrentWeather(accountId), viewTaskExecutor);

        // 모든 조회 완료 대기 (타임아웃 5초)
        CompletableFuture.allOf(schedulesFuture, remindersFuture, weatherFuture)
            .orTimeout(5, TimeUnit.SECONDS)
            .join();

        return HomeViewResponseDto.of(
            schedulesFuture.join(),
            remindersFuture.join(),
            weatherFuture.join()
        );
    }
}
```

> **주의:** `@Transactional`은 CompletableFuture의 별도 스레드로 전파되지 않습니다. 각 Provider 내부에서 자체적으로 `@Transactional(readOnly = true)`를 선언해야 합니다.

**타임존 변환 패턴 (Assembler 계층):**

DB에는 UTC로 저장된 시간 데이터를 Assembler에서 사용자 타임존으로 변환합니다. 타임존 변환은 **Assembler/Controller가 유일한 변환 지점**이며, 도메인/서비스 계층에서는 항상 UTC를 사용합니다.

```java
@Component
@RequiredArgsConstructor
public class ScheduleDetailViewAssembler {

    private final UserProvider userProvider;
    private final ScheduleProvider scheduleProvider;
    private final ReminderProvider reminderProvider;
    private final WeatherProvider weatherProvider;

    public ScheduleDetailViewResponseDto assemble(Long scheduleId, Long accountId) {
        // 1. 사용자 타임존 조회
        ZoneId userZone = userProvider.getTimezone(accountId);

        // 2. 도메인 데이터 조회 (UTC 기준)
        ScheduleDetailDto schedule = scheduleProvider.getDetail(scheduleId);
        List<ReminderDetailDto> reminders = reminderProvider.getByScheduleId(scheduleId);

        // 3. UTC → 사용자 타임존 변환은 ResponseDto 생성 시점에 수행
        return ScheduleDetailViewResponseDto.of(
                schedule,
                DateTimeUtil.toUserTime(schedule.startDateTime(), userZone),
                DateTimeUtil.toUserTime(schedule.endDateTime(), userZone),
                reminders.stream()
                    .map(r -> ReminderViewDto.of(r, DateTimeUtil.toUserTime(r.remindAt(), userZone)))
                    .toList(),
                weatherProvider.getWeatherAdvice(scheduleId, schedule.startDate())
        );
    }
}
```

> **DateTimeUtil**: `common/util/DateTimeUtil.java`에 위치하며, `toUserTime(LocalDateTime utc, ZoneId zone)` → `ZonedDateTime` 변환을 제공합니다. 역변환 `toUtc(ZonedDateTime userTime)` → `LocalDateTime`도 포함합니다.

**AsyncConfig에 viewTaskExecutor 추가:**

```java
@Bean("viewTaskExecutor")
public TaskExecutor viewTaskExecutor() {
    ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
    executor.setCorePoolSize(10);
    executor.setMaxPoolSize(30);
    executor.setQueueCapacity(100);
    executor.setThreadNamePrefix("view-");
    executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
    executor.initialize();
    return executor;
}
```

**병렬 조회 적용 기준:**
- 2개 이상의 **독립적인** Provider 호출이 있는 Assembler에 적용
- 단일 Provider 호출 또는 의존성이 있는 조회는 순차 실행 유지

> **PRD 페이지별 계층 매핑은
> [.claude/rules/domain/](.claude/rules/domain/)을 참조하세요.**

> **반복일정, 구독/결제, 크레딧 시스템의 ForGet 도메인별 구현 상세는
> [.claude/rules/domain/](.claude/rules/domain/)을 참조하세요.**
