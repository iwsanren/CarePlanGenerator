package com.page24.backend.batch;

import com.page24.backend.dto.OrderImportAccepted;
import com.page24.backend.dto.OrderImportResponse;
import com.page24.backend.entity.OrderImport;
import com.page24.backend.entity.OrderImportRow;
import com.page24.backend.exception.BlockError;
import com.page24.backend.exception.OrderImportNotFoundException;
import com.page24.backend.exception.ValidationError;
import com.page24.backend.repository.OrderImportRepository;
import com.page24.backend.repository.OrderImportRowRepository;
import com.page24.backend.security.Actor;
import com.page24.backend.security.Audited;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * Accepts CSV files, restarts imports and reports their results. Pharmacists only: one file can cause as many LLM
 * calls as it has rows.
 */
@Service
@Profile("!lambda")
@PreAuthorize("hasRole('PHARMACIST')")
public class OrderImportService {

    private final OrderImportRepository imports;
    private final OrderImportRowRepository rows;
    private final OrderImportLauncher launcher;
    private final OrderImportProperties properties;
    private final Clock clock;

    OrderImportService(OrderImportRepository imports, OrderImportRowRepository rows, OrderImportLauncher launcher,
                       OrderImportProperties properties, Clock clock) {
        this.imports = imports;
        this.rows = rows;
        this.launcher = launcher;
        this.properties = properties;
        this.clock = clock;
    }

    /** Checks the file as a whole, stores it and queues its job. */
    @Audited("ORDER_IMPORT_SUBMITTED")
    public OrderImportAccepted submit(MultipartFile file) {
        byte[] content = contentOf(file);
        int totalRows = OrderImportCsv.read(content, properties.maxRows()).size();
        long importId = imports.save(OrderImport.received(Actor.subject(), totalRows, content, clock.instant()))
                .getId();
        // not reserved: a restart request for this id came in between and has queued it already
        if (launcher.reserve(importId)) {
            launcher.launch(importId);
        }
        return new OrderImportAccepted(importId);
    }

    /**
     * Runs an import again that did not complete, including one that never started. Rows that have a result keep it;
     * the others are processed in the name of the caller.
     */
    @Audited("ORDER_IMPORT_RESTARTED")
    public OrderImportAccepted restart(Long importId) {
        require(importId);
        if (!launcher.reserve(importId)) {
            throw new BlockError("IMPORT_ALREADY_RUNNING", "This import is queued or running");
        }
        boolean queued = false;
        try {
            checkRestartable(importId);
            imports.startRunBy(importId, Actor.subject());
            queued = true;
            launcher.launch(importId);
        } finally {
            if (!queued) {
                launcher.release(importId);
            }
        }
        return new OrderImportAccepted(importId);
    }

    public OrderImportResponse get(Long importId) {
        // in this order: read the other way round, a run ending in between would look interrupted
        boolean held = launcher.holds(importId);
        Optional<JobExecution> execution = launcher.lastExecution(importId);
        OrderImport stored = require(importId);
        List<OrderImportRow> results = rows.findByImportIdOrderByLineNumber(importId);
        int created = (int) results.stream().filter(r -> r.getOutcome() == OrderImportRow.Outcome.CREATED).count();
        return new OrderImportResponse(
                importId,
                statusOf(held, execution),
                stored.getCreatedAt(),
                stored.getTotalRows(),
                created,
                results.size() - created,
                stored.getTotalRows() - results.size(),
                stored.getFileContent() != null,
                stored.getStoppedAtLine(),
                stored.getStoppedReason(),
                results.stream().map(OrderImportService::toResponse).toList());
    }

    private OrderImport require(Long importId) {
        return imports.findById(importId).orElseThrow(() -> new OrderImportNotFoundException(importId));
    }

    private void checkRestartable(Long importId) {
        BatchStatus status = launcher.lastExecution(importId).map(JobExecution::getStatus).orElse(null);
        if (status == BatchStatus.COMPLETED) {
            throw new BlockError("IMPORT_ALREADY_COMPLETED", "This import has completed");
        }
        if (status == BatchStatus.UNKNOWN || status == BatchStatus.ABANDONED) {
            throw new BlockError("IMPORT_NOT_RESTARTABLE", "This import cannot be restarted; upload the file again");
        }
        OrderImport stored = require(importId);
        Instant now = clock.instant();
        boolean expired = stored.getCreatedAt().isBefore(properties.fileCutoff(now));
        if (expired) {
            imports.clearFile(importId, now);
        }
        if (expired || stored.getFileContent() == null) {
            throw new BlockError("IMPORT_FILE_EXPIRED", "The uploaded file has been deleted; upload it again");
        }
    }

    private byte[] contentOf(MultipartFile file) {
        if (file.isEmpty()) {
            throw new ValidationError("IMPORT_FILE_EMPTY", "The file needs a header row and at least one data row");
        }
        if (file.getSize() > properties.maxFileSize().toBytes()) {
            throw new ValidationError("IMPORT_FILE_TOO_LARGE",
                    "The file is larger than " + properties.maxFileSize().toKilobytes() + " KB");
        }
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw new ValidationError("IMPORT_FILE_UNREADABLE", "Could not read the uploaded file");
        }
    }

    private static String statusOf(boolean held, Optional<JobExecution> execution) {
        if (execution.map(e -> e.getStatus() == BatchStatus.COMPLETED).orElse(false)) {
            return "COMPLETED";
        }
        boolean unfinished = execution.map(JobExecution::isRunning).orElse(false);
        if (held) {
            return unfinished ? "RUNNING" : "QUEUED";
        }
        if (execution.isEmpty()) {
            return "NOT_STARTED";
        }
        return unfinished ? "INTERRUPTED" : "FAILED";
    }

    private static OrderImportResponse.Row toResponse(OrderImportRow row) {
        return new OrderImportResponse.Row(row.getLineNumber(), row.getOutcome().name(), row.getOrderId(),
                row.getErrorCode(), split(row.getErrorFields()), split(row.getWarningCodes()));
    }

    private static List<String> split(String joined) {
        return joined == null ? List.of() : Arrays.asList(joined.split(","));
    }
}
