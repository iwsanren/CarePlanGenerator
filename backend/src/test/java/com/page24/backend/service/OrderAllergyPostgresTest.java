package com.page24.backend.service;

import com.page24.backend.dto.CreateOrderRequest;
import com.page24.backend.dto.OrderMapper;
import com.page24.backend.dto.OrderResponse;
import com.page24.backend.dto.Warning;
import com.page24.backend.rules.CarePlanRuleChecker;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.Duration;
import java.time.LocalDate;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;

/**
 * Two requests fill the same empty allergy record at once, on a real PostgreSQL. The second one's conditional update
 * waits for the first, then changes nothing; what it entered must end up on its order instead of being lost. Needs
 * Docker; skipped without it (CI fails if a *PostgresTest is skipped).
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(classes = OrderAllergyPostgresTest.TestApplication.class,
        properties = "spring.jpa.hibernate.ddl-auto=update")
class OrderAllergyPostgresTest {

    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired private OrderService orderService;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;

    @BeforeEach
    void emptyTables() {
        jdbc.execute("TRUNCATE patients, providers, orders, care_plans, care_plan_versions CASCADE");
    }

    @Test
    @DisplayName("the record was filled with something else in between: kept on the order, and the response says so")
    void keepsWhatLostTheRace() throws Exception {
        orderService.createOrder(order("IVIG", null));

        OrderResponse response = createWhileAnotherRequestFills("Sulfa", "Penicillin");

        assertThat(record()).isEqualTo("Sulfa");
        assertThat(response.getReportedAllergies()).isEqualTo("Penicillin");
        assertThat(keptOnOrder(response)).isEqualTo("Penicillin");
        assertThat(response.getWarnings()).extracting(Warning::code, Warning::actionRequired)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("PATIENT_ALLERGY_MISMATCH", false));
    }

    @Test
    @DisplayName("the record was filled with the same thing in between: nothing more to keep")
    void keepsNothingWhenTheRaceWroteTheSame() throws Exception {
        orderService.createOrder(order("IVIG", null));

        OrderResponse response = createWhileAnotherRequestFills("penicillin", "Penicillin");

        assertThat(record()).isEqualTo("penicillin");
        assertThat(keptOnOrder(response)).isNull();
        assertThat(response.getWarnings()).isNullOrEmpty();
    }

    /**
     * Holds an uncommitted write of the record, starts an order that enters {@code entered} (it still reads an empty
     * record), waits until its update is blocked by the row lock, then commits.
     */
    private OrderResponse createWhileAnotherRequestFills(String winner, String entered) throws Exception {
        CompletableFuture<OrderResponse> second = new TransactionTemplate(transactionManager).execute(status -> {
            jdbc.update("UPDATE patients SET allergies = ?", winner);
            CompletableFuture<OrderResponse> waiting = CompletableFuture.supplyAsync(
                    () -> orderService.createOrder(order("Prednisone", entered)));
            await().atMost(Duration.ofSeconds(20)).until(() -> jdbc.queryForObject(
                    "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'", Integer.class) > 0);
            return waiting;
        });
        return second.get(20, TimeUnit.SECONDS);
    }

    private String record() {
        return jdbc.queryForObject("SELECT allergies FROM patients", String.class);
    }

    private String keptOnOrder(OrderResponse response) {
        return jdbc.queryForObject(
                "SELECT reported_allergies FROM orders WHERE id = ?", String.class, response.getId());
    }

    private static CreateOrderRequest order(String medication, String allergies) {
        CreateOrderRequest request = new CreateOrderRequest();
        request.setPatientFirstName("Ada");
        request.setPatientLastName("Example");
        request.setPatientMrn("446688");
        request.setPatientDateOfBirth(LocalDate.of(1970, 2, 3));
        request.setPatientAllergies(allergies);
        request.setProviderName("Dr Allergy");
        request.setProviderNpi("1112223334");
        request.setMedicationName(medication);
        request.setPrimaryDiagnosis("G70.00");
        return request;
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
            CarePlanRuleChecker.class})
    static class TestApplication {

        @Bean
        CarePlanQueue carePlanQueue() {
            return mock(CarePlanQueue.class);
        }
    }
}
