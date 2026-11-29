# ForGetee — 스마트 캘린더 MVP 백엔드

## 언어 규칙
- 응답/코드 주석/커밋 메시지/문서: **한국어**
- 변수/함수/클래스명: **영어**

## 빌드 & 테스트
```bash
./gradlew clean build          # 전체 빌드
./gradlew test                 # 테스트만
./gradlew clean build -x test  # 테스트 제외 빌드
```

## 기술 스택
Java 21, Spring Boot 4.0.4, Spring Security 7, Spring Data JPA, Quartz (JDBC JobStore), Gradle

## 아키텍처: Hexagonal + CQRS + DDD

### 의존성 방향 (역전 절대 금지)
```
Domain → Application → Adapter
```

### 모듈 구조
```
{domain}/
  api/         → Provider 인터페이스 + 공개 DTO (외부 모듈이 참조하는 유일한 경로)
  core/        → 내부 구현 (외부 모듈이 직접 import 금지)
    domain/        → Aggregate, VO(record), Event, Policy, Enum(E접두사)
    application/   → UseCase, Command/Query, Service, Port(interface), EventHandler
    adapter/
      in/  → controller/(Command), provider/
      out/ → persistence/, external/
```

### CQRS 분리

| 유형 | HTTP | Controller 위치 | Controller 접미사 | URL 패턴 | 비고 |
|------|------|----------------|-------------------|----------|------|
| Command | POST/PATCH/DELETE | `core/{domain}/adapter/in/web/command/` | `{Domain}{Role}CommandController` | `/api/v1/user/{domain}/{resource}` | 상태 변경 |
| View | GET | `presentation/query/` | `{Screen}ViewController` | `/api/v1/user/view/{screen}/{resource}` | 화면 데이터 조회 (단일/다중 도메인) |
| Internal | GET | `presentation/internal/` | `{Domain}{Role}InternalController` | `/api/v1/user/internal/{domain}/{resource}` | 검증/상태 조회용 (view 데이터 조합이 아닌 GET) |

### 모듈 간 통신
- **동기**: Provider 인터페이스 (`api/` 계층에 정의)
- **비동기**: Domain Event (`@AsyncTransactionalEventListener`)

## 핵심 규칙

### 1. Clock 주입 (UTC)
`LocalDateTime.now()` 직접 호출 **절대 금지**. Service에서 `Clock` 빈 주입 후 `LocalDateTime.now(clock)` 사용.
모든 시간은 UTC 저장. 타임존 변환은 Controller/Assembler(표시 계층)에서만.

### 2. Soft Delete
물리 삭제 금지. 반드시 도메인 Aggregate의 `softDelete(now)` 메서드로 처리.
- `deletedAt`: 도메인이 관리 (JPA Auditing 아님)
- `createdAt/updatedAt`: JPA Auditing이 관리 (도메인이 설정 금지)
- JPA Entity에 `@SQLRestriction("deleted_at IS NULL")` 필수

### 3. 도메인 이벤트
Aggregate 내부에서 `registerEvent()` → Service에서 `saveAndPublishEvents()` 호출.
`port.save()` 직접 호출 금지.

### 4. Optimistic Locking
`@Version` 필드 기반. Mapper에서 domain→entity 변환 시 **version 값 반드시 복원**.

### 5. Self-Validating
Command/Query 객체는 `SelfValidating` 상속, 생성 시점에 유효성 검사 수행.

### 6. BaseCommandService
모든 Command Service는 `BaseCommandService` 상속 필수 (이벤트 발행 보장).

### 7. 외부 API 호출
`@Retryable` 사용. 수동 retry 루프 금지. Config/Client/Adapter 3계층 구조 유지.

### 8. Quartz Job
setter 주입 사용 (생성자 주입 규칙의 유일한 예외).

### 9. 비동기 핸들러 동시성
비동기 핸들러에서 호출되는 Provider mutation 은 `@ConcurrencySafe` 부착 (REQUIRES_NEW + Optimistic Lock retry 자동 적용).

## 금지사항
- ❌ `LocalDateTime.now()` → `Clock` 주입
- ❌ 물리 삭제 → `softDelete(now)`
- ❌ `spring.jpa.open-in-view: true`
- ❌ 도메인 객체에 `@Setter` → 도메인 메서드만
- ❌ `port.save()` 직접 호출 → `saveAndPublishEvents()`
- ❌ core/ 패키지 간 직접 import → Provider 인터페이스
- ❌ 수동 retry 루프 → `@Retryable`
- ❌ 도메인에서 `createdAt/updatedAt` 설정 → JPA Auditing이 처리

## .claude/ 자동화 (Phase 92 이후 도입)

규칙 텍스트는 보강만 한다 — 강제는 훅·슬래시 커맨드·메모리가 담당.

| 영역 | 경로 | 역할 |
|------|------|------|
| 훅 (PreToolUse Bash) | `.claude/hooks/pre-bash-guard.sh` | main/dev/master force push & `rm -rf /` 차단 / `gradlew clean*` · `git reset --hard` 경고 |
| 훅 (Stop) | `.claude/hooks/stop-java-check.sh` | uncommitted Java 변경 감지 시 사용자 알림 |
| 훅 (Stop) | `.claude/hooks/stop-changelog-check.sh` | forget-spec API 문서 수정 시 CHANGELOG.md 동시 갱신 누락 알림 |
| 훅 (Stop) | `.claude/hooks/stop-migration-check.sh` | `*JpaEntity.java` 변경 시 대응 Flyway 마이그레이션(V{n}) 동반 누락 알림 (ddl-auto: validate 보조 가드, arch §8.4) |
| 슬래시 커맨드 | `.claude/commands/next-task.md` | TASKS.md 첫 미완료 태스크 식별 + `/clear` 결정 고지 |
| 슬래시 커맨드 | `.claude/commands/phase-status.md` | 현재 진행 중 Phase 의 세션별·태스크별 진행률 |
| 슬래시 커맨드 | `.claude/commands/changelog-add.md` | forget-spec/CHANGELOG.md 새 엔트리 추가 가이드 (CLAUDE.md §6-4 형식) |
| 서브에이전트 | `.claude/agents/startup-advisor.md` | 스타트업 관점 비즈니스 분석·전략 자문 (호출형, 코드 미수정) |
| 정책 설정 | `.claude/settings.json` | 훅 활성화 (committed — 팀/머신 공유) |
| 로컬 설정 | `.claude/settings.local.json` | 개인 권한 화이트리스트 |
| 자동 메모리 | `~/.claude/projects/.../memory/MEMORY.md` | user·feedback·project·reference 타입의 영속 메모리. 새 세션마다 인덱스 자동 로딩 |

## 개발 태스크 관리

`TASKS.md`가 전체 개발 태스크 체크리스트이다. 트리거에 따라 다음 규칙을 **먼저 읽고** 그대로 따른다:

| 모드 | 트리거 예시 | 먼저 읽을 규칙 |
|------|-------------|----------------|
| **작성** | "Phase N 태스크 만들어줘" / "스펙 분해해줘" / "P-X 블록 수정해줘" | `.claude/rules/04a-task-writing.md` (+ `.claude/rules/04c-shared-principles.md`) |
| **실행** | "다음 태스크 진행해줘" / "P-X 지금 구현해줘" | `.claude/rules/04b-task-execution.md` (+ `.claude/rules/04c-shared-principles.md`) |

- **작성 모드**: 오직 `TASKS.md`만 수정한다. 코드·스펙·설정 파일은 건드리지 않는다.
- **실행 모드**: 코드 변경 + PR 머지 + 체크리스트 반영을 모두 수행한다.
- 양 모드의 공통 원칙(파일 지역성 + 프롬프트 캐시 5분 TTL)은 `04c-shared-principles.md` §1에 있다.

## 프로젝트 스펙 관리

`forget-spec/` submodule이 프로젝트 스펙의 **Single Source of Truth**이다.
- PRD: `forget-spec/PRD_FINAL.md`
- 디자인: `forget-spec/design.pen` (Pencil MCP 도구 사용)
- 설계 규칙: `forget-spec/RULES.md`, `./claude/rules/`
- 작성 템플릿: `forget-spec/_templates/`
- 폐기 표시: 문서 상단 `🗑️ DEPRECATED` 경고 블록 (그 외 별도 상태 메타 없음)

### 프론트엔드 협업
```
스펙 작성 → forget-spec PR → 프론트 리뷰 → 합의 → 양쪽 구현
```
- 모든 스펙 변경은 `forget-spec/CHANGELOG.md` 단일 소스로 기록. Breaking Change는 엔트리 헤더에 `[BREAKING]` 접두사 + 프론트 즉시 알림

@forget-spec/CLAUDE.md
