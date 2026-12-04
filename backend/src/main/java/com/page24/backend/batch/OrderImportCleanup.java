package com.page24.backend.batch;

import com.page24.backend.repository.OrderImportRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;

/**
 * Deletes uploaded files past their retention period, whatever state the import is in: failed, never started, or left
 * as running by a process that died. Only imports this process holds (queued or running) are left alone. Runs at
 * start-up and then at a fixed delay, so a file is gone at most one delay after its period, if the application runs.
 */
@Slf4j
@Component
@Profile("!lambda")
class OrderImportCleanup {

    private final OrderImportRepository imports;
    private final OrderImportLauncher launcher;
    private final OrderImportProperties properties;
    private final Clock clock;

    OrderImportCleanup(OrderImportRepository imports, OrderImportLauncher launcher, OrderImportProperties properties,
                       Clock clock) {
        this.imports = imports;
        this.launcher = launcher;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${careplan.import.cleanup-interval:10m}")
    void deleteExpiredFiles() {
        Instant now = clock.instant();
        int deleted = imports.findIdsWithFileCreatedBefore(properties.fileCutoff(now)).stream()
                .filter(importId -> !launcher.holds(importId))
                .mapToInt(importId -> imports.clearFile(importId, now))
                .sum();
        if (deleted > 0) {
            log.info("Deleted {} uploaded order import file(s) past the retention period", deleted);
        }
    }
}
