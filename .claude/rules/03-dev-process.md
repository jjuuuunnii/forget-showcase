# 개발 프로세스

## Phase별 개발 순서

| Phase | 도메인 | 세션 | 참고 문서 | 특이사항 |
|-------|--------|------|-----------|----------|
| 0 | 준비 (Git, 의존성, common) | 3 | `arch/common-infrastructure`, `arch/data-security-external` | `./gradlew build` 성공 확인 |
| 1 | User (로그인, 프로필, 설정) | 6 | `domain/overview`, `arch/data-security-external` | OAuth2+JWT, Spring Security 7 |
| 2 | Schedule + Credit | 8 | `domain/schedule`, `domain/credit` | 반복일정 가상 인스턴스, FIFO 크레딧 |
| 3 | AI (리마인더, 컬러태그) | 6 | `arch/data-security-external` | OpenAI API, Config/Client/Adapter |
| 4 | 알림 (Quartz, FCM, VoIP) | 5 | `arch/event-scheduler`, `domain/twilio-phone` | Quartz JDBC JobStore, VoIP Push |
| 5 | 외부연동 (Google Calendar) | 4 | `domain/calendar-sync` | **Phase 53에서 서버 동기화 코드 제거됨**. Google Calendar 읽기/쓰기는 클라이언트 전담. 서버는 CalendarIntegration 연동 상태만 관리 |
| 6 | 설정 (구독, 테마, 조용한 시간) | 3 | `domain/subscription` | 구독 상태전이, Quartz 만료 Job |

## 세션 패턴 (각 Phase 공통)

| 세션 | 작업 | 결과물 |
|------|------|--------|
| A | forget-spec 스펙 작성 + 디자인/PRD 대조 | `forget-spec/` 신규 문서 + 프론트 PR |
| B | Aggregate + VO + Event + Policy | 도메인 모델 코드 |
| C | UseCase + Command/Query + Service + Port | 애플리케이션 계층 |
| D | Controller + JPA Entity + Adapter + Mapper | 어댑터 계층 |
| E | 도메인/Service/Controller 테스트 | 테스트 코드 |
| F | 코드 리뷰 + forget-spec CHANGELOG 최신화 | 프론트 합의 완료된 API 스펙 |

## 세션 운영 규칙
1. **한 세션 = 한 작업** (도메인 혼합 금지)
2. **매 세션 끝에 git commit** (롤백 지점)
3. **2번 실패 → `/clear`** (컨텍스트 초기화 후 재시작)
4. **복잡한 로직 → Plan Mode 먼저** (반복일정, AI 파싱 등)
5. **구현 ≠ 리뷰** (Writer/Reviewer 분리 — 새 세션에서 리뷰)
6. **프론트에 Breaking Change 사전 공유** (세션 A에서 파악 즉시)

## 검증
- **매 세션**: `./gradlew build && ./gradlew test` + git commit
- **Phase 완료**: 통합 테스트 + forget-spec CHANGELOG 최신화 + 프론트 합의 완료
