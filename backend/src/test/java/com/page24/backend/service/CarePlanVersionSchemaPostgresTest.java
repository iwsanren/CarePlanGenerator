package com.page24.backend.service;

import com.page24.backend.dto.OrderMapper;
import com.page24.backend.dto.OrderResponse;
import com.page24.backend.dto.PatientDetailMapper;
import com.page24.backend.dto.PatientMapper;
import com.page24.backend.entity.CarePlan;
import com.page24.backend.repository.CarePlanRepository;
import com.page24.backend.repository.OrderRepository;
import com.page24.backend.rules.CarePlanRuleChecker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * The schema of care_plan_versions as a running application ends up with it, on both kinds of database. Flyway runs
 * before Hibernate, so on an empty database the foreign key comes from the entity mapping and on an existing one from
 * V6; either way there must be exactly one, with ON DELETE CASCADE, or deleting a patient fails or leaves patient
 * data behind. Each test starts the application itself, because the point is what a start does to a given database.
 * Needs Docker; skipped without it (CI fails if a *PostgresTest is skipped).
 */
@Testcontainers(disabledWithoutDocker = true)
class CarePlanVersionSchemaPostgresTest {

    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    private JdbcTemplate jdbc;

    @BeforeEach
    void emptyDatabase() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        jdbc.execute("DROP SCHEMA public CASCADE");
        jdbc.execute("CREATE SCHEMA public");
    }

    @Test
    @DisplayName("empty database: one cascading foreign key, also after a second start; a patient can be deleted")
    void onAnEmptyDatabase() {
        try (ConfigurableApplicationContext first = start()) {
            assertOneForeignKeyThatCascades();
        }
        try (ConfigurableApplicationContext second = start()) {
            assertOneForeignKeyThatCascades();

            OrderResponse order = completedOrderWithTwoVersions(second);
            assertThat(versionCount()).isEqualTo(2);
            second.getBean(CarePlanReviewService.class).approve(order.getId(), 2, true);
            assertThat(reviewCount()).isEqualTo(1);

            second.getBean(PatientService.class).deletePatient(order.getPatientId());

            assertThat(versionCount()).isZero();
            assertThat(reviewCount()).isZero();
        }
    }

    @Test
    @DisplayName("existing database: V6 copies the content as version 1 and adds one cascading key; delete works")
    void onAnExistingDatabase() {
        OrderResponse order;
        try (ConfigurableApplicationContext before = start()) {
            order = completedOrderWithTwoVersions(before);
        }
        // Back to the state before this change: the tables and data of the application, no versions, V6 not run.
        jdbc.execute("DROP TABLE care_plan_version_reviews");
        jdbc.execute("DROP TABLE care_plan_versions");
        // V6 and everything after it, or Flyway refuses to run a migration below one already applied. The later
        // migrations can run a second time.
        jdbc.update("DELETE FROM flyway_schema_history WHERE installed_rank >= "
                + "(SELECT installed_rank FROM flyway_schema_history WHERE version = '6')");

        try (ConfigurableApplicationContext upgraded = start()) {
            assertOneForeignKeyThatCascades();
            // only the current content can be known: it becomes version 1
            assertThat(jdbc.queryForList(
                    "SELECT version_no || '|' || source || '|' || content FROM care_plan_versions", String.class))
                    .containsExactly("1|UPLOADED|second text");

            // and the next change continues from there
            upgraded.getBean(OrderService.class).uploadCarePlan(order.getId(), "third text", null);
            assertThat(versionCount()).isEqualTo(2);
            upgraded.getBean(CarePlanReviewService.class).approve(order.getId(), 2, false);
            assertThat(reviewCount()).isEqualTo(1);

            upgraded.getBean(PatientService.class).deletePatient(order.getPatientId());

            assertThat(versionCount()).isZero();
            assertThat(reviewCount()).isZero();
        }
    }

    private ConfigurableApplicationContext start() {
        return new SpringApplicationBuilder(TestApplication.class)
                .web(WebApplicationType.NONE)
                .run("--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "--spring.datasource.username=" + POSTGRES.getUsername(),
                        "--spring.datasource.password=" + POSTGRES.getPassword(),
                        "--spring.jpa.show-sql=false",
                        "--logging.level.org.hibernate.SQL=WARN");
    }

    private OrderResponse completedOrderWithTwoVersions(ConfigurableApplicationContext context) {
        OrderService orders = context.getBean(OrderService.class);
        OrderResponse order = orders.createOrder(QueueTestSupport.newOrderRequest());
        orders.uploadCarePlan(order.getId(), "first text", null);
        orders.uploadCarePlan(order.getId(), "second text", null);
        CarePlan stored = context.getBean(CarePlanRepository.class).findByOrderId(order.getId()).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(CarePlan.Status.COMPLETED); // a patient with open orders stays
        order.setPatientId(context.getBean(OrderRepository.class)
                .findById(order.getId()).orElseThrow().getPatient().getId());
        return order;
    }

    private void assertOneForeignKeyThatCascades() {
        List<String> keys = jdbc.queryForList("""
                SELECT c.conname || ' ' || r.delete_rule
                FROM pg_constraint c
                JOIN information_schema.referential_constraints r ON r.constraint_name = c.conname
                WHERE c.conrelid = 'care_plan_versions'::regclass AND c.contype = 'f'""", String.class);
        assertThat(keys).containsExactly("fk_care_plan_versions_care_plan CASCADE");
        // the decisions on the versions: one key as well, whichever of Flyway and Hibernate came first
        assertThat(jdbc.queryForList("""
                SELECT c.conname || ' ' || r.delete_rule
                FROM pg_constraint c
                JOIN information_schema.referential_constraints r ON r.constraint_name = c.conname
                WHERE c.conrelid = 'care_plan_version_reviews'::regclass AND c.contype = 'f'""", String.class))
                .containsExactly("fk_care_plan_version_reviews_version CASCADE");
        assertThat(jdbc.queryForList("""
                SELECT conname FROM pg_constraint
                WHERE conrelid = 'care_plan_versions'::regclass AND contype = 'u'""", String.class))
                .containsExactly("uk_care_plan_versions_number");
    }

    private int versionCount() {
        return jdbc.queryForObject("SELECT count(*) FROM care_plan_versions", Integer.class);
    }

    private int reviewCount() {
        return jdbc.queryForObject("SELECT count(*) FROM care_plan_version_reviews", Integer.class);
    }

    /** Datasource, Flyway and JPA in the order of the real application, and the services these tests call. */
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
    @Import({OrderService.class, OrderMapper.class, PatientService.class, PatientMapper.class,
            PatientDetailMapper.class, CarePlanVersionRecorder.class, CarePlanAllergies.class,
            CarePlanRuleChecker.class, CarePlanReviewService.class})
    static class TestApplication {

        @Bean
        CarePlanQueue carePlanQueue() {
            return mock(CarePlanQueue.class);
        }
    }
}
