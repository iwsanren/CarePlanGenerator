package com.page24.backend.service;

import com.page24.backend.dto.OrderMapper;
import com.page24.backend.dto.OrderResponse;
import com.page24.backend.entity.CarePlanVersion;
import com.page24.backend.outbox.OutboxRepository;
import com.page24.backend.repository.CarePlanRepository;
import com.page24.backend.rules.CarePlanRuleChecker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The writing of care plan versions against a real PostgreSQL: which writes make a version, that the version and the
 * change to the care plan commit or fail together, and that concurrent writers cannot take the same number. These
 * depend on transactions and row locks, which a mock cannot show. Needs Docker; skipped without it (CI fails if a
 * *PostgresTest is skipped).
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(classes = CarePlanVersionPostgresTest.TestApplication.class, properties = {
        "careplan.queue.type=kafka",
        "spring.jpa.hibernate.ddl-auto=update",
        "spring.jpa.show-sql=false",
        "logging.level.org.hibernate.SQL=WARN"
})
class CarePlanVersionPostgresTest {

    private static final Duration LEASE = Duration.ofMinutes(6);
    private static final int MAX_RECLAIMS = 2;
    private static final String REJECTED = "this content is rejected";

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

    private TransactionTemplate transaction;

    @BeforeEach
    void setUp() {
        transaction = new TransactionTemplate(transactionManager);
    }

    @AfterEach
    void acceptEveryContentAgain() {
        jdbc.execute("ALTER TABLE care_plan_versions DROP CONSTRAINT IF EXISTS test_reject");
    }

    // ----- which writes make a version -----

    @Test
    @DisplayName("Kafka path: the current claim writes content and version 1 together, as system")
    void aCompletedClaimMakesAVersion() {
        long id = newPlan();
        int token = claim(id);

        assertThat(claims.complete(id, token, "generated", 1)).isTrue();

        assertThat(versions(id)).containsExactly("1|GENERATED|generated|system");
    }

    @Test
    @DisplayName("Kafka path: an outdated claim token updates 0 rows and makes no version")
    void anOutdatedClaimMakesNoVersion() {
        long id = newPlan();
        UUID event = UUID.randomUUID();
        int first = claims.claim(id, event, LEASE, MAX_RECLAIMS).orElseThrow();
        int second = claims.claim(id, event, LEASE, MAX_RECLAIMS).orElseThrow();

        assertThat(claims.complete(id, first, "late result", 1)).isFalse();
        assertThat(versions(id)).isEmpty();

        assertThat(claims.complete(id, second, "result", 1)).isTrue();
        // and not after the plan is finished either
        assertThat(claims.complete(id, second, "again", 1)).isFalse();
        assertThat(versions(id)).containsExactly("1|GENERATED|result|system");
    }

    @Test
    @DisplayName("Kafka path: giving up (fail, failAbandoned) makes no version")
    void aFailedGenerationMakesNoVersion() {
        long failed = newPlan();
        claims.fail(failed, claim(failed), "LLM service unavailable", 3);
        long abandoned = newPlan();
        claims.failAbandoned(abandoned, UUID.randomUUID(), "gave up");

        assertThat(versions(failed)).isEmpty();
        assertThat(versions(abandoned)).isEmpty();
    }

    @Test
    @DisplayName("Redis path: a generation saves the care plan and version together; regenerate keeps the old version")
    void aGenerationOfTheRedisPathMakesAVersion() {
        OrderResponse order = orderService.createOrder(QueueTestSupport.newOrderRequest());
        long id = planIdOf(order);
        when(llm.generateCarePlan(any())).thenReturn("first plan", "second plan");

        generationService.generateWithRetry(id);
        orderService.regenerateCarePlan(order.getId());

        // regenerating clears the content but adds nothing and removes nothing
        assertThat(versions(id)).containsExactly("1|GENERATED|first plan|system");

        generationService.generateWithRetry(id);
        orderService.uploadCarePlan(order.getId(), "reviewed by hand", null);

        assertThat(versions(id)).containsExactly(
                "1|GENERATED|first plan|system",
                "2|GENERATED|second plan|system",
                // no security context in this test: Actor.subject() is "system"
                "3|UPLOADED|reviewed by hand|system");
    }

    // ----- one transaction -----

    @Test
    @DisplayName("Kafka path: if the version cannot be written, the care plan stays PROCESSING without content")
    void aFailedVersionRollsBackTheKafkaResult() {
        long id = newPlan();
        int token = claim(id);
        rejectOneContent();

        assertThatThrownBy(() -> claims.complete(id, token, REJECTED, 1))
                .hasStackTraceContaining("test_reject");

        assertThat(row(id)).containsEntry("status", "PROCESSING").containsEntry("content", null);
        assertThat(versions(id)).isEmpty();
    }

    @Test
    @DisplayName("Upload: if the version cannot be written, status, content and the upload flag are unchanged")
    void aFailedVersionRollsBackTheUpload() {
        OrderResponse order = orderService.createOrder(QueueTestSupport.newOrderRequest());
        long id = planIdOf(order);
        rejectOneContent();

        assertThatThrownBy(() -> orderService.uploadCarePlan(order.getId(), REJECTED, null))
                .hasStackTraceContaining("test_reject");

        assertThat(row(id)).containsEntry("status", "PENDING").containsEntry("content", null)
                .containsEntry("is_uploaded", false);
        assertThat(versions(id)).isEmpty();
    }

    @Test
    @DisplayName("record() outside a transaction is refused: it could not be atomic with the change of the content")
    void recordingNeedsTheCallersTransaction() {
        long id = newPlan();

        assertThatThrownBy(() -> recorder.record(id, "text", CarePlanVersion.Source.GENERATED, "system"))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    // ----- numbering under concurrency -----

    @Test
    @DisplayName("A second writer of the same plan waits for the first to commit and then takes the next number")
    void theSecondWriterWaitsAndTakesTheNextNumber() throws Exception {
        long id = newPlan();
        CountDownLatch firstHasRecorded = new CountDownLatch(1);
        CountDownLatch letTheFirstCommit = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<?> first = threads.submit(() -> transaction.executeWithoutResult(status -> {
                record(id, "first");
                firstHasRecorded.countDown();
                await(letTheFirstCommit);
            }));
            await(firstHasRecorded);
            Future<?> second = threads.submit(
                    () -> transaction.executeWithoutResult(status -> record(id, "second")));

            assertThatThrownBy(() -> second.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
            letTheFirstCommit.countDown();
            first.get(30, TimeUnit.SECONDS);
            second.get(30, TimeUnit.SECONDS); // without the row lock this fails with a duplicate number
        } finally {
            letTheFirstCommit.countDown();
            threads.shutdown();
        }

        assertThat(versions(id)).containsExactly("1|GENERATED|first|system", "2|GENERATED|second|system");
    }

    @Test
    @DisplayName("Eight writers at once: the numbers are 1 to 8, none twice, none missing")
    void manyWritersGetConsecutiveNumbers() throws Exception {
        long id = newPlan();
        int writers = 8; // below the connection pool's 10
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(writers);
        try {
            List<Future<?>> done = new ArrayList<>();
            for (int writer = 0; writer < writers; writer++) {
                String content = "writer " + writer;
                done.add(threads.submit(() -> {
                    await(start);
                    transaction.executeWithoutResult(status -> record(id, content));
                }));
            }
            start.countDown();
            for (Future<?> future : done) {
                future.get(30, TimeUnit.SECONDS);
            }
        } finally {
            threads.shutdown();
        }

        assertThat(jdbc.queryForList(
                "SELECT version_no FROM care_plan_versions WHERE care_plan_id = ? ORDER BY version_no",
                Integer.class, id))
                .containsExactlyElementsOf(IntStream.rangeClosed(1, writers).boxed().toList());
    }

    // ----- helpers -----

    private void record(long carePlanId, String content) {
        recorder.record(carePlanId, content, CarePlanVersion.Source.GENERATED, "system");
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(30, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** Makes the database refuse one particular version, to see what else is rolled back with it. */
    private void rejectOneContent() {
        jdbc.execute("ALTER TABLE care_plan_versions ADD CONSTRAINT test_reject CHECK (content <> '"
                + REJECTED + "') NOT VALID");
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

    private Map<String, Object> row(long carePlanId) {
        return jdbc.queryForMap("SELECT * FROM care_plans WHERE id = ?", carePlanId);
    }

    private List<String> versions(long carePlanId) {
        return jdbc.queryForList("""
                SELECT version_no || '|' || source || '|' || content || '|' || created_by_subject
                FROM care_plan_versions WHERE care_plan_id = ? ORDER BY version_no""", String.class, carePlanId);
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
            CarePlanVersionRecorder.class, CarePlanAllergies.class,
            CarePlanRuleChecker.class, OutboxRepository.class})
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
