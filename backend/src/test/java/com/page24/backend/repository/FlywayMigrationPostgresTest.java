package com.page24.backend.repository;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Runs the real Flyway migrations (src/main/resources/db/migration) against a real PostgreSQL
 * started by Testcontainers.
 *
 * The other integration tests use in-memory H2 with Flyway switched off, so the SQL migration
 * itself is never executed there. This test closes that gap. It needs Docker; when Docker is
 * not available the test is skipped instead of failing (GitHub Actions runners have Docker).
 *
 * Flyway is configured exactly like application.properties: baselineOnMigrate with baseline version 0.
 */
@Testcontainers(disabledWithoutDocker = true)
class FlywayMigrationPostgresTest {

    // One container for the whole class (static), shared by all tests; started and stopped by Testcontainers.
    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    // Tables created by V2__spring_batch_schema.sql (Spring Batch 6 job repository), alphabetically
    private static final List<String> EXPECTED_BATCH_TABLES = List.of(
            "batch_job_execution",
            "batch_job_execution_context",
            "batch_job_execution_params",
            "batch_job_instance",
            "batch_step_execution",
            "batch_step_execution_context");

    // Columns added to care_plans by V3, with the type and nullability the CarePlan entity maps (no default).
    private static final List<String> TIMING_COLUMNS = List.of(
            "attempt_count integer YES null",
            "finished_at timestamp without time zone YES null",
            "started_at timestamp without time zone YES null");

    @BeforeEach
    void resetDatabase() throws SQLException {
        // Every test starts from a completely empty schema.
        execute("DROP SCHEMA public CASCADE", "CREATE SCHEMA public");
    }

    @Test
    @DisplayName("on an empty database V1 creates audit_events with its columns and index")
    void migratesEmptyDatabase() throws SQLException {
        // When
        MigrateResult result = flyway().migrate();

        // Then: V1 to V10 ran and all are recorded as successful
        assertThat(result.success).isTrue();
        assertThat(result.migrationsExecuted).isEqualTo(10);
        assertThat(query("SELECT version || ':' || success FROM flyway_schema_history WHERE version IS NOT NULL ORDER BY installed_rank"))
                .containsExactly("1:true", "2:true", "3:true", "4:true", "5:true", "6:true", "7:true", "8:true", "9:true",
                        "10:true");

        // audit_events has the expected columns, types and nullability
        assertThat(query("""
                SELECT column_name || ' ' || data_type || ' ' || is_nullable
                FROM information_schema.columns
                WHERE table_name = 'audit_events'
                ORDER BY ordinal_position"""))
                .containsExactly(
                        "id bigint NO",
                        "actor_subject character varying NO",
                        "action character varying NO",
                        "target_id bigint YES",
                        "occurred_at timestamp with time zone NO");

        // the lookup index exists
        assertThat(query("SELECT indexname FROM pg_indexes WHERE tablename = 'audit_events' AND indexname = 'audit_events_actor_time'"))
                .containsExactly("audit_events_actor_time");

        // "orders" does not exist yet (Hibernate creates it later), and the ALTER ... IF EXISTS is skipped without error
        assertThat(query("SELECT table_name FROM information_schema.tables WHERE table_name = 'orders'")).isEmpty();
    }

    @Test
    @DisplayName("on a legacy database V1 adds the audit columns and backfills existing orders with 'legacy'")
    void migratesLegacyDatabaseWithExistingOrders() throws SQLException {
        // Given: an older database that already has an orders table with data and no Flyway history
        execute("CREATE TABLE orders (id BIGSERIAL PRIMARY KEY, medication_name VARCHAR(255))",
                "INSERT INTO orders (medication_name) VALUES ('Gamunex-C'), ('Metformin')");

        // When
        MigrateResult result = flyway().migrate();

        // Then: baselineOnMigrate lets Flyway adopt the existing schema, then V1 is applied on top
        assertThat(result.success).isTrue();
        assertThat(query("""
                SELECT column_name FROM information_schema.columns
                WHERE table_name = 'orders' AND column_name IN ('created_by_subject', 'updated_by_subject')
                ORDER BY column_name"""))
                .containsExactly("created_by_subject", "updated_by_subject");
        // pre-existing rows get the column default
        assertThat(query("SELECT created_by_subject || '/' || updated_by_subject FROM orders"))
                .containsExactly("legacy/legacy", "legacy/legacy");
        // history: the baseline marker (0) for the adopted schema, then V1 to V10 applied on top of it
        assertThat(query("SELECT version FROM flyway_schema_history WHERE version IS NOT NULL ORDER BY installed_rank"))
                .containsExactly("0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "10");
        assertThat(batchTables()).containsExactlyElementsOf(EXPECTED_BATCH_TABLES);
    }

    @Test
    @DisplayName("V3 on an empty database is a no-op: care_plans does not exist yet (Hibernate creates it later)")
    void v3IsANoOpOnAnEmptyDatabase() throws SQLException {
        MigrateResult result = flyway().migrate();

        assertThat(result.success).isTrue();
        assertThat(query("SELECT version || ':' || success FROM flyway_schema_history WHERE version = '3'"))
                .containsExactly("3:true");
        // ALTER TABLE IF EXISTS did not create the table, and nothing else appeared
        assertThat(query("SELECT table_name FROM information_schema.tables WHERE table_name = 'care_plans'")).isEmpty();
    }

    @Test
    @DisplayName("V3 on a legacy database adds the three timing columns; existing care plans get NULL, not 0")
    void v3AddsTimingColumnsToLegacyCarePlans() throws SQLException {
        // Given: an older database whose care_plans table already holds rows (no Flyway history yet)
        execute("""
                CREATE TABLE care_plans (
                    id BIGSERIAL PRIMARY KEY,
                    status VARCHAR(255) NOT NULL,
                    created_at TIMESTAMP,
                    updated_at TIMESTAMP)""",
                "INSERT INTO care_plans (status, created_at) VALUES ('COMPLETED', now()), ('FAILED', now())");

        // When
        MigrateResult result = flyway().migrate();

        // Then: columns exist with the types the CarePlan entity expects, are nullable and have no default
        assertThat(result.success).isTrue();
        assertThat(timingColumns("care_plans")).containsExactlyElementsOf(TIMING_COLUMNS);
        // pre-existing rows have no data: NULL in all three columns (a 0 would pollute averages and failure rates)
        assertThat(query("""
                SELECT count(*)::text FROM care_plans
                WHERE started_at IS NULL AND finished_at IS NULL AND attempt_count IS NULL"""))
                .containsExactly("2");
        // and the new columns accept values
        execute("""
                UPDATE care_plans SET started_at = now(), finished_at = now(), attempt_count = 2 WHERE id = 1""");
        assertThat(query("SELECT attempt_count::text FROM care_plans WHERE id = 1")).containsExactly("2");
    }

    @Test
    @DisplayName("V3 does not fail when the timing columns already exist (Hibernate or a manual ALTER got there first)")
    void v3ToleratesExistingTimingColumns() throws SQLException {
        // Given: V1 and V2 applied, then care_plans created with one of the new columns already present
        flyway(configure -> configure.target("2")).migrate();
        execute("CREATE TABLE care_plans (id BIGSERIAL PRIMARY KEY, status VARCHAR(255) NOT NULL, attempt_count INTEGER)",
                "INSERT INTO care_plans (status, attempt_count) VALUES ('COMPLETED', 3)");

        // When / Then: IF NOT EXISTS keeps the existing column and its data, and adds the missing two (V3, then V4 to V10)
        MigrateResult result = flyway().migrate();
        assertThat(result.success).isTrue();
        assertThat(result.migrationsExecuted).isEqualTo(8);
        assertThat(timingColumns("care_plans")).containsExactlyElementsOf(TIMING_COLUMNS);
        assertThat(query("SELECT attempt_count::text FROM care_plans")).containsExactly("3");
    }

    @Test
    @DisplayName("V2 creates the Spring Batch tables, sequences and constraints on an empty database")
    void v2CreatesSpringBatchSchema() throws SQLException {
        flyway().migrate();

        // PostgreSQL folds the unquoted names of the script to lower case
        assertThat(batchTables()).containsExactlyElementsOf(EXPECTED_BATCH_TABLES);
        assertThat(query("SELECT sequencename FROM pg_sequences WHERE sequencename LIKE 'batch\\_%' ORDER BY sequencename"))
                .containsExactly("batch_job_execution_seq", "batch_job_instance_seq", "batch_step_execution_seq");
        // the one-instance-per-(name, key) rule that makes job restarts and duplicate launches detectable
        assertThat(query("SELECT conname FROM pg_constraint WHERE conname = 'job_inst_un'")).containsExactly("job_inst_un");
        // the metadata tables start empty
        assertThat(query("SELECT count(*)::text FROM batch_job_instance")).containsExactly("0");
    }

    @Test
    @DisplayName("V2 applies on top of a database where only V1 was applied")
    void v2AppliesOnDatabaseWithV1AlreadyApplied() throws SQLException {
        // Given: a database migrated up to V1 only, like an environment deployed before Spring Batch existed
        MigrateResult v1Only = flyway(configure -> configure.target("1")).migrate();
        assertThat(v1Only.migrationsExecuted).isEqualTo(1);
        assertThat(batchTables()).isEmpty();
        execute("INSERT INTO audit_events (actor_subject, action, occurred_at) VALUES ('user-1', 'LOGIN', now())");

        // When
        MigrateResult result = flyway().migrate();

        // Then: V2 to V10 ran (V3 is a no-op here: there is no care_plans table), V1 data is untouched
        assertThat(result.success).isTrue();
        assertThat(result.migrationsExecuted).isEqualTo(9);
        assertThat(batchTables()).containsExactlyElementsOf(EXPECTED_BATCH_TABLES);
        assertThat(query("SELECT actor_subject FROM audit_events")).containsExactly("user-1");
    }

    @Test
    @DisplayName("V2 does not fail if the Batch tables already exist")
    void v2ToleratesExistingBatchTables() throws SQLException {
        // Given: the tables were created by hand before Flyway ran V2
        flyway(configure -> configure.target("1")).migrate();
        execute("CREATE TABLE batch_job_instance (job_instance_id BIGINT PRIMARY KEY)");

        // When / Then: IF NOT EXISTS keeps the existing table and creates the rest
        MigrateResult result = flyway().migrate();
        assertThat(result.success).isTrue();
        assertThat(batchTables()).containsExactlyElementsOf(EXPECTED_BATCH_TABLES);
    }

    @Test
    @DisplayName("running the migrations a second time changes nothing")
    void migrationIsIdempotent() throws SQLException {
        flyway().migrate();

        MigrateResult second = flyway().migrate();

        assertThat(second.success).isTrue();
        assertThat(second.migrationsExecuted).isZero();
    }

    @Test
    @DisplayName("audit_events accepts a complete row and rejects one without an actor")
    void auditEventsEnforcesNotNull() throws SQLException {
        flyway().migrate();

        execute("INSERT INTO audit_events (actor_subject, action, target_id, occurred_at) VALUES ('user-1', 'LOGIN', NULL, now())");
        assertThat(query("SELECT actor_subject || ':' || action FROM audit_events")).containsExactly("user-1:LOGIN");

        assertThatThrownBy(() -> execute(
                "INSERT INTO audit_events (actor_subject, action, occurred_at) VALUES (NULL, 'LOGIN', now())"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("actor_subject");
    }

    @Test
    @DisplayName("V4 on an empty database creates outbox_event with its columns, defaults and partial index")
    void v4CreatesTheOutboxOnAnEmptyDatabase() throws SQLException {
        flyway().migrate();

        assertThat(query("""
                SELECT column_name || ' ' || data_type || ' ' || is_nullable
                FROM information_schema.columns
                WHERE table_name = 'outbox_event'
                ORDER BY ordinal_position"""))
                .containsExactly(
                        "id bigint NO",
                        "event_id uuid NO",
                        "aggregate_id bigint NO",
                        "topic character varying NO",
                        "message_key character varying NO",
                        "payload text NO",
                        "created_at timestamp without time zone NO",
                        "sent_at timestamp without time zone YES",
                        "attempts integer NO",
                        "last_error character varying YES");
        assertThat(query("SELECT indexdef FROM pg_indexes WHERE indexname = 'outbox_event_unsent'"))
                .singleElement()
                .asString()
                .contains("(attempts, id)")
                .contains("WHERE (sent_at IS NULL)");

        execute("""
                INSERT INTO outbox_event (event_id, aggregate_id, topic, message_key, payload)
                VALUES ('00000000-0000-0000-0000-000000000001', 1, 't', '1', '{}')""");
        assertThat(query("""
                SELECT attempts || ':' || (created_at IS NOT NULL) || ':' || (sent_at IS NULL) FROM outbox_event"""))
                .containsExactly("0:true:true");
        // the same event can only be stored once
        assertThatThrownBy(() -> execute("""
                INSERT INTO outbox_event (event_id, aggregate_id, topic, message_key, payload)
                VALUES ('00000000-0000-0000-0000-000000000001', 2, 't', '2', '{}')"""))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("event_id");
    }

    @Test
    @DisplayName("V4 on a database that already has data adds the outbox and leaves the data alone")
    void v4AddsTheOutboxToADatabaseWithData() throws SQLException {
        // Given: an environment deployed before the outbox existed, with data in it
        flyway(configure -> configure.target("3")).migrate();
        execute("CREATE TABLE care_plans (id BIGSERIAL PRIMARY KEY, status VARCHAR(255) NOT NULL)",
                "INSERT INTO care_plans (status) VALUES ('PENDING'), ('COMPLETED')",
                "INSERT INTO audit_events (actor_subject, action, occurred_at) VALUES ('user-1', 'LOGIN', now())");

        // When
        MigrateResult result = flyway().migrate();

        // Then: V4 to V10 ran, the outbox is there and empty (nothing is back-filled), existing rows keep their data
        assertThat(result.success).isTrue();
        assertThat(result.migrationsExecuted).isEqualTo(7);
        assertThat(query("SELECT count(*)::text FROM outbox_event")).containsExactly("0");
        assertThat(query("SELECT status FROM care_plans ORDER BY id")).containsExactly("PENDING", "COMPLETED");
        assertThat(query("SELECT actor_subject FROM audit_events")).containsExactly("user-1");
    }

    @Test
    @DisplayName("V7 adds orders.reported_allergies; existing orders get NULL, and an empty database is left alone")
    void v7AddsReportedAllergiesToExistingOrders() throws SQLException {
        execute("CREATE TABLE orders (id BIGSERIAL PRIMARY KEY, medication_name VARCHAR(255))",
                "INSERT INTO orders (medication_name) VALUES ('IVIG')");

        assertThat(flyway().migrate().success).isTrue();

        assertThat(query("""
                SELECT data_type || ' ' || is_nullable FROM information_schema.columns
                WHERE table_name = 'orders' AND column_name = 'reported_allergies'"""))
                .containsExactly("text YES");
        assertThat(query("SELECT (reported_allergies IS NULL)::text FROM orders")).containsExactly("true");
    }

    @Test
    @DisplayName("V8 adds the rule check columns; versions written before get NULL, which reads as not checked")
    void v8AddsTheRuleCheckColumnsToExistingVersions() throws SQLException {
        flyway(configure -> configure.target("7")).migrate();
        execute("INSERT INTO care_plan_versions (care_plan_id, version_no, source, content, created_by_subject) "
                + "VALUES (1, 1, 'GENERATED', 'old text', 'system')");

        MigrateResult result = flyway(configure -> configure.target("8")).migrate();

        assertThat(result.success).isTrue();
        assertThat(result.migrationsExecuted).isEqualTo(1);
        assertThat(query("""
                SELECT column_name || ' ' || data_type || ' ' || is_nullable || ' ' || coalesce(column_default, 'null')
                FROM information_schema.columns
                WHERE table_name = 'care_plan_versions'
                  AND column_name IN ('section_status', 'allergy_status', 'rule_check')
                ORDER BY column_name"""))
                .containsExactly("allergy_status character varying YES null", "rule_check text YES null",
                        "section_status character varying YES null");
        assertThat(query("SELECT content || ':' || (section_status IS NULL) || (allergy_status IS NULL) "
                + "|| (rule_check IS NULL) FROM care_plan_versions")).containsExactly("old text:truetruetrue");
        // no CHECK constraint: the database never decides what a check may report
        assertThat(query("SELECT count(*)::text FROM pg_constraint WHERE conrelid = 'care_plan_versions'::regclass "
                + "AND contype = 'c' AND pg_get_constraintdef(oid) LIKE '%status%'")).containsExactly("0");
    }

    @Test
    @DisplayName("V9 creates the table of decisions on versions, empty, with its keys and checks; old versions get none")
    void v9CreatesTheDecisionTableAndLeavesOldVersionsUndecided() throws SQLException {
        flyway(configure -> configure.target("8")).migrate();
        execute("INSERT INTO care_plan_versions (care_plan_id, version_no, source, content, created_by_subject) "
                + "VALUES (1, 1, 'GENERATED', 'old text', 'system')");

        MigrateResult result = flyway(configure -> configure.target("9")).migrate();

        assertThat(result.success).isTrue();
        assertThat(result.migrationsExecuted).isEqualTo(1);
        assertThat(query("""
                SELECT column_name || ' ' || data_type || ' ' || is_nullable
                FROM information_schema.columns
                WHERE table_name = 'care_plan_version_reviews'
                ORDER BY ordinal_position"""))
                .containsExactly(
                        "id bigint NO",
                        "care_plan_version_id bigint NO",
                        "decision character varying NO",
                        "reviewer_subject character varying NO",
                        "decided_at timestamp with time zone NO",
                        "reason text YES",
                        "checks_acknowledged boolean YES");
        assertThat(query("SELECT count(*)::text FROM care_plan_version_reviews")).containsExactly("0");
        assertThat(query("""
                SELECT conname || ' ' || contype::text FROM pg_constraint
                WHERE conrelid = 'care_plan_version_reviews'::regclass ORDER BY conname"""))
                .containsExactly(
                        "care_plan_version_reviews_pkey p",
                        "ck_care_plan_version_reviews_decision c",
                        "ck_care_plan_version_reviews_reason c",
                        "fk_care_plan_version_reviews_version f");
        assertThat(query("SELECT indexname FROM pg_indexes WHERE tablename = 'care_plan_version_reviews' "
                + "AND indexname = 'ix_care_plan_version_reviews_version'"))
                .containsExactly("ix_care_plan_version_reviews_version");
        // running it again changes nothing
        assertThat(flyway(configure -> configure.target("9")).migrate().migrationsExecuted).isZero();
    }

    @Test
    @DisplayName("V5 on a database with care plans adds the claim columns; existing rows get 0 and NULL")
    void v5AddsClaimColumnsToExistingCarePlans() throws SQLException {
        flyway(configure -> configure.target("4")).migrate();
        execute("CREATE TABLE care_plans (id BIGSERIAL PRIMARY KEY, status VARCHAR(255) NOT NULL)",
                "INSERT INTO care_plans (status) VALUES ('PENDING'), ('PROCESSING'), ('COMPLETED')");

        MigrateResult result = flyway().migrate();

        assertThat(result.success).isTrue();
        assertThat(result.migrationsExecuted).isEqualTo(6);
        assertThat(query("""
                SELECT column_name || ' ' || data_type || ' ' || is_nullable || ' ' || coalesce(column_default, 'null')
                FROM information_schema.columns
                WHERE table_name = 'care_plans' AND column_name <> 'id' AND column_name <> 'status'
                ORDER BY column_name"""))
                .containsExactly(
                        "claim_token integer NO 0",
                        "claimed_event_id uuid YES null",
                        "lease_expires_at timestamp without time zone YES null",
                        "reclaim_count integer NO 0");
        assertThat(query("""
                SELECT claim_token || ':' || reclaim_count || ':' || (claimed_event_id IS NULL)
                       || ':' || (lease_expires_at IS NULL) FROM care_plans ORDER BY id"""))
                .containsExactly("0:0:true:true", "0:0:true:true", "0:0:true:true");
    }

    @Test
    @DisplayName("V6 on an empty database creates care_plan_versions with its constraints, without a foreign key yet")
    void v6CreatesTheVersionTableOnAnEmptyDatabase() throws SQLException {
        flyway().migrate();

        assertThat(query("""
                SELECT column_name || ' ' || data_type || ' ' || is_nullable
                FROM information_schema.columns
                WHERE table_name = 'care_plan_versions'
                ORDER BY ordinal_position"""))
                .containsExactly(
                        "id bigint NO",
                        "care_plan_id bigint NO",
                        "version_no integer NO",
                        "source character varying NO",
                        "content text NO",
                        "created_by_subject character varying NO",
                        "created_at timestamp with time zone NO",
                        "section_status character varying YES",
                        "allergy_status character varying YES",
                        "rule_check text YES");
        // care_plans does not exist, so there is nothing to reference (Hibernate adds the key later)
        assertThat(query("""
                SELECT conname FROM pg_constraint
                WHERE conrelid = 'care_plan_versions'::regclass AND contype = 'f'""")).isEmpty();

        String insert = """
                INSERT INTO care_plan_versions (care_plan_id, version_no, source, content, created_by_subject)
                VALUES (1, %d, '%s', 'text', 'system')""";
        execute(insert.formatted(1, "GENERATED"));
        assertThatThrownBy(() -> execute(insert.formatted(1, "UPLOADED")))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("uk_care_plan_versions_number");
        assertThatThrownBy(() -> execute(insert.formatted(2, "IMPORTED")))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("ck_care_plan_versions_source");
    }

    @Test
    @DisplayName("V6 on a database with care plans: each content becomes version 1, with who and when")
    void v6BackfillsExistingContentAsVersionOne() throws SQLException {
        // Given: orders and care plans from before V6, including a row where nothing about who or when is known
        execute("CREATE TABLE orders (id BIGINT PRIMARY KEY, updated_by_subject VARCHAR(255))",
                """
                CREATE TABLE care_plans (
                    id BIGINT PRIMARY KEY,
                    order_id BIGINT NOT NULL,
                    status VARCHAR(255) NOT NULL,
                    content TEXT,
                    is_uploaded BOOLEAN NOT NULL DEFAULT false,
                    finished_at TIMESTAMP,
                    updated_at TIMESTAMP,
                    created_at TIMESTAMP)""",
                "INSERT INTO orders (id, updated_by_subject) VALUES (1, 'user-a'), (2, 'user-b'), (3, NULL), (4, 'u')",
                """
                INSERT INTO care_plans (id, order_id, status, content, is_uploaded, finished_at, updated_at, created_at)
                VALUES
                  (1, 1, 'COMPLETED', 'generated text', false,
                      '2026-01-03 10:00:00', '2026-01-02 10:00:00', '2026-01-01 10:00:00'),
                  (2, 2, 'COMPLETED', 'uploaded text', true,
                      NULL, '2026-02-02 10:00:00', '2026-02-01 10:00:00'),
                  (3, 3, 'COMPLETED', 'uploaded, nothing known', true, NULL, NULL, NULL),
                  (4, 4, 'PENDING', NULL, false, NULL, NULL, '2026-03-01 10:00:00'),
                  (5, 1, 'COMPLETED', 'only created', false, NULL, NULL, '2026-04-01 10:00:00')""");

        // When
        assertThat(flyway().migrate().success).isTrue();

        // Then: the plan without content has no version; unknown uploader is 'legacy', generated is 'system'
        assertThat(query("""
                SELECT care_plan_id || '|' || version_no || '|' || source || '|' || content || '|' || created_by_subject
                FROM care_plan_versions ORDER BY care_plan_id"""))
                .containsExactly(
                        "1|1|GENERATED|generated text|system",
                        "2|1|UPLOADED|uploaded text|user-b",
                        "3|1|UPLOADED|uploaded, nothing known|legacy",
                        "5|1|GENERATED|only created|system");
        // finished_at first, then updated_at, then created_at
        assertThat(query("""
                SELECT (created_at = CASE care_plan_id
                            WHEN 1 THEN TIMESTAMP '2026-01-03 10:00:00'
                            WHEN 2 THEN TIMESTAMP '2026-02-02 10:00:00'
                            WHEN 5 THEN TIMESTAMP '2026-04-01 10:00:00' END)::text
                FROM care_plan_versions WHERE care_plan_id <> 3 ORDER BY care_plan_id"""))
                .containsExactly("true", "true", "true");
        // with none of them: the time of the migration
        assertThat(query("""
                SELECT (created_at > now() - INTERVAL '5 minutes')::text
                FROM care_plan_versions WHERE care_plan_id = 3""")).containsExactly("true");
        // the key exists and cascades
        assertThat(query("""
                SELECT constraint_name || ' ' || delete_rule FROM information_schema.referential_constraints
                WHERE constraint_name = 'fk_care_plan_versions_care_plan'"""))
                .containsExactly("fk_care_plan_versions_care_plan CASCADE");
        execute("DELETE FROM care_plans WHERE id = 1");
        assertThat(query("SELECT count(*)::text FROM care_plan_versions")).containsExactly("3");
    }

    @Test
    @DisplayName("V6 on an old care_plans table without is_uploaded and timing columns still copies the content")
    void v6ToleratesColumnsThatHibernateHasNotAddedYet() throws SQLException {
        execute("CREATE TABLE orders (id BIGINT PRIMARY KEY, medication_name VARCHAR(255))",
                "CREATE TABLE care_plans (id BIGINT PRIMARY KEY, order_id BIGINT, status VARCHAR(255), content TEXT)",
                "INSERT INTO orders (id) VALUES (1)",
                "INSERT INTO care_plans VALUES (1, 1, 'COMPLETED', 'old text')");

        assertThat(flyway().migrate().success).isTrue();

        assertThat(query("SELECT version_no || '|' || source || '|' || created_by_subject FROM care_plan_versions"))
                .containsExactly("1|GENERATED|system");
    }

    @Test
    @DisplayName("V10 on a database with data adds the two import tables, empty; a row can have only one result")
    void v10AddsTheImportTablesToADatabaseWithData() throws SQLException {
        flyway(configure -> configure.target("9")).migrate();
        execute("INSERT INTO audit_events (actor_subject, action, occurred_at) VALUES ('user-1', 'LOGIN', now())");

        MigrateResult result = flyway().migrate();

        assertThat(result.success).isTrue();
        assertThat(result.migrationsExecuted).isEqualTo(1);
        assertThat(query("SELECT actor_subject FROM audit_events")).containsExactly("user-1");
        assertThat(query("SELECT (SELECT count(*) FROM order_imports) + (SELECT count(*) FROM order_import_rows)"))
                .containsExactly("0");
        execute("INSERT INTO order_imports (submitted_by_subject, run_by_subject, created_at, total_rows) "
                + "VALUES ('p', 'p', now(), 1)");
        String insert = "INSERT INTO order_import_rows (import_id, line_number, outcome, created_at) "
                + "VALUES (%d, %d, '%s', now())";
        execute(insert.formatted(1, 2, "CREATED"));
        assertThatThrownBy(() -> execute(insert.formatted(1, 2, "FAILED")))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("uk_order_import_rows_line");
        assertThatThrownBy(() -> execute(insert.formatted(1, 3, "SKIPPED")))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("ck_order_import_rows_outcome");
        assertThatThrownBy(() -> execute(insert.formatted(99, 2, "CREATED")))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("fk_order_import_rows_import");
    }

    private Flyway flyway() {
        return flyway(configure -> { });
    }

    private Flyway flyway(Consumer<FluentConfiguration> customizer) {
        FluentConfiguration configuration = Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .baselineVersion("0");
        customizer.accept(configuration);
        return configuration.load();
    }

    private List<String> timingColumns(String table) throws SQLException {
        return query("""
                SELECT column_name || ' ' || data_type || ' ' || is_nullable || ' ' || coalesce(column_default, 'null')
                FROM information_schema.columns
                WHERE table_name = '%s' AND column_name IN ('started_at', 'finished_at', 'attempt_count')
                ORDER BY column_name""".formatted(table));
    }

    private List<String> batchTables() throws SQLException {
        return query("""
                SELECT table_name FROM information_schema.tables
                WHERE table_schema = 'public' AND table_name LIKE 'batch\\_%'
                ORDER BY table_name""");
    }

    private Connection connect() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private void execute(String... statements) throws SQLException {
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        }
    }

    private List<String> query(String sql) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (Connection connection = connect();
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            while (resultSet.next()) {
                rows.add(resultSet.getString(1));
            }
        }
        return rows;
    }
}
