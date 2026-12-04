package com.page24.backend.batch;

import com.page24.backend.BackendApplication;
import com.page24.backend.entity.OrderImport;
import com.page24.backend.intake.HospitalDAdapter;
import com.page24.backend.repository.OrderImportRepository;
import com.page24.backend.service.DataInitializationService;
import com.page24.backend.service.QueueService;
import jakarta.servlet.MultipartConfigElement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The bulk import in the whole application on a real PostgreSQL: Flyway, Hibernate, the Batch job repository, security
 * and auditing as shipped. Only the Redis queue is a mock, which is also how a technical failure in the middle of a
 * file is produced. Needs Docker; skipped without it (CI fails if a *PostgresTest is skipped).
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(classes = BackendApplication.class, properties = {
        "spring.jpa.show-sql=false",
        "careplan.worker.enabled=false",
        // the clean-up runs once at start-up; the tests call it themselves after that
        "careplan.import.cleanup-interval=1h"
})
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class OrderImportPostgresTest {

    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    private static final String HEADER = String.join(",", HospitalDAdapter.columns()) + ",allergies";
    private static final String DOCTOR = "Dr. Demo One";
    private static final String NPI = "1111111111";

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private OrderImportRepository imports;
    @Autowired private OrderImportLauncher launcher;
    @Autowired private OrderImportCleanup cleanup;
    @Autowired private JobRepository jobRepository;
    @Autowired private MultipartConfigElement multipartConfig;
    @MockitoBean private QueueService queue;
    @MockitoBean private DataInitializationService seed;

    @BeforeEach
    void emptyTables() {
        // without RESTART IDENTITY: the Batch tables keep their instances, so import ids must not come back
        jdbc.execute("TRUNCATE order_imports, order_import_rows, patients, providers, orders, audit_events CASCADE");
        reset(queue);
    }

    @AfterEach
    void dropTestTriggers() {
        jdbc.execute("DROP FUNCTION IF EXISTS test_refuse() CASCADE");
    }

    // ----- a file with good and bad rows -----

    @Test
    @DisplayName("each row gets its own result; refused rows leave nothing behind; the uploader is recorded")
    void importsAMixedFile() throws Exception {
        String file = csv(
                row("100001", "Ann", "Alpha", "19800101", "IVIG", "\"first line\nsecond line\"", "Penicillin"),
                row("12", "Bad", "Mrn", "19800101", "IVIG", "", ""),
                row("100002", "Bad", "Date", "19801341", "IVIG", "", ""),
                row("100001", "Ann", "Alpha", "19800101", "IVIG", "", "Penicillin"),
                row("100001", "Ann", "Alpha", "19800101", "Rituximab", "", "Latex"),
                row("100003", "Cara", "Gamma", "19800101", "x".repeat(300), "", ""),
                "only,three,values",
                row("100004", "Ann", "Alpha", "19900101", "IVIG", "", ""),
                row("100005", "Dan", "Delta", "19800101", "IVIG", "", "").replace(DOCTOR, "Dr. Someone Else"));

        long id = upload(file, "pharm-1");

        view(id).andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.totalRows").value(9))
                .andExpect(jsonPath("$.createdCount").value(2))
                .andExpect(jsonPath("$.failedCount").value(7))
                .andExpect(jsonPath("$.pendingCount").value(0))
                .andExpect(jsonPath("$.fileAvailable").value(false));
        // line 3 belongs to the quoted note of the first row
        assertThat(results(id)).containsExactly(
                "2 CREATED - - -",
                "4 FAILED VALIDATION_FAILED patient.mrn -",
                "5 FAILED INVALID_DATE_OF_BIRTH pt_dob_yyyymmdd -",
                "6 FAILED DUPLICATE_ORDER_SAME_DAY - -",
                "7 FAILED CONFIRMATION_REQUIRED - PATIENT_ALLERGY_MISMATCH",
                "8 FAILED ROW_REJECTED_BY_DATABASE - -",
                "9 FAILED ROW_COLUMN_COUNT - -",
                "10 CREATED - - PATIENT_SIMILAR_NAME",
                "11 FAILED DUPLICATE_NPI_NAME_MISMATCH - -");

        assertThat(count("orders")).isEqualTo(2);
        assertThat(count("care_plans")).isEqualTo(2);
        verify(queue, times(2)).enqueue(anyLong());
        // nothing of a refused row stays, not even the patient the rejected row would have created
        assertThat(strings("SELECT mrn FROM patients ORDER BY mrn")).containsExactly("100001", "100004");
        assertThat(strings("SELECT allergies FROM patients WHERE mrn = '100001'")).containsExactly("Penicillin");
        assertThat(strings("SELECT patient_records FROM orders ORDER BY id")).first().isEqualTo("first line\nsecond line");
        assertThat(strings("SELECT created_by_subject FROM orders")).containsOnly("pharm-1");
        assertThat(audit()).containsExactlyInAnyOrder(
                "pharm-1 ORDER_CREATED", "pharm-1 ORDER_CREATED", "pharm-1 ORDER_IMPORT_SUBMITTED");
        assertThat(strings("SELECT target_id::text FROM audit_events WHERE action = 'ORDER_IMPORT_SUBMITTED'"))
                .containsExactly(String.valueOf(id));
        assertThat(strings("SELECT (file_content IS NULL AND file_deleted_at IS NOT NULL)::text FROM order_imports"))
                .containsExactly("true");
    }

    @Test
    @DisplayName("names, MRNs and allergies reach neither the Batch tables, the import tables, the audit nor the log")
    void keepsPatientDataOutOfMetadataAndLogs(CapturedOutput output) throws Exception {
        long id = upload(csv(
                row("918273", "Qorvina", "Zyxquill", "19800101", "IVIG", "", "Vexamycin"),
                row("918273", "Qorvina", "Zyxquill", "19800101", "Other", "", "Different Vexamycin"),
                row("918273", "Qorvina", "Zyxquill", "19800101", "IVIG", "", "Vexamycin"),
                row("91827", "Qorvina", "Zyxquill", "19800101", "IVIG", "", ""),
                row("918274", "Qorvina", "Zyxquill", "19810101", "y".repeat(300), "", "")), "pharm-1");

        view(id).andExpect(jsonPath("$.status").value("COMPLETED")).andExpect(jsonPath("$.failedCount").value(4));
        List<String> stored = new ArrayList<>();
        for (String table : List.of("batch_job_instance", "batch_job_execution", "batch_job_execution_params",
                "batch_job_execution_context", "batch_step_execution", "batch_step_execution_context",
                "order_imports", "order_import_rows", "audit_events")) {
            stored.addAll(strings("SELECT t::text FROM " + table + " t"));
        }
        // timestamps go first: their microseconds are six digits too and could look like the MRN by chance
        assertThat(stored).isNotEmpty()
                .map(line -> line.replaceAll("\\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d(\\.\\d+)?", "time"))
                .noneMatch(line -> line.contains("Zyxquill") || line.contains("Qorvina")
                        || line.contains("91827") || line.contains("Vexamycin"));
        assertThat(output.getAll()).doesNotContain("Zyxquill", "Qorvina", "918273", "Vexamycin");
        assertThat(strings("SELECT parameter_name FROM batch_job_execution_params p "
                + "WHERE p.parameter_value = '" + id + "'")).containsOnly("importId");
    }

    // ----- technical failures and restarts -----

    @Test
    @DisplayName("the queue fails at the third row: the job fails with two orders; a restart creates the rest once")
    void restartsAfterATechnicalFailure(CapturedOutput output) throws Exception {
        AtomicInteger calls = new AtomicInteger();
        doAnswer(call -> {
            if (calls.incrementAndGet() == 3) {
                throw new RedisConnectionFailureException("could not send Zyxquill");
            }
            return null;
        }).when(queue).enqueue(anyLong());

        long id = upload(fourRows(), "pharm-1");

        view(id).andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.createdCount").value(2))
                .andExpect(jsonPath("$.pendingCount").value(2))
                .andExpect(jsonPath("$.stoppedAtLine").value(4))
                .andExpect(jsonPath("$.stoppedReason").value("RedisConnectionFailureException"))
                .andExpect(jsonPath("$.fileAvailable").value(true));
        assertThat(count("orders")).isEqualTo(2);
        // Batch logs and stores what the step threw, with its causes: the original exception must not be among them.
        // The log has the whole chain; the stored message is cut off after 2500 characters.
        assertThat(output.getAll())
                .contains("Caused by: com.page24.backend.batch.OrderImportStoppedException: "
                        + "Order import stopped at line 4: RedisConnectionFailureException")
                .doesNotContain("Zyxquill");
        assertThat(strings("SELECT coalesce(exit_message, '') FROM batch_step_execution "
                + "UNION ALL SELECT coalesce(exit_message, '') FROM batch_job_execution"))
                .noneMatch(message -> message.contains("Zyxquill"));

        reset(queue);
        restart(id, "pharm-2");

        view(id).andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.createdCount").value(4))
                .andExpect(jsonPath("$.failedCount").value(0))
                .andExpect(jsonPath("$.stoppedAtLine").isEmpty())
                .andExpect(jsonPath("$.fileAvailable").value(false));
        assertThat(strings("SELECT medication_name || ' ' || created_by_subject FROM orders ORDER BY id"))
                .containsExactly("Drug1 pharm-1", "Drug2 pharm-1", "Drug3 pharm-2", "Drug4 pharm-2");
        assertThat(audit()).contains("pharm-2 ORDER_IMPORT_RESTARTED");
        mvc.perform(post("/api/v1/order-imports/{id}/restart", id).with(pharmacist("pharm-2")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IMPORT_ALREADY_COMPLETED"));
    }

    @Test
    @DisplayName("if the result of a row cannot be written, its order is rolled back with it")
    void rollsTheOrderBackWithItsResult() throws Exception {
        refuse("order_import_rows", "NEW.outcome = 'CREATED' AND NEW.line_number = 3");

        long id = upload(fourRows(), "pharm-1");

        view(id).andExpect(jsonPath("$.status").value("FAILED")).andExpect(jsonPath("$.stoppedAtLine").value(3));
        assertThat(count("orders")).isEqualTo(1);
        assertThat(count("patients")).isEqualTo(1);
        assertThat(audit()).containsOnlyOnce("pharm-1 ORDER_CREATED");

        dropTestTriggers();
        restart(id, "pharm-1");

        view(id).andExpect(jsonPath("$.status").value("COMPLETED")).andExpect(jsonPath("$.createdCount").value(4));
        assertThat(count("orders")).isEqualTo(4);
    }

    @Test
    @DisplayName("a row that always fails the same way: restarts stop there; uploading again never creates twice")
    void aRowThatAlwaysStopsTheJob() throws Exception {
        refuse("orders", "NEW.medication_name = 'Drug2'");
        String file = fourRows();
        long first = upload(file, "pharm-1");

        restart(first, "pharm-1");

        view(first).andExpect(jsonPath("$.status").value("FAILED")).andExpect(jsonPath("$.stoppedAtLine").value(3));
        assertThat(count("orders")).isEqualTo(1);

        // the same file again, the same day: the order that exists is blocked, the job stops at the same line
        long again = upload(file, "pharm-1");
        assertThat(results(again)).containsExactly("2 FAILED DUPLICATE_ORDER_SAME_DAY - -");
        view(again).andExpect(jsonPath("$.stoppedAtLine").value(3));
        assertThat(count("orders")).isEqualTo(1);

        // the next day, without the failing line: the existing order asks for confirmation, the rest is created
        jdbc.update("UPDATE orders SET created_at = created_at - INTERVAL '1 day'");
        String withoutTheLine = file.lines().filter(line -> !line.contains("Drug2"))
                .reduce("", (text, line) -> text + line + "\n");
        long fixed = upload(withoutTheLine, "pharm-1");
        assertThat(results(fixed)).containsExactly(
                "2 FAILED CONFIRMATION_REQUIRED - ORDER_CROSS_DAY_DUPLICATE",
                "3 CREATED - - -",
                "4 CREATED - - -");
        long onceMore = upload(withoutTheLine, "pharm-1");
        view(onceMore).andExpect(jsonPath("$.createdCount").value(0));
        assertThat(strings("SELECT medication_name FROM orders ORDER BY id"))
                .containsExactly("Drug1", "Drug3", "Drug4");
    }

    @Test
    @DisplayName("a run left as started by a dead process is shown as interrupted and can be restarted, twice")
    void restartsInterruptedRuns() throws Exception {
        refuse("order_import_rows", "NEW.line_number = 3");
        long id = upload(fourRows(), "pharm-1");

        leaveAsRunning(id);
        view(id).andExpect(jsonPath("$.status").value("INTERRUPTED"));
        restart(id, "pharm-1");
        view(id).andExpect(jsonPath("$.status").value("FAILED"));

        // the second time Batch has already marked the instance as recovered once
        leaveAsRunning(id);
        dropTestTriggers();
        restart(id, "pharm-1");

        view(id).andExpect(jsonPath("$.status").value("COMPLETED")).andExpect(jsonPath("$.createdCount").value(4));
        assertThat(count("orders")).isEqualTo(4);
        assertThat(executions(id)).hasSize(3);
    }

    @Test
    @DisplayName("an import that never started, with or without a job instance, can be started with a restart")
    void startsImportsThatNeverStarted() throws Exception {
        long stored = storeWithoutRunning(csv(row("100001", "Ann", "Alpha", "19800101", "IVIG", "", "")));
        long halfStarted = storeWithoutRunning(csv(row("100002", "Ben", "Beta", "19800101", "IVIG", "", "")));
        // the process died after Batch had written the instance and before it wrote the first execution
        jobRepository.createJobInstance(OrderImportJobConfig.JOB_NAME,
                new JobParametersBuilder().addLong(OrderImportJobConfig.IMPORT_ID, halfStarted).toJobParameters());

        for (long id : List.of(stored, halfStarted)) {
            view(id).andExpect(jsonPath("$.status").value("NOT_STARTED"))
                    .andExpect(jsonPath("$.pendingCount").value(1));
            restart(id, "pharm-2");
            view(id).andExpect(jsonPath("$.status").value("COMPLETED"))
                    .andExpect(jsonPath("$.createdCount").value(1));
        }
        assertThat(strings("SELECT created_by_subject FROM orders")).containsExactly("pharm-2", "pharm-2");
    }

    // ----- deleting files -----

    @Test
    @DisplayName("running and queued imports keep their file however old it is, and cannot be restarted")
    void leavesHeldImportsAlone() throws Exception {
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(call -> {
            reached.countDown();
            release.await(30, TimeUnit.SECONDS);
            return null;
        }).when(queue).enqueue(anyLong());
        long running = submit(csv(row("100001", "Ann", "Alpha", "19800101", "IVIG", "", "")), "pharm-1");
        long queued = submit(csv(row("100002", "Ben", "Beta", "19800101", "IVIG", "", "")), "pharm-1");
        try {
            assertThat(reached.await(30, TimeUnit.SECONDS)).isTrue();
            view(running).andExpect(jsonPath("$.status").value("RUNNING"));
            view(queued).andExpect(jsonPath("$.status").value("QUEUED"));
            for (long id : List.of(running, queued)) {
                mvc.perform(post("/api/v1/order-imports/{id}/restart", id).with(pharmacist("pharm-1")))
                        .andExpect(status().isConflict())
                        .andExpect(jsonPath("$.code").value("IMPORT_ALREADY_RUNNING"));
            }
            age(running, queued);

            cleanup.deleteExpiredFiles();

            assertThat(withFile()).containsExactly(running, queued);
        } finally {
            release.countDown();
        }
        awaitEndOf(running);
        awaitEndOf(queued);
        assertThat(count("orders")).isEqualTo(2);
        assertThat(withFile()).isEmpty();
    }

    @Test
    @DisplayName("after the retention period the file goes, whether the import failed, was interrupted or never ran")
    void deletesExpiredFiles() throws Exception {
        refuse("order_import_rows", "true");
        long failed = upload(fourRows(), "pharm-1");
        long interrupted = upload(fourRows(), "pharm-1");
        leaveAsRunning(interrupted);
        long neverStarted = storeWithoutRunning(fourRows());
        long recent = storeWithoutRunning(fourRows());
        age(failed, interrupted, neverStarted);

        cleanup.deleteExpiredFiles();

        assertThat(withFile()).containsExactly(recent);
        for (long id : List.of(failed, interrupted, neverStarted)) {
            expectExpired(id);
        }
        // past the period but not yet swept: refused as well, and deleted there and then
        age(recent);
        expectExpired(recent);
        assertThat(withFile()).isEmpty();
    }

    // ----- who may do what, and what is refused -----

    @Test
    @DisplayName("only pharmacists may upload, read or restart")
    void isForPharmacistsOnly() throws Exception {
        MockMultipartFile file = file(fourRows());

        mvc.perform(multipart("/api/v1/order-imports").file(file)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/order-imports/1")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/order-imports/1/restart")).andExpect(status().isUnauthorized());
        RequestPostProcessor assistant = user("assistant-1").roles("ASSISTANT");
        mvc.perform(multipart("/api/v1/order-imports").file(file).with(assistant)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/order-imports/1").with(assistant)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/order-imports/1/restart").with(assistant)).andExpect(status().isForbidden());
        assertThat(count("order_imports")).isZero();
        assertThat(audit()).isEmpty();
    }

    @Test
    @DisplayName("a file that is empty, too large, too long or has another header is refused and nothing is stored")
    void refusesWholeFiles() throws Exception {
        String oneRow = row("918273", "Qorvina", "Zyxquill", "19800101", "IVIG", "", "");
        expectRefused("", "IMPORT_FILE_EMPTY");
        expectRefused(HEADER + "\n" + oneRow + "," + "z".repeat(256 * 1024), "IMPORT_FILE_TOO_LARGE");
        expectRefused(HEADER + "\n" + (oneRow + "\n").repeat(51), "IMPORT_TOO_MANY_ROWS");
        expectRefused(oneRow + "\n" + oneRow, "IMPORT_HEADER_INVALID");
        mvc.perform(multipart("/api/v1/order-imports").with(pharmacist("pharm-1")))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/order-imports/999999").with(pharmacist("pharm-1")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("IMPORT_NOT_FOUND"));
        mvc.perform(post("/api/v1/order-imports/999999/restart").with(pharmacist("pharm-1")))
                .andExpect(status().isNotFound());
        assertThat(count("order_imports")).isZero();
        assertThat(count("orders")).isZero();
    }

    @Test
    @DisplayName("uploads stay in memory instead of temporary files, and Hibernate added nothing to the V10 tables")
    void configuration() {
        assertThat((long) multipartConfig.getFileSizeThreshold()).isGreaterThanOrEqualTo(multipartConfig.getMaxFileSize());
        assertThat(strings("SELECT conname FROM pg_constraint WHERE conrelid = 'order_import_rows'::regclass "
                + "ORDER BY conname")).containsExactly("ck_order_import_rows_outcome", "fk_order_import_rows_import",
                "order_import_rows_pkey", "uk_order_import_rows_line");
        assertThat(strings("SELECT data_type FROM information_schema.columns "
                + "WHERE table_name = 'order_imports' AND column_name = 'file_content'")).containsExactly("bytea");
    }

    // ----- helpers -----

    private static String row(String mrn, String given, String family, String dob, String drug, String note,
                              String allergies) {
        return String.join(",", "EXAMPLE", "REQ", "2026-12-04T00:00:00Z", mrn, given, family, dob, NPI, DOCTOR, drug,
                "G70.00", "", "", note, allergies);
    }

    private static String csv(String... rows) {
        return HEADER + "\n" + String.join("\n", rows) + "\n";
    }

    /** Four new patients on lines 2 to 5, with the drugs Drug1 to Drug4. */
    private static String fourRows() {
        return csv(row("200001", "One", "Test", "19800101", "Drug1", "", ""),
                row("200002", "Two", "Test", "19800101", "Drug2", "", ""),
                row("200003", "Three", "Test", "19800101", "Drug3", "", ""),
                row("200004", "Four", "Test", "19800101", "Drug4", "", ""));
    }

    private static MockMultipartFile file(String content) {
        return new MockMultipartFile("file", "orders.csv", "text/csv", content.getBytes(StandardCharsets.UTF_8));
    }

    private static RequestPostProcessor pharmacist(String subject) {
        return user(subject).roles("PHARMACIST");
    }

    private long submit(String content, String subject) throws Exception {
        String body = mvc.perform(multipart("/api/v1/order-imports").file(file(content)).with(pharmacist(subject)))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        return Long.parseLong(body.replaceAll("\\D", ""));
    }

    /** Uploads and waits for the run to end. */
    private long upload(String content, String subject) throws Exception {
        long id = submit(content, subject);
        awaitEndOf(id);
        return id;
    }

    private void restart(long id, String subject) throws Exception {
        mvc.perform(post("/api/v1/order-imports/{id}/restart", id).with(pharmacist(subject)))
                .andExpect(status().isAccepted());
        awaitEndOf(id);
    }

    private void awaitEndOf(long id) {
        await().atMost(Duration.ofSeconds(30)).until(() -> !launcher.holds(id));
    }

    private ResultActions view(long id) throws Exception {
        return mvc.perform(get("/api/v1/order-imports/{id}", id).with(pharmacist("pharm-1")))
                .andExpect(status().isOk());
    }

    private void expectRefused(String content, String code) throws Exception {
        String body = mvc.perform(multipart("/api/v1/order-imports").file(file(content)).with(pharmacist("pharm-1")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(code))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("Zyxquill", "918273");
    }

    private void expectExpired(long id) throws Exception {
        mvc.perform(post("/api/v1/order-imports/{id}/restart", id).with(pharmacist("pharm-1")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IMPORT_FILE_EXPIRED"));
    }

    private long storeWithoutRunning(String content) {
        return imports.save(OrderImport.received("pharm-1", (int) content.lines().count() - 1,
                content.getBytes(StandardCharsets.UTF_8), Instant.now())).getId();
    }

    private void age(Long... ids) {
        for (Long id : ids) {
            jdbc.update("UPDATE order_imports SET created_at = created_at - INTERVAL '25 hours' WHERE id = ?", id);
        }
    }

    private List<Long> withFile() {
        return jdbc.queryForList("SELECT id FROM order_imports WHERE file_content IS NOT NULL ORDER BY id", Long.class);
    }

    private List<Long> executions(long importId) {
        return jdbc.queryForList("SELECT job_execution_id FROM batch_job_execution_params "
                        + "WHERE parameter_name = 'importId' AND parameter_value = ? ORDER BY job_execution_id",
                Long.class, String.valueOf(importId));
    }

    /** What the metadata looks like when the process dies during a run. */
    private void leaveAsRunning(long importId) {
        List<Long> all = executions(importId);
        Long last = all.get(all.size() - 1);
        jdbc.update("UPDATE batch_job_execution SET status = 'STARTED', end_time = NULL, exit_code = 'UNKNOWN' "
                + "WHERE job_execution_id = ?", last);
        jdbc.update("UPDATE batch_step_execution SET status = 'STARTED', end_time = NULL, exit_code = 'EXECUTING' "
                + "WHERE job_execution_id = ?", last);
    }

    /** Makes PostgreSQL fail inserts with an error that is not about the values, with a marker in its message. */
    private void refuse(String table, String condition) {
        jdbc.execute("CREATE OR REPLACE FUNCTION test_refuse() RETURNS trigger LANGUAGE plpgsql AS "
                + "$$ BEGIN RAISE EXCEPTION 'refused by the test'; END $$");
        jdbc.execute("CREATE TRIGGER test_refuse BEFORE INSERT ON " + table + " FOR EACH ROW WHEN (" + condition
                + ") EXECUTE FUNCTION test_refuse()");
    }

    private List<String> results(long importId) {
        return jdbc.queryForList("SELECT line_number || ' ' || outcome || ' ' || coalesce(error_code, '-') || ' ' "
                + "|| coalesce(error_fields, '-') || ' ' || coalesce(warning_codes, '-') "
                + "FROM order_import_rows WHERE import_id = ? ORDER BY line_number", String.class, importId);
    }

    private List<String> audit() {
        return strings("SELECT actor_subject || ' ' || action FROM audit_events ORDER BY id");
    }

    private List<String> strings(String sql) {
        return jdbc.queryForList(sql, String.class);
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }
}
