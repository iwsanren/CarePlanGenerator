package com.page24.backend.batch;

import com.page24.backend.dto.OrderResponse;
import com.page24.backend.dto.Warning;
import com.page24.backend.entity.OrderImportRow;
import com.page24.backend.repository.OrderImportRepository;
import com.page24.backend.repository.OrderImportRowRepository;
import com.page24.backend.service.IntakeService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.List;
import java.util.Objects;

/**
 * Creates the order of one row through the same path as the intake endpoints, and writes the result of the row.
 *
 * <ul>
 *   <li>A created order and its result row are committed in one transaction (with the care plan and the audit event),
 *       so a restart can tell for certain whether a row is done.</li>
 *   <li>A refused row gets its result in a new transaction, after the one of the order has been rolled back: the
 *       refused transaction cannot write anything any more.</li>
 *   <li>Any other failure leaves the row without a result and stops the job.</li>
 * </ul>
 */
@Slf4j
@Component
@Profile("!lambda")
class OrderImportRowProcessor {

    private final IntakeService intakeService;
    private final OrderImportRepository imports;
    private final OrderImportRowRepository rows;
    private final Clock clock;
    private final TransactionTemplate ownTransaction;

    OrderImportRowProcessor(IntakeService intakeService, OrderImportRepository imports, OrderImportRowRepository rows,
                            Clock clock, PlatformTransactionManager transactionManager) {
        this.intakeService = intakeService;
        this.imports = imports;
        this.rows = rows;
        this.clock = clock;
        this.ownTransaction = new TransactionTemplate(transactionManager);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    void process(long importId, String runBySubject, OrderImportCsv.Row row) {
        try {
            processOnce(importId, runBySubject, row);
        } catch (RuntimeException e) {
            throw stopped(importId, row.lineNumber(), e);
        }
    }

    private void processOnce(long importId, String runBySubject, OrderImportCsv.Row row) {
        if (hasResult(importId, row)) {
            return;
        }
        if (!row.columnCountMatches()) {
            writeFailure(importId, row, OrderImportRowFailure.of(OrderImportRowFailure.COLUMN_COUNT));
            return;
        }
        try {
            OrderImportIdentity.runAs(runBySubject, () -> createOrder(importId, row));
        } catch (RuntimeException e) {
            // The transaction of the order is over by now. If the row has a result, the order was committed and only
            // something after the commit failed.
            if (!hasResult(importId, row)) {
                writeFailure(importId, row, OrderImportRowFailure.from(e).orElseThrow(() -> e));
            }
        }
    }

    private boolean hasResult(long importId, OrderImportCsv.Row row) {
        return rows.existsByImportIdAndLineNumber(importId, row.lineNumber());
    }

    private OrderImportRow createOrder(long importId, OrderImportCsv.Row row) {
        return ownTransaction.execute(status -> {
            OrderResponse order = intakeService.createFromHospitalDRow(row.values(), row.allergies());
            List<String> warnings = Objects.requireNonNullElse(order.getWarnings(), List.<Warning>of()).stream()
                    .map(Warning::code)
                    .toList();
            return rows.saveAndFlush(OrderImportRow.created(
                    importId, row.lineNumber(), order.getId(), warnings, clock.instant()));
        });
    }

    private void writeFailure(long importId, OrderImportCsv.Row row, OrderImportRowFailure failure) {
        ownTransaction.executeWithoutResult(status -> rows.saveAndFlush(OrderImportRow.failed(
                importId, row.lineNumber(), failure.code(), failure.fields(), failure.warningCodes(),
                clock.instant())));
    }

    /** Only class names go on: the message of a technical failure can quote the row. */
    private OrderImportStoppedException stopped(long importId, int lineNumber, RuntimeException failure) {
        String reason = failure.getClass().getSimpleName();
        log.error("Order import {} stopped at line {}: {}", importId, lineNumber, reason);
        try {
            imports.markStopped(importId, lineNumber, reason);
        } catch (RuntimeException e) {
            log.warn("Order import {}: could not record where it stopped: {}", importId, e.getClass().getSimpleName());
        }
        return new OrderImportStoppedException(lineNumber, reason);
    }
}
