package com.page24.backend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * An accepted CSV file (V10__order_imports.sql). The file content is patient data: there is deliberately no toString.
 * Changes after the insert go through the update statements of OrderImportRepository, so that the job thread, a
 * restart request and the clean-up cannot overwrite each other's columns with a stale copy.
 */
@Entity
@Table(name = "order_imports")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class OrderImport {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "submitted_by_subject", nullable = false, updatable = false)
    private String submittedBySubject;

    @Column(name = "run_by_subject", nullable = false)
    private String runBySubject;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "total_rows", nullable = false, updatable = false)
    private int totalRows;

    /** Null once deleted. The length only matters to H2 in tests; PostgreSQL maps it to bytea. */
    @Column(name = "file_content", length = 1_048_576)
    private byte[] fileContent;

    @Column(name = "file_deleted_at")
    private Instant fileDeletedAt;

    @Column(name = "stopped_at_line")
    private Integer stoppedAtLine;

    @Column(name = "stopped_reason", length = 100)
    private String stoppedReason;

    public static OrderImport received(String subject, int totalRows, byte[] content, Instant now) {
        OrderImport received = new OrderImport();
        received.submittedBySubject = subject;
        received.runBySubject = subject;
        received.totalRows = totalRows;
        received.fileContent = content.clone();
        // microseconds, like the column
        received.createdAt = now.truncatedTo(ChronoUnit.MICROS);
        return received;
    }
}
