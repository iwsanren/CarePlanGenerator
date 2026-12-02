package com.page24.backend.service;

import com.page24.backend.dto.OrderMapper;
import com.page24.backend.dto.OrderResponse;
import com.page24.backend.dto.ReviewState;
import com.page24.backend.exception.BaseAppException;
import com.page24.backend.repository.CarePlanRepository;
import com.page24.backend.rules.CarePlanRuleChecker;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;

/**
 * Decisions on versions against a real PostgreSQL, where the care plan row lock decides who comes first. Each test lets
 * one writer hold the lock in an open transaction, starts the other, waits until the database shows it is blocked, and
 * lets the first one commit. So both orders of every pair are shown, deterministically. Also what the table itself
 * refuses. Needs Docker; skipped without it (CI fails if a *PostgresTest is skipped).
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(classes = CarePlanReviewPostgresTest.TestApplication.class, properties = {
        "spring.jpa.hibernate.ddl-auto=update",
        "spring.jpa.show-sql=false",
        "logging.level.org.hibernate.SQL=WARN"
})
class CarePlanReviewPostgresTest {

    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired private OrderService orderService;
    @Autowired private CarePlanReviewService reviews;
    @Autowired private CarePlanRepository carePlans;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;

    // ----- an approval and a regeneration -----

    @Test
    @DisplayName("Regeneration first: the approval waits for it, then finds nothing to decide on")
    void aRegenerationThatCommitsFirstWins() {
        Plan plan = completedPlan("text");

        assertThatThrownBy(() -> whileHolding(
                () -> jdbc.update("UPDATE care_plans SET status = 'PENDING', content = NULL WHERE id = ?", plan.id),
                () -> reviews.approve(plan.orderId, 1, false)))
                .satisfies(failure -> assertThat(codeOf(failure)).isEqualTo("CAREPLAN_VERSION_NOT_CURRENT"));

        assertThat(decisions(plan)).isEmpty();
    }

    @Test
    @DisplayName("Approval first: the regeneration waits for it; the version keeps its approval, the plan restarts")
    void anApprovalThatCommitsFirstWins() throws Exception {
        Plan plan = completedPlan("text");

        whileHolding(() -> reviews.approve(plan.orderId, 1, true),
                () -> jdbc.update("UPDATE care_plans SET status = 'PENDING', content = NULL WHERE id = ?", plan.id));

        assertThat(decisions(plan)).containsExactly("APPROVED");
        assertThat(jdbc.queryForObject("SELECT status FROM care_plans WHERE id = ?", String.class, plan.id))
                .isEqualTo("PENDING");
    }

    // ----- an approval and a new version -----

    @Test
    @DisplayName("Approval first: the upload waits for it and becomes version 2, undecided; version 1 stays approved")
    void anUploadAfterAnApprovalMakesAnUndecidedVersion() throws Exception {
        Plan plan = completedPlan("first");

        whileHolding(() -> reviews.approve(plan.orderId, 1, false),
                () -> orderService.uploadCarePlan(plan.orderId, "second", null));

        assertThat(decisions(plan)).containsExactly("APPROVED");
        assertThat(jdbc.queryForObject("SELECT max(version_no) FROM care_plan_versions WHERE care_plan_id = ?",
                Integer.class, plan.id)).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM care_plan_version_reviews r JOIN care_plan_versions v
                  ON v.id = r.care_plan_version_id WHERE v.care_plan_id = ? AND v.version_no = 2""",
                Integer.class, plan.id)).isZero();
    }

    @Test
    @DisplayName("Upload first: the approval of version 1 waits for it and is refused, it is not the current one")
    void anUploadThatCommitsFirstWins() {
        Plan plan = completedPlan("first");

        assertThatThrownBy(() -> whileHolding(() -> orderService.uploadCarePlan(plan.orderId, "second", null),
                () -> reviews.approve(plan.orderId, 1, false)))
                .satisfies(failure -> assertThat(codeOf(failure)).isEqualTo("CAREPLAN_VERSION_NOT_CURRENT"));

        assertThat(decisions(plan)).isEmpty();
    }

    // ----- two reviewers -----

    @Test
    @DisplayName("Two approvals at once: one wins, the other gets the state error; one row")
    void twoApprovalsAtOnce() {
        Plan plan = completedPlan("text");

        assertThatThrownBy(() -> whileHolding(() -> reviews.approve(plan.orderId, 1, false),
                () -> reviews.approve(plan.orderId, 1, false)))
                .satisfies(failure -> assertThat(codeOf(failure)).isEqualTo("CAREPLAN_VERSION_STATE_INVALID"));

        assertThat(decisions(plan)).containsExactly("APPROVED");
    }

    @Test
    @DisplayName("An approval and a return at once: approval first, the return follows; return first, it is final")
    void anApprovalAndAReturnAtOnce() throws Exception {
        Plan approvedFirst = completedPlan("text");
        whileHolding(() -> reviews.approve(approvedFirst.orderId, 1, false),
                () -> reviews.returnVersion(approvedFirst.orderId, 1, "a reason"));
        assertThat(decisions(approvedFirst)).containsExactly("APPROVED", "RETURNED");

        Plan returnedFirst = completedPlan("text");
        assertThatThrownBy(() -> whileHolding(() -> reviews.returnVersion(returnedFirst.orderId, 1, "a reason"),
                () -> reviews.approve(returnedFirst.orderId, 1, false)))
                .satisfies(failure -> assertThat(codeOf(failure)).isEqualTo("CAREPLAN_VERSION_STATE_INVALID"));
        assertThat(decisions(returnedFirst)).containsExactly("RETURNED");
    }

    @Test
    @DisplayName("The state of a version is its latest decision: approved, then returned")
    void theLatestDecisionCounts() {
        Plan plan = completedPlan("text");

        reviews.approve(plan.orderId, 1, true);
        assertThat(reviews.returnVersion(plan.orderId, 1, "later doubt").state()).isEqualTo(ReviewState.RETURNED);

        assertThat(decisions(plan)).containsExactly("APPROVED", "RETURNED");
        assertThat(jdbc.queryForObject("SELECT reason FROM care_plan_version_reviews WHERE decision = 'RETURNED' "
                + "AND care_plan_version_id = (SELECT id FROM care_plan_versions WHERE care_plan_id = ?)",
                String.class, plan.id)).isEqualTo("later doubt");
    }

    // ----- what the table refuses -----

    @Test
    @DisplayName("The table refuses a return without a reason, an unknown decision and a version that does not exist")
    void theTableRefusesWhatTheServiceNeverWrites() {
        Plan plan = completedPlan("text");
        long versionId = jdbc.queryForObject(
                "SELECT id FROM care_plan_versions WHERE care_plan_id = ?", Long.class, plan.id);
        String insert = "INSERT INTO care_plan_version_reviews (care_plan_version_id, decision, reviewer_subject, reason)"
                + " VALUES (?, ?, 'someone', ?)";

        assertThatThrownBy(() -> jdbc.update(insert, versionId, "RETURNED", null))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, versionId, "RETURNED", "   "))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, versionId, "MAYBE", "reason"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, versionId + 1_000_000, "APPROVED", null))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(jdbc.update(insert, versionId, "RETURNED", "a reason")).isEqualTo(1);
        assertThat(jdbc.update(insert, versionId, "APPROVED", null)).isEqualTo(1);
    }

    @Test
    @DisplayName("Deleting a version row deletes its decisions")
    void decisionsGoWithTheirVersion() {
        Plan plan = completedPlan("text");
        reviews.approve(plan.orderId, 1, false);

        jdbc.update("DELETE FROM care_plan_versions WHERE care_plan_id = ?", plan.id);

        assertThat(decisions(plan)).isEmpty();
    }

    // ----- helpers -----

    private record Plan(long orderId, long id) {
    }

    private Plan completedPlan(String content) {
        OrderResponse order = orderService.createOrder(QueueTestSupport.newOrderRequest());
        orderService.uploadCarePlan(order.getId(), content, null);
        return new Plan(order.getId(), carePlans.findByOrderId(order.getId()).orElseThrow().getId());
    }

    private List<String> decisions(Plan plan) {
        return jdbc.queryForList("""
                SELECT r.decision FROM care_plan_version_reviews r JOIN care_plan_versions v
                  ON v.id = r.care_plan_version_id WHERE v.care_plan_id = ? ORDER BY r.id""", String.class, plan.id);
    }

    /**
     * Runs {@code holder} in an open transaction, so that it holds the lock of the care plan; starts {@code other} in
     * another thread, waits until the database says that it is blocked, commits the first transaction, and returns
     * the result of the other one. If the other one fails, the failure is thrown.
     */
    private <T> T whileHolding(Runnable holder, Supplier<T> other) throws Exception {
        CompletableFuture<T> blocked = new TransactionTemplate(transactionManager).execute(status -> {
            holder.run();
            CompletableFuture<T> waiting = CompletableFuture.supplyAsync(other);
            await().atMost(Duration.ofSeconds(20)).until(() -> jdbc.queryForObject(
                    "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'", Integer.class) > 0);
            return waiting;
        });
        return blocked.get(20, TimeUnit.SECONDS);
    }

    private static String codeOf(Throwable failure) {
        Throwable cause = failure instanceof ExecutionException ? failure.getCause() : failure;
        return ((BaseAppException) cause).getCode();
    }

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
    @Import({OrderService.class, OrderMapper.class, CarePlanVersionRecorder.class, CarePlanAllergies.class,
            CarePlanRuleChecker.class, CarePlanReviewService.class})
    static class TestApplication {

        @Bean
        CarePlanQueue carePlanQueue() {
            return mock(CarePlanQueue.class);
        }
    }
}
