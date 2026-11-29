---
paths:
  - "**/*Event*.java"
  - "**/*Job*.java"
  - "**/*Handler*.java"
  - "**/quartz/**"
---

# 이벤트 및 스케줄러 시스템

## 7. 이벤트 및 스케줄러 시스템

### 7.1 Domain Event (동기/비동기)

**등록:** Aggregate 내부에서 `registerEvent()`로 이벤트 등록
**발행:** Service에서 save 후 `getDomainEvents().forEach(eventPublisher::publishEvent)` 호출
**수신:** `@AsyncTransactionalEventListener` 또는 `@SyncTransactionalEventListener`

```
Aggregate.create()에서 이벤트 자동 등록 → BaseCommandService.saveAndPublishEvents()로 save + 발행 → 트랜잭션 커밋 후 → EventHandler → UseCase 실행
```

**이벤트 발행 표준 패턴:**
```java
// 1. Aggregate의 create()/상태변경 메서드에서 이벤트 자동 등록 (개발자가 별도 호출할 필요 없음)
Schedule schedule = Schedule.create(...);  // 내부에서 registerEvent() 자동 호출

// 2. BaseCommandService.saveAndPublishEvents()로 저장 + 이벤트 발행 (한 줄로 완료)
Schedule saved = saveAndPublishEvents(schedule, saveSchedulePort::save);
```

**주의사항:**
- `saveAndPublishEvents()`가 save → 이벤트 발행 → 클리어를 구조적으로 보장
- `@TransactionalEventListener(phase = AFTER_COMMIT)`이 트랜잭션 커밋 후 실행을 보장
- 비동기 이벤트 핸들러는 반드시 **멱등성**을 보장 (중복 처리 방지)
- Port.save() 직접 호출 금지 — 반드시 `saveAndPublishEvents()` 경유

### 7.2 Quartz Scheduler (리마인드 알림 스케줄링)

Quartz Scheduler를 사용하여 리마인드 알림을 스케줄링합니다. JDBC JobStore를 통해 Job/Trigger를 MySQL에 영속화하며, 서버 재시작 시 자동 복구됩니다.

#### Quartz 설정

```yaml
spring:
  quartz:
    job-store-type: jdbc
    jdbc:
      initialize-schema: always
    properties:
      org.quartz.scheduler.instanceName: ForGetScheduler
      org.quartz.scheduler.instanceId: AUTO
      org.quartz.jobStore.class: org.quartz.impl.jdbcjobstore.JobStoreTX
      org.quartz.jobStore.driverDelegateClass: org.quartz.impl.jdbcjobstore.StdJDBCDelegate
      org.quartz.jobStore.tablePrefix: QRTZ_
      org.quartz.jobStore.isClustered: true
      org.quartz.threadPool.threadCount: 10
```

#### Quartz Job DI 설정

Quartz Job은 Spring Bean이 아니므로 별도의 설정이 필요합니다:

```java
// AutowiringSpringBeanJobFactory — Quartz Job에 Spring Bean 주입 지원
public class AutowiringSpringBeanJobFactory extends SpringBeanJobFactory
        implements ApplicationContextAware {

    private transient AutowireCapableBeanFactory beanFactory;

    @Override
    public void setApplicationContext(ApplicationContext context) {
        beanFactory = context.getAutowireCapableBeanFactory();
    }

    @Override
    protected Object createJobInstance(TriggerFiredBundle bundle) throws Exception {
        Object job = super.createJobInstance(bundle);
        beanFactory.autowireBean(job);
        return job;
    }
}

// QuartzConfig에 등록
@Configuration
public class QuartzConfig {

    @Bean
    public SpringBeanJobFactory springBeanJobFactory(ApplicationContext context) {
        AutowiringSpringBeanJobFactory factory = new AutowiringSpringBeanJobFactory();
        factory.setApplicationContext(context);
        return factory;
    }

    @Bean
    public SchedulerFactoryBean schedulerFactoryBean(SpringBeanJobFactory jobFactory, DataSource dataSource) {
        SchedulerFactoryBean factory = new SchedulerFactoryBean();
        factory.setJobFactory(jobFactory);
        factory.setDataSource(dataSource);
        return factory;
    }
}
```

#### Reminder Job 구현

```java
// 리마인드 발송 Job — Setter 주입 사용 (Quartz Job은 생성자 주입 불가)
public class ReminderJob implements Job {

    private SendReminderUseCase sendReminderUseCase;

    @Autowired
    public void setSendReminderUseCase(SendReminderUseCase sendReminderUseCase) {
        this.sendReminderUseCase = sendReminderUseCase;
    }

    @Override
    public void execute(JobExecutionContext context) throws JobExecutionException {
        JobDataMap dataMap = context.getJobDetail().getJobDataMap();
        Long reminderId = dataMap.getLong("reminderId");
        String channel = dataMap.getString("channel");

        sendReminderUseCase.execute(
                SendReminderCommand.of(reminderId, channel)
        );
    }
}
```

#### Trigger 생성 패턴

```java
@Component
@RequiredArgsConstructor
public class ReminderSchedulerService {

    private final Scheduler scheduler;

    // 비반복일정: SimpleTrigger (절대 시각 기반)
    public void scheduleReminder(Long reminderId, LocalDateTime remindAt, String channel) {
        JobDetail jobDetail = JobBuilder.newJob(ReminderJob.class)
                .withIdentity("reminder-" + reminderId)
                .usingJobData("reminderId", reminderId)
                .usingJobData("channel", channel)
                .storeDurably()
                .build();

        SimpleTrigger trigger = TriggerBuilder.newTrigger()
                .withIdentity("trigger-reminder-" + reminderId)
                .startAt(Date.from(remindAt.atZone(ZoneId.of("UTC")).toInstant()))
                .withSchedule(SimpleScheduleBuilder.simpleSchedule()
                        .withMisfireHandlingInstructionFireNow())
                .build();

        scheduler.scheduleJob(jobDetail, trigger);
    }

    // 리마인드 취소
    public void cancelReminder(Long reminderId) {
        scheduler.deleteJob(JobKey.jobKey("reminder-" + reminderId));
    }
}
```

#### 스케줄링 흐름

```
1. 일정 생성/수정 → Reminder 레코드 생성
2. Reminder + Quartz Job/Trigger를 DB(QRTZ_* 테이블)에 등록
3. Trigger 발화 시각 도달 → ReminderJob 실행
4. 조용한 시간 확인 → 차단 여부 판단
5. 채널별 발송: push → FCM, phone_call → VoIP Push 전화 알림
6. 서버 재시작 시 JDBC JobStore에서 자동 복구
```

#### ReminderJob.execute() 내부 흐름 상세

```
ReminderJob.execute(JobExecutionContext context):
  1. JobDataMap에서 reminderId 추출
  2. Reminder 조회 (is_enabled=true 확인, false면 스킵)
  3. UserProvider.getUser(reminder.getUserId()) 호출 (동기 Provider)
  4. 조용한 시간 판정:
     → 사용자 타임존으로 현재 시각 변환: ZonedDateTime.now(user.getTimezone())
     → user.isInQuietTime(currentUserTime) 호출
     → 차단 시: 로그 기록 + 발송 스킵 (Quartz Trigger는 삭제하지 않음 — 이미 발화됨)
  5. 채널별 분기:
     → push: FCMNotificationPort.send(deviceTokens, reminderMessage)
     → phone_call: VoipPhoneCallPort.sendVoipPush(user.getPhoneNumber(), reminder)
        → PhoneCallLog 생성 (status=INITIATED)
  6. ReminderFiredEvent 발행 (analytics 도메인 수신)
```

> **QuietTimePolicy**: User Aggregate의 `isInQuietTime()` 메서드가 조용한 시간 판정 로직을 담당합니다.
> 자정 넘김(예: 22:00 ~ 07:00) 처리가 포함되어 있으며, 조용한 시간 미설정(null) 시 항상 false를 반환합니다.

### 7.3 동시성 제어 전략

**비동기 핸들러에서 호출되는 Provider mutation 은 반드시 `@ConcurrencySafe`를 부착합니다.** `@ConcurrencySafe`는 `REQUIRES_NEW` 트랜잭션 전파 + Optimistic Lock 충돌 시 자동 재시도(최대 3회, 지수 백오프)를 메타 어노테이션 하나로 보장합니다. 도메인 메서드는 종료 상태(COMPLETED/FAILED) 가드로 멱등성을 보장합니다.

**Optimistic Locking**을 기본 동시성 제어 전략으로 채택합니다. 같은 데이터를 동시에 수정하는 경우 먼저 커밋한 트랜잭션이 성공하고, 나중에 커밋하는 트랜잭션은 `OptimisticLockException`이 발생합니다.

**구현:**
- `JpaBaseEntity`의 `@Version` 필드가 자동으로 버전을 관리
- JPA가 UPDATE 쿼리에 `WHERE version = ?` 조건을 자동 추가
- 버전 불일치 시 `OptimisticLockException` → `CommonErrorCode.CONCURRENT_MODIFICATION` (409 Conflict)

**적용 범위:**
- 모든 도메인 Aggregate는 `BaseDomain`을 상속하므로 자동으로 Optimistic Locking 적용
- Mapper에서 `version` 필드를 Domain ↔ JPA Entity 간 양방향 매핑 필수

**흐름:**
```
1. 클라이언트 A: 일정 조회 (version=1)
2. 클라이언트 B: 같은 일정 조회 (version=1)
3. 클라이언트 A: 일정 수정 → UPDATE ... WHERE version=1 → 성공 (version=2)
4. 클라이언트 B: 일정 수정 → UPDATE ... WHERE version=1 → 실패 (OptimisticLockException)
5. 클라이언트 B: 409 Conflict 응답 → 재조회 후 재시도
```

### 7.4 이벤트 실패 처리 전략

비동기 이벤트 핸들러는 실패 후 조용히 무시될 수 있으므로, 실패 이벤트를 DB에 저장하고 재처리하는 전략이 필요합니다.

#### EventExceptionAop

```java
@Aspect
@Component
@Slf4j
@RequiredArgsConstructor
public class EventExceptionAop {

    private final SaveFailedEventPort saveFailedEventPort;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /**
     * @AsyncTransactionalEventListener가 붙은 메서드에서 예외 발생 시
     * 실패 이벤트를 DB에 저장하여 추후 재처리할 수 있도록 함
     */
    @AfterThrowing(
        pointcut = "@annotation(com.forget.common.annotation.bean.AsyncTransactionalEventListener)",
        throwing = "ex"
    )
    public void handleEventFailure(JoinPoint joinPoint, Throwable ex) {
        Object[] args = joinPoint.getArgs();
        if (args.length > 0) {
            Object event = args[0];
            log.error("비동기 이벤트 처리 실패: event={}, error={}",
                      event.getClass().getSimpleName(), ex.getMessage(), ex);

            try {
                saveFailedEventPort.save(FailedEvent.create(
                    event.getClass().getName(),
                    objectMapper.writeValueAsString(event),
                    ex.getMessage(),
                    LocalDateTime.now(clock)
                ));
            } catch (Exception saveEx) {
                log.error("실패 이벤트 저장도 실패: {}", saveEx.getMessage(), saveEx);
            }
        }
    }
}
```

#### FailedEvent 도메인

```java
// common/domain/entity/ 에 위치
@Entity
@Table(name = "failed_events")
public class FailedEventJpaEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String eventType;        // 이벤트 클래스 FQCN

    @Column(columnDefinition = "TEXT", nullable = false)
    private String eventPayload;     // JSON 직렬화된 이벤트

    @Column(nullable = false)
    private String errorMessage;

    @Column(nullable = false)
    private Integer retryCount;      // 재시도 횟수 (기본 0)

    @Column(nullable = false)
    private LocalDateTime failedAt;

    private LocalDateTime nextRetryAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private EFailedEventStatus status; // PENDING, RETRYING, RESOLVED, DEAD
}
```

#### 재처리 흐름

```
이벤트 실패 → EventExceptionAop → failed_events 테이블 저장 (status=PENDING)
    ↓
RetryFailedEventsJob (Quartz, 5분 주기)
    → PENDING/RETRYING 상태 이벤트 조회
    → 이벤트 역직렬화 → ApplicationEventPublisher로 재발행
    → 성공 시 status=RESOLVED
    → 실패 시 retryCount++ → 3회 초과 시 status=DEAD
    ↓
DEAD 상태 → 관리자 알림/로깅 (수동 확인 필요)
```

**규칙:**
- 최대 재시도 횟수: 3회
- 재시도 간격: 5분 (Quartz 스케줄러 주기)
- DEAD 상태 이벤트는 수동 확인 후 처리 (관리자 알림)
