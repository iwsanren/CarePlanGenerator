package com.page24.backend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * The result of one data row of an import. Holds no value from the file: only the line number, the order id, codes and
 * field names. The name of the unique constraint is repeated from V10 because Hibernate looks at it after Flyway.
 */
@Entity
@Table(name = "order_import_rows",
        uniqueConstraints = @UniqueConstraint(name = "uk_order_import_rows_line",
                columnNames = {"import_id", "line_number"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class OrderImportRow {

    private static final int FIELDS_LENGTH = 1000;
    private static final int WARNINGS_LENGTH = 500;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "import_id", nullable = false)
    private Long importId;

    @Column(name = "line_number", nullable = false)
    private int lineNumber;

    @Enumerated(EnumType.STRING)
    @Column(name = "outcome", nullable = false, length = 16)
    private Outcome outcome;

    @Column(name = "order_id")
    private Long orderId;

    @Column(name = "error_code", length = 64)
    private String errorCode;

    /** Comma-separated field names. */
    @Column(name = "error_fields", length = FIELDS_LENGTH)
    private String errorFields;

    /** Comma-separated warning codes. */
    @Column(name = "warning_codes", length = WARNINGS_LENGTH)
    private String warningCodes;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public static OrderImportRow created(long importId, int lineNumber, Long orderId, List<String> warningCodes,
                                         Instant now) {
        OrderImportRow row = of(importId, lineNumber, Outcome.CREATED, warningCodes, now);
        row.orderId = orderId;
        return row;
    }

    public static OrderImportRow failed(long importId, int lineNumber, String errorCode, List<String> errorFields,
                                        List<String> warningCodes, Instant now) {
        OrderImportRow row = of(importId, lineNumber, Outcome.FAILED, warningCodes, now);
        row.errorCode = errorCode;
        row.errorFields = joined(errorFields, FIELDS_LENGTH);
        return row;
    }

    private static OrderImportRow of(long importId, int lineNumber, Outcome outcome, List<String> warningCodes,
                                     Instant now) {
        OrderImportRow row = new OrderImportRow();
        row.importId = importId;
        row.lineNumber = lineNumber;
        row.outcome = outcome;
        row.warningCodes = joined(warningCodes, WARNINGS_LENGTH);
        row.createdAt = now.truncatedTo(ChronoUnit.MICROS);
        return row;
    }

    private static String joined(List<String> values, int maxLength) {
        if (values.isEmpty()) {
            return null;
        }
        String joined = String.join(",", values);
        return joined.length() <= maxLength ? joined : joined.substring(0, maxLength);
    }

    public enum Outcome {
        CREATED,
        FAILED
    }
}
