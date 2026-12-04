package com.page24.backend.batch;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;

import java.time.Duration;
import java.time.Instant;

/** The limits of an upload and how long an uploaded file may be kept (careplan.import.*). */
@Component
@Profile("!lambda")
class OrderImportProperties {

    private final DataSize maxFileSize;
    private final int maxRows;
    private final Duration fileRetention;

    OrderImportProperties(@Value("${careplan.import.max-file-size:256KB}") DataSize maxFileSize,
                          @Value("${careplan.import.max-rows:50}") int maxRows,
                          @Value("${careplan.import.file-retention:24h}") Duration fileRetention) {
        this.maxFileSize = maxFileSize;
        this.maxRows = maxRows;
        this.fileRetention = fileRetention;
    }

    DataSize maxFileSize() {
        return maxFileSize;
    }

    int maxRows() {
        return maxRows;
    }

    /** Files uploaded before this moment are past their retention period. */
    Instant fileCutoff(Instant now) {
        return now.minus(fileRetention);
    }
}
