# 포게티(ForGet) 백엔드 — 핵심 코드 발췌

> ⚠️ **이 저장소는 전체 코드가 아니라 일부 코드입니다.**
> 원본은 비공개 저장소이며, 포트폴리오 열람을 위해 **자연어 일정 등록 → AI 해석 → 리마인더 예약 → 알림 발송** 흐름과 **AI 코딩 도구로 개발할 때 쓴 규칙·자동화 파일만** 골라 옮겼습니다.
> 원본 Java 파일 870개 중 31개만 담았기 때문에 **이 저장소만으로는 빌드되지 않습니다.**

## 서비스 소개

**포게티(ForGet)** 는 일정을 자주 깜빡하는 ADHD 성향 성인을 위한 일정 앱입니다. 자연어로 일정을 적으면 AI가 일정과 준비할 일을 해석하고, 알림 시점을 정해 푸시나 음성 전화로 알려 줍니다. App Store에 출시한 뒤 서비스를 종료했습니다.

- 기간: 2026.03 – 2026.06 (공동창업)
- 역할: 제품 기획과 백엔드 전담, 프론트엔드 개발자 1명과 협업
- 스택: Java 21, Spring Boot 4, Spring Data JPA, Quartz(JDBC JobStore), MySQL, Redis, OpenAI API, FCM, Twilio VoIP, ArchUnit
- **여기 담은 파일은 모두 본인이 처음 작성했습니다.** 일부 파일에는 다른 계정의 후속 수정이 들어 있습니다.

## 1. 일정 한 건이 알림이 되기까지

AI 해석에는 몇 초가 걸리고, 알림은 일정보다 한참 앞선 시점에 보내야 합니다. 그래서 **요청은 바로 돌려주고, AI 해석과 알림 예약은 이벤트로 이어 붙였습니다.**

```
[앱] POST /api/v1/user/schedule  (자연어 일정)
  │
  ▼ CreateScheduleService
  │   - Redis에 요청 상태 PENDING 기록 (AiTaskTrackingPort)
  │   - ScheduleAiAnalysisRequestedEvent 발행
  │   - requestId를 바로 반환 → 앱은 상태 조회 API로 결과를 확인
  │
  ▼ AiAnalysisEventHandler  (커밋 후 비동기, @AsyncTransactionalEventListener)
  │   - PENDING → PROCESSING 전환에 성공한 요청만 처리 (중복 처리 방지)
  │   - OpenAI로 자연어 해석 (ScheduleOpenAiPort → OpenAiAdapter)
  │   - 일정 저장 → ScheduleCreatedEvent 발행
  │
  ├─▶ reminder 모듈  ScheduleEventHandler
  │     - 같은 이벤트로 이미 리마인더를 만들었으면 건너뜀 (멱등 처리)
  │     - 이미 지난 일정은 저장·예약하지 않음
  │     - 리마인더 저장 → Quartz에 발송 작업 등록 (ReminderSchedulerService)
  │
  └─▶ analytics 모듈  ScheduleEventHandler
        - AI 호출 비용을 건별로 기록 (AiCostLog)

  (예약 시각)
  ▼ ReminderJob
      - 리마인더가 비활성이거나 일정이 삭제됐으면 발송하지 않음
        (일정 존재 확인이 실패하면 발송을 멈추고 Quartz 재시도에 맡김)
      - 사용자가 정한 조용한 시간이면 건너뜀
      - 채널별 발송: 푸시(FCM) / 전화(VoIP). VoIP 발송 요청에서 예외가 나면 FCM 푸시로 전환
```

| 파일 | 볼 부분 |
|---|---|
| `schedule/core/.../service/CreateScheduleService.java` | 요청 상태만 기록하고 바로 반환 |
| `schedule/core/.../event/AiAnalysisEventHandler.java` | 상태 전환으로 중복 처리 방지, 실패 시 요청 상태를 FAILED로 |
| `reminder/core/.../event/ScheduleEventHandler.java` | 멱등 처리, 지난 일정 차단, 반복 일정의 알림 시점 계산 |
| `reminder/core/.../adapter/out/ReminderJob.java` | 발송 전 확인 순서와 VoIP → FCM 전환 |
| `analytics/core/.../event/ScheduleEventHandler.java` | AI 호출 비용 기록 |

## 2. 모듈 구조 — 헥사고날 + 모듈 경계

도메인 모듈(일정·리마인더·사용자·분석·앱 버전)은 모두 같은 구조입니다.

```
{domain}/
├── api/    ← 다른 모듈이 볼 수 있는 유일한 경로 (Provider 인터페이스, 공개 이벤트)
└── core/   ← domain / application(port·service·event) / adapter(in·out)
```

모듈끼리는 동기 호출이면 `api/`의 Provider 인터페이스를, 비동기면 도메인 이벤트를 씁니다. 이 규칙은 **ArchUnit 테스트 15개**(`src/test/.../architecture/ArchitectureTest.java`)로 검사합니다. 다른 모듈의 `core` 직접 참조, 계층 역방향 의존, 모듈 간 순환 의존, 도메인 계층의 Spring 의존 등을 막습니다.

## 3. AI 코딩 도구로 개발한 방식

코드 작성에는 Claude Code를 썼고, 설계와 규칙 작성, 검토는 직접 했습니다. AI가 같은 기준으로 작업하도록 규칙과 자동화를 저장소 안에 두었습니다.

| 파일 | 하는 일 |
|---|---|
| `CLAUDE.md` | 아키텍처·핵심 규칙 요약 (모든 세션이 먼저 읽음) |
| `.claude/rules/04a-task-writing.md` | 작업 쪼개기 규칙: 태스크 1개 = 브랜치·PR 1개, 한 세션이 너무 커지면 나누는 기준 |
| `.claude/rules/04b-task-execution.md`, `04c-shared-principles.md` | 태스크 실행 순서와 공통 원칙 |
| `.claude/rules/arch/*.md` | 디렉터리 구조, 애플리케이션 계층 템플릿, 이벤트·스케줄러 규칙 (원본 규칙 문서 중 일부) |
| `.claude/hooks/` | 위험한 명령 차단(`pre-bash-guard.sh`), 작업 종료 시 컴파일·마이그레이션·변경 이력 확인 |
| `scripts/auto-task-runner.sh` | 무인 실행: 사용량이 한도에 가까우면 알림 후 멈춤, 다음 미완료 태스크 실행, 같은 태스크가 반복되면 중단, 진행 상황을 메신저로 알림 |

## 발췌하면서 바꾼 것·뺀 것

- `scripts/auto-task-runner.sh`, `scripts/auto-task-runner-polling.sh`: **원본에 들어 있던 알림용 웹훅 주소를 지우고**, 환경변수로만 받도록 바꿨습니다. 나머지 파일은 원본 그대로입니다.
- 자동 실행 스크립트는 실행하는 사람의 컴퓨터에 저장된 Claude Code 로그인 정보를 읽어 사용량을 조회합니다. 저장소에 토큰이나 키는 없습니다.
- 설정 파일(`application*.yml`, `.env`), 배포 스크립트, 서버 설정, 고객 검증 자료(인터뷰 기록 등)는 넣지 않았습니다. 접속 정보와 비밀값은 하나도 포함되어 있지 않습니다.
- 위 이유로 import 대상 상당수가 빠져 있습니다.
