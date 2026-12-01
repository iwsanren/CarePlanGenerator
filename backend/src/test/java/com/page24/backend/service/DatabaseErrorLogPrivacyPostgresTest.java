package com.page24.backend.service;

import com.page24.backend.dto.CreateOrderRequest;
import com.page24.backend.dto.OrderMapper;
import com.page24.backend.dto.OrderResponse;
import com.page24.backend.entity.Patient;
import com.page24.backend.exception.GlobalExceptionHandler;
import com.page24.backend.repository.PatientRepository;
import com.page24.backend.rules.CarePlanRuleChecker;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.mock;

/**
 * When PostgreSQL refuses a row, its error carries a "Detail" with the values of that row. Hibernate logs the error
 * and the catch-all handler logs the exception, so without a driver setting patient data ends up in the application
 * log. This runs real rejected writes with made-up patient data, with the logging configuration of
 * application.properties, and checks that none of those values appear in the output. Needs Docker; skipped without
 * it (CI fails if a *PostgresTest is skipped).
 */
@Testcontainers(disabledWithoutDocker = true)
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(classes = DatabaseErrorLogPrivacyPostgresTest.TestApplication.class,
        properties = "spring.jpa.hibernate.ddl-auto=update")
class DatabaseErrorLogPrivacyPostgresTest {

    // Made-up values that nothing else in a log would contain.
    private static final String FIRST_NAME = "Zqfirstname";
    private static final String LAST_NAME = "Zqlastname";
    private static final String MRN = "Z9Q8X7";
    private static final String BIRTH_DATE = "1931-07-19";
    private static final String ALLERGIES = "Zqallergy";
    private static final String CONTENT = "Zqplan for Zqfirstname";
    private static final List<String> PATIENT_VALUES =
            List.of(FIRST_NAME, LAST_NAME, MRN, BIRTH_DATE, ALLERGIES);

    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired private OrderService orderService;
    @Autowired private PatientRepository patients;
    @Autowired private JdbcTemplate jdbc;

    private final GlobalExceptionHandler errorHandler = new GlobalExceptionHandler();

    @BeforeEach
    void emptyTablesAndNoTestConstraints() {
        for (String table : List.of("patients", "care_plans", "care_plan_versions")) {
            jdbc.execute("ALTER TABLE " + table + " DROP CONSTRAINT IF EXISTS test_reject");
        }
        jdbc.execute("TRUNCATE patients, providers, orders, care_plans, care_plan_versions CASCADE");
    }

    @Test
    @DisplayName("patients: a rejected row does not put the patient's data into the log")
    void rejectedPatientRow(CapturedOutput output) {
        reject("patients", "first_name <> '" + FIRST_NAME + "'");

        failLikeARequest(() -> orderService.createOrder(order()));

        assertRejectedBy(output, "test_reject");
        assertThat(leaked(output)).isEmpty();
    }

    @Test
    @DisplayName("patients: a duplicate MRN (two requests at once) does not put the MRN into the log")
    void duplicateMrn(CapturedOutput output) {
        orderService.createOrder(order());
        Patient second = new Patient();
        second.setFirstName("Other");
        second.setLastName("Person");
        second.setMrn(MRN);

        // saved directly: what a request does that passed the duplicate check before the other one committed
        failLikeARequest(() -> patients.saveAndFlush(second));

        assertRejectedBy(output, "duplicate key value violates unique constraint");
        assertThat(leaked(output)).isEmpty();
    }

    @Test
    @DisplayName("care_plans: a rejected row does not put the care plan content into the log")
    void rejectedCarePlanRow(CapturedOutput output) {
        OrderResponse created = orderService.createOrder(order());
        reject("care_plans", "content NOT LIKE 'Zqplan%'");

        failLikeARequest(() -> orderService.uploadCarePlan(created.getId(), CONTENT, null));

        assertRejectedBy(output, "test_reject");
        assertThat(leaked(output)).isEmpty();
    }

    @Test
    @DisplayName("care_plan_versions: a rejected row does not put the care plan content into the log")
    void rejectedVersionRow(CapturedOutput output) {
        OrderResponse created = orderService.createOrder(order());
        reject("care_plan_versions", "content NOT LIKE 'Zqplan%'");

        failLikeARequest(() -> orderService.uploadCarePlan(created.getId(), CONTENT, null));

        assertRejectedBy(output, "test_reject");
        assertThat(leaked(output)).isEmpty();
    }

    // ----- helpers -----

    private void reject(String table, String condition) {
        jdbc.execute("ALTER TABLE " + table + " ADD CONSTRAINT test_reject CHECK (" + condition + ") NOT VALID");
    }

    /** Runs a write that the database refuses, then logs the exception the way a web request would. */
    private void failLikeARequest(Runnable write) {
        Throwable thrown = catchThrowable(write::run);
        assertThat(thrown).isInstanceOf(DataIntegrityViolationException.class);
        errorHandler.handleUnexpectedException((Exception) thrown);
    }

    /** Guards against a test that passes only because nothing was captured. */
    private static void assertRejectedBy(CapturedOutput output, String expected) {
        assertThat(output.getAll().contains(expected)).as("the log reports the rejection").isTrue();
        assertThat(output.getAll().contains("Unexpected server error")).as("the handler logged it").isTrue();
    }

    private static List<String> leaked(CapturedOutput output) {
        String log = output.getAll();
        return Stream.concat(PATIENT_VALUES.stream(), Stream.of("Zqplan")).filter(log::contains).toList();
    }

    private static CreateOrderRequest order() {
        CreateOrderRequest request = new CreateOrderRequest();
        request.setPatientFirstName(FIRST_NAME);
        request.setPatientLastName(LAST_NAME);
        request.setPatientMrn(MRN);
        request.setPatientDateOfBirth(LocalDate.parse(BIRTH_DATE));
        request.setPatientAllergies(ALLERGIES);
        request.setProviderName("Dr Privacy");
        request.setProviderNpi("1234512345");
        request.setMedicationName("IVIG");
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
