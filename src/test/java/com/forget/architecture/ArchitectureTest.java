package com.forget.architecture;

import com.forget.common.annotation.concurrency.ConcurrencySafe;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import org.springframework.transaction.annotation.Transactional;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

/**
 * Hexagonal Architecture 의존성 규칙을 검증하는 ArchUnit 테스트.
 *
 * 검증 규칙:
 * 1. core/ 패키지 간 직접 참조 금지
 * 2. domain 계층 → adapter 계층 의존 금지
 * 3. application 계층 → adapter 계층 의존 금지
 * 4. common/ → 도메인 모듈 의존 금지
 * 5. domain 계층 → external 모듈 직접 참조 금지
 * 6. 도메인 모듈 간 순환 의존 금지
 * 7. presentation/ → domain core/ 직접 참조 금지 (api/ Provider 경유 필수)
 * 8. domain 계층은 Spring Framework에 의존하지 않음
 * 9. external/ → domain core/ 직접 참조 금지 (Port 인터페이스만 참조)
 * 10. InternalController는 presentation/internal/ 패키지에 위치해야 함
 *
 * allowEmptyShould(true): 해당 패키지에 클래스가 없어도 테스트가 통과하도록 허용.
 */
@AnalyzeClasses(packages = "com.forget", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    // === 핵심 규칙 1: core/ 패키지 간 직접 참조 금지 ===
    @ArchTest
    static final ArchRule core_패키지간_직접참조_금지 =
            slices().matching("com.forget.(*).core..")
                    .should().notDependOnEachOther()
                    .allowEmptyShould(true);

    // === 핵심 규칙 2: domain 계층은 adapter 계층에 의존하지 않음 ===
    @ArchTest
    static final ArchRule domain_계층은_adapter에_의존하지_않음 =
            noClasses().that().resideInAPackage("..core..domain..")
                    .should().dependOnClassesThat().resideInAPackage("..adapter..")
                    .allowEmptyShould(true);

    // === 핵심 규칙 3: application 계층은 adapter 계층에 의존하지 않음 ===
    @ArchTest
    static final ArchRule application_계층은_adapter에_의존하지_않음 =
            noClasses().that().resideInAPackage("..core..application..")
                    .should().dependOnClassesThat().resideInAPackage("..adapter..")
                    .allowEmptyShould(true);

    // === 핵심 규칙 4: common 모듈은 도메인 모듈에 의존하지 않음 ===
    @ArchTest
    static final ArchRule common은_도메인모듈에_의존하지_않음 =
            noClasses().that().resideInAPackage("com.forget.common..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "com.forget.user..",
                            "com.forget.schedule..",
                            "com.forget.reminder..",
                            "com.forget.analytics..",
                            "com.forget.external.."
                    );

    // === 핵심 규칙 5: domain 계층은 external 모듈을 직접 참조하지 않음 ===
    @ArchTest
    static final ArchRule domain_계층은_external을_직접참조하지_않음 =
            noClasses().that().resideInAPackage("..core..domain..")
                    .should().dependOnClassesThat().resideInAPackage("com.forget.external..")
                    .allowEmptyShould(true);

    // === 핵심 규칙 6: 도메인 모듈 간 순환 의존 금지 ===
    @ArchTest
    static final ArchRule 도메인모듈간_순환의존_금지 =
            slices().matching("com.forget.(*)")
                    .should().beFreeOfCycles()
                    .allowEmptyShould(true);

    // === 추가 규칙 7: presentation/ → domain core/ 직접 참조 금지 (api/ Provider 경유 필수) ===
    @ArchTest
    static final ArchRule presentation은_core를_직접참조하지_않음 =
            noClasses().that().resideInAPackage("com.forget.presentation..")
                    .should().dependOnClassesThat().resideInAPackage("com.forget.*.core..")
                    .allowEmptyShould(true);

    // === 추가 규칙 8: domain 계층은 Spring Framework에 의존하지 않음 ===
    // ErrorCode enum은 HttpStatus를 사용하므로 예외 처리 (의도적 설계 — 도메인 에러와 HTTP 응답 매핑)
    @ArchTest
    static final ArchRule domain_계층은_Spring에_의존하지_않음 =
            noClasses().that().resideInAPackage("..core..domain..")
                    .and().haveSimpleNameNotEndingWith("ErrorCode")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "org.springframework.."
                    )
                    .allowEmptyShould(true);

    // === 추가 규칙 9: external/ → domain core/ 직접 참조 금지 (Port 인터페이스만) ===
    @ArchTest
    static final ArchRule external은_domain을_직접참조하지_않음 =
            noClasses().that().resideInAPackage("com.forget.external..")
                    .should().dependOnClassesThat().resideInAPackage("..core..domain..aggregate..")
                    .allowEmptyShould(true);

    // === 추가 규칙 10: InternalController는 presentation/internal/ 패키지에 위치해야 함 ===
    @ArchTest
    static final ArchRule InternalController는_presentation_internal에_위치 =
            classes().that().haveSimpleNameEndingWith("InternalController")
                    .should().resideInAPackage("com.forget.presentation.internal..")
                    .allowEmptyShould(true);

    // === Phase 53 회귀 가드: Google Calendar 외부 일정 코드 폐기 확인 ===
    // Phase 53에서 일괄 제거된 외부 일정 관련 클래스가 다시 등장하지 않도록 가드한다.

    @ArchTest
    static final ArchRule GoogleCalendarEventData_클래스_폐기됨 =
            noClasses().should().haveSimpleNameContaining("GoogleCalendarEventData")
                    .as("Phase 53에서 폐기된 GoogleCalendarEventData가 재도입되지 않아야 한다")
                    .allowEmptyShould(true);

    @ArchTest
    static final ArchRule SyncGoogleCalendarEventsService_클래스_폐기됨 =
            noClasses().should().haveSimpleNameContaining("SyncGoogleCalendarEvents")
                    .as("Phase 53에서 폐기된 SyncGoogleCalendarEvents 관련 클래스가 재도입되지 않아야 한다")
                    .allowEmptyShould(true);

    @ArchTest
    static final ArchRule UpdateExternalScheduleService_클래스_폐기됨 =
            noClasses().should().haveSimpleNameContaining("UpdateExternalSchedule")
                    .as("Phase 53에서 폐기된 UpdateExternalSchedule 관련 클래스가 재도입되지 않아야 한다")
                    .allowEmptyShould(true);

    @ArchTest
    static final ArchRule ScheduleFieldsUpdatedEvent_클래스_폐기됨 =
            noClasses().should().haveSimpleNameContaining("ScheduleFieldsUpdatedEvent")
                    .as("Phase 53에서 폐기된 ScheduleFieldsUpdatedEvent가 재도입되지 않아야 한다")
                    .allowEmptyShould(true);

    // === Phase 66: ProviderImpl mutation 메서드 트랜잭션 경계 강제 ===
    // ProviderImpl의 void 메서드(mutation)는 반드시 @ConcurrencySafe(비동기 호출용) 또는
    // @Transactional(동기 호출용) 중 하나를 부착해야 한다.
    // @ConcurrencySafe = REQUIRES_NEW + Optimistic Lock retry — 비동기 핸들러에서 호출 시 필수.

    private static final ArchCondition<JavaMethod> HAVE_TRANSACTION_ANNOTATION =
            new ArchCondition<>("@ConcurrencySafe 또는 @Transactional 어노테이션을 가져야 한다") {
                @Override
                public void check(JavaMethod method, ConditionEvents events) {
                    boolean hasConcurrencySafe = method.isAnnotatedWith(ConcurrencySafe.class);
                    boolean hasTransactional = method.isAnnotatedWith(Transactional.class);
                    if (!hasConcurrencySafe && !hasTransactional) {
                        events.add(SimpleConditionEvent.violated(method,
                                String.format("Method %s in %s is a mutation (void return) without " +
                                                "@ConcurrencySafe or @Transactional. " +
                                                "비동기 핸들러에서 호출되면 @ConcurrencySafe, 동기 호출이면 @Transactional 필수.",
                                        method.getName(), method.getOwner().getName())));
                    }
                }
            };

    @ArchTest
    static final ArchRule ProviderImpl_mutation_메서드는_트랜잭션_경계_필수 =
            methods().that().areDeclaredInClassesThat().haveSimpleNameEndingWith("ProviderImpl")
                    .and().arePublic()
                    .and().haveRawReturnType(void.class)
                    .should(HAVE_TRANSACTION_ANNOTATION)
                    .as("ProviderImpl의 mutation 메서드(void return)는 @ConcurrencySafe 또는 @Transactional 필수")
                    .allowEmptyShould(true);
}
