package com.page24.backend.service;

import com.page24.backend.dto.CreateOrderRequest;
import com.page24.backend.dto.OrderMapper;
import com.page24.backend.dto.OrderResponse;
import com.page24.backend.entity.CarePlanVersion;
import com.page24.backend.outbox.OutboxRepository;
import com.page24.backend.repository.CarePlanRepository;
import com.page24.backend.rules.AllergyFinding;
import com.page24.backend.rules.CarePlanRuleChecker;
import com.page24.backend.rules.FindingKind;
import com.page24.backend.rules.RuleCheckJson;
import com.page24.backend.rules.RuleCheckResult;
import com.page24.backend.rules.RuleStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The rule checks in the write path of a version, against a real PostgreSQL: every path that writes content gets a
 * result in the same row; a checker that fails never fails the write (its exception does not mark the transaction
 * rollback-only, and the version is written with the status ERROR); a query that fails does. Needs Docker; skipped
 * without it (CI fails if a *PostgresTest is skipped).
 */
@ExtendWith(OutputCaptureExtension.class)
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(classes = CarePlanRuleCheckPostgresTest.TestApplication.class, properties = {
        "careplan.queue.type=kafka",
        "spring.jpa.hibernate.ddl-auto=update",
        "spring.jpa.show-sql=false",
        "logging.level.org.hibernate.SQL=WARN"
})
class CarePlanRuleCheckPostgresTest {

    private static final Duration LEASE = Duration.ofMinutes(6);
    private static final int MAX_RECLAIMS = 2;
    private static final String PLAN = "Problem list\n- a\nGoals\n- b\nPharmacist interventions\n- c\n"
            + "Monitoring plan\n- d";

    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired private OrderService orderService;
    @Autowired private CarePlanGenerationService generationService;
    @Autowired private CarePlanVersionRecorder recorder;
    @Autowired private CarePlanClaimRepository claims;
    @Autowired private CarePlanRepository carePlans;
    @Autowired private BaseLLMService llm;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;

    @MockitoSpyBean private CarePlanRuleChecker checker;
    @MockitoSpyBean private CarePlanAllergies allergies;

    // ----- every write path has a result -----

    @Test
    @DisplayName("Kafka path: the claim that completes a plan writes the result in the same row as the version")
    void theKafkaPathChecks() {
        long id = planWithAllergies("Penicillin");
        int token = claim(id);

        assertThat(claims.complete(id, token, "Start amoxicillin 500 mg", 1)).isTrue();

        Map<String, Object> version = version(id, 1);
        assertThat(version).containsEntry("section_status", "REVIEW_NEEDED")
                .containsEntry("allergy_status", "REVIEW_NEEDED");
        assertThat(resultOf(version).allergy().findings()).singleElement()
                .extracting(AllergyFinding::kind, AllergyFinding::term)
                .containsExactly(FindingKind.CONFLICT, "amoxicillin");
    }

    @Test
    @DisplayName("Redis path: a generation is checked against the allergies the patient had at that time")
    void theRedisPathChecks() {
        long id = planWithAllergies("Penicillin");
        when(llm.generateCarePlan(any())).thenReturn(PLAN);

        generationService.generateWithRetry(id);

        assertThat(version(id, 1)).containsEntry("section_status", "NO_ISSUE_FOUND")
                .containsEntry("allergy_status", "NO_ISSUE_FOUND");
    }

    @Test
    @DisplayName("Upload: the pharmacist's own text is checked like generated text")
    void anUploadChecks() {
        OrderResponse order = orderWith("Penicillin");
        long id = planIdOf(order);

        orderService.uploadCarePlan(order.getId(), "Goals:\n- Start amoxicillin", null);

        assertThat(version(id, 1)).containsEntry("allergy_status", "REVIEW_NEEDED");
        assertThat(resultOf(version(id, 1)).allergy().findings()).extracting(AllergyFinding::line)
                .containsExactly(2);
    }

    @Test
    @DisplayName("Allergies an order reported but the record does not have are checked too")
    void reportedAllergiesAreChecked() {
        OrderResponse order = orderWith("Sulfa");
        jdbc.update("UPDATE orders SET reported_allergies = 'Penicillin' WHERE id = ?", order.getId());

        orderService.uploadCarePlan(order.getId(), "Start amoxicillin", null);

        RuleCheckResult result = resultOf(version(planIdOf(order), 1));
        assertThat(result.allergy().checkedRecord()).isEqualTo("Sulfa; Penicillin");
        assertThat(result.allergy().status()).isEqualTo(RuleStatus.REVIEW_NEEDED);
    }

    @Test
    @DisplayName("Without content there is no version, and nothing is checked")
    void noContentNoCheck() {
        long id = newPlan();

        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                recorder.record(id, null, CarePlanVersion.Source.GENERATED, "system"));

        verify(checker, never()).check(any(), any(), any());
        assertThat(versionCount(id)).isZero();
    }

    // ----- a failing check never fails the write -----

    @Test
    @DisplayName("A checker that throws: the upload succeeds, the version is written with ERROR, nothing leaks")
    void aFailingCheckerDoesNotFailAnUpload(CapturedOutput output) {
        OrderResponse order = orderWith("Zqallergy");
        long id = planIdOf(order);
        doThrow(new IllegalStateException("Zqmessage Zqallergy Zqplan")).when(checker).check(any(), any(), any());

        orderService.uploadCarePlan(order.getId(), "Zqplan content", null);

        assertThat(row("care_plans", id)).containsEntry("status", "COMPLETED").containsEntry("content", "Zqplan content");
        Map<String, Object> version = version(id, 1);
        assertThat(version).containsEntry("content", "Zqplan content").containsEntry("section_status", "ERROR")
                .containsEntry("allergy_status", "ERROR");
        assertThat(resultOf(version)).isEqualTo(RuleCheckResult.error());
        assertThat(output.getAll()).contains("IllegalStateException").doesNotContain("Zqmessage")
                .doesNotContain("Zqallergy").doesNotContain("Zqplan");
    }

    @Test
    @DisplayName("A checker that runs out of stack: the Kafka result is still written, with ERROR")
    void aCheckerThatOverflowsDoesNotFailAGeneration() {
        long id = newPlan();
        int token = claim(id);
        doThrow(new StackOverflowError()).when(checker).check(any(), any(), any());

        assertThat(claims.complete(id, token, "generated", 1)).isTrue();

        assertThat(row("care_plans", id)).containsEntry("status", "COMPLETED");
        assertThat(version(id, 1)).containsEntry("allergy_status", "ERROR").containsEntry("section_status", "ERROR");
    }

    @Test
    @DisplayName("A checker that throws in a generation (Redis path): the plan is still COMPLETED")
    void aFailingCheckerDoesNotFailARedisGeneration() {
        long id = newPlan();
        when(llm.generateCarePlan(any())).thenReturn("generated");
        doThrow(new IllegalArgumentException("boom")).when(checker).check(any(), any(), any());

        generationService.generateWithRetry(id);

        assertThat(row("care_plans", id)).containsEntry("status", "COMPLETED").containsEntry("content", "generated");
        assertThat(version(id, 1)).containsEntry("allergy_status", "ERROR");
    }

    // ----- a failing query fails the write -----

    @Test
    @DisplayName("If what the check needs cannot be read, the upload fails as a whole: no content, no version")
    void aFailingQueryRollsBackTheUpload(CapturedOutput output) {
        OrderResponse order = orderWith("Penicillin");
        long id = planIdOf(order);
        doThrow(new DataAccessResourceFailureException("database is gone")).when(allergies).of(anyLong());

        assertThatThrownBy(() -> orderService.uploadCarePlan(order.getId(), "Zqplan content", null))
                .isInstanceOf(DataAccessResourceFailureException.class);

        assertThat(row("care_plans", id)).containsEntry("status", "PENDING").containsEntry("content", null)
                .containsEntry("is_uploaded", false);
        assertThat(versionCount(id)).isZero();
        verify(checker, never()).check(any(), any(), any());
        assertThat(output.getAll()).doesNotContain("Zqplan");
    }

    @Test
    @DisplayName("If what the check needs cannot be read, a Kafka result is not written either")
    void aFailingQueryRollsBackTheKafkaResult() {
        long id = newPlan();
        int token = claim(id);
        doThrow(new DataAccessResourceFailureException("database is gone")).when(allergies).of(anyLong());

        assertThatThrownBy(() -> claims.complete(id, token, "generated", 1))
                .isInstanceOf(DataAccessResourceFailureException.class);

        assertThat(row("care_plans", id)).containsEntry("status", "PROCESSING").containsEntry("content", null);
        assertThat(versionCount(id)).isZero();
    }

    // ----- helpers -----

    private OrderResponse orderWith(String patientAllergies) {
        CreateOrderRequest request = QueueTestSupport.newOrderRequest();
        request.setPatientAllergies(patientAllergies);
        return orderService.createOrder(request);
    }

    private long planWithAllergies(String patientAllergies) {
        return planIdOf(orderWith(patientAllergies));
    }

    private long newPlan() {
        return planIdOf(orderService.createOrder(QueueTestSupport.newOrderRequest()));
    }

    private long planIdOf(OrderResponse order) {
        return carePlans.findByOrderId(order.getId()).orElseThrow().getId();
    }

    private int claim(long carePlanId) {
        return claims.claim(carePlanId, UUID.randomUUID(), LEASE, MAX_RECLAIMS).orElseThrow();
    }

    private Map<String, Object> row(String table, long id) {
        return jdbc.queryForMap("SELECT * FROM " + table + " WHERE id = ?", id);
    }

    private Map<String, Object> version(long carePlanId, int versionNo) {
        return jdbc.queryForMap(
                "SELECT * FROM care_plan_versions WHERE care_plan_id = ? AND version_no = ?", carePlanId, versionNo);
    }

    private int versionCount(long carePlanId) {
        return jdbc.queryForObject("SELECT count(*) FROM care_plan_versions WHERE care_plan_id = ?", Integer.class,
                carePlanId);
    }

    private static RuleCheckResult resultOf(Map<String, Object> version) {
        return RuleCheckJson.fromJson((String) version.get("rule_check"));
    }

    /** The real services around the database; the queue and the LLM are mocks. */
    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration({
            DataSourceAutoConfiguration.class,
            JdbcTemplateAutoConfiguration.class,
            TransactionAutoConfiguration.class,
            FlywayAutoConfiguration.class,
            HibernateJpaAutoConfiguration.class
    })
    @EntityScan("com.page24.backend.entity")
    @EnableJpaRepositories("com.page24.backend.repository")
    @Import({OrderService.class, OrderMapper.class, CarePlanGenerationService.class, CarePlanClaimRepository.class,
            CarePlanVersionRecorder.class, CarePlanAllergies.class, CarePlanRuleChecker.class,
            OutboxRepository.class})
    static class TestApplication {

        @Bean
        CarePlanQueue carePlanQueue() {
            return mock(CarePlanQueue.class);
        }

        @Bean
        BaseLLMService llm() {
            return mock(BaseLLMService.class);
        }

        @Bean
        LLMAdapterFactory llmAdapterFactory(BaseLLMService llm) {
            LLMAdapterFactory factory = mock(LLMAdapterFactory.class);
            when(factory.getService()).thenReturn(llm);
            return factory;
        }
    }
}
