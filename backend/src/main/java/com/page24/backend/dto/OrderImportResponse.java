package com.page24.backend.dto;

import java.time.Instant;
import java.util.List;

/**
 * The state of an import and the result of every row handled so far. Contains no value from the file.
 * status is QUEUED, RUNNING, COMPLETED, FAILED, INTERRUPTED (the process died during a run) or NOT_STARTED.
 */
public record OrderImportResponse(
        Long importId,
        String status,
        Instant createdAt,
        int totalRows,
        int createdCount,
        int failedCount,
        int pendingCount,
        boolean fileAvailable,
        Integer stoppedAtLine,
        String stoppedReason,
        List<Row> rows) {

    public record Row(int lineNumber, String outcome, Long orderId, String errorCode, List<String> errorFields,
                      List<String> warningCodes) {
    }
}
