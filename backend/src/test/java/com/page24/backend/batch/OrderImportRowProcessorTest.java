package com.page24.backend.batch;

import com.page24.backend.dto.OrderResponse;
import com.page24.backend.dto.Warning;
import com.page24.backend.entity.OrderImportRow;
import com.page24.backend.exception.BaseAppException;
import com.page24.backend.exception.WarningException;
import com.page24.backend.intake.IntakeParseException;
import com.page24.backend.repository.OrderImportRepository;
import com.page24.backend.repository.OrderImportRowRepository;
import com.page24.backend.security.Actor;
import com.page24.backend.service.IntakeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OrderImportRowProcessorTest {

    private final IntakeService intake = mock(IntakeService.class);
    private final OrderImportRepository imports = mock(OrderImportRepository.class);
    private final OrderImportRowRepository rows = mock(OrderImportRowRepository.class);
    private final List<String> events = new ArrayList<>();
    private OrderImportRowProcessor processor;

    @BeforeEach
    void setUp() {
        PlatformTransactionManager transactions = new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                events.add("begin:" + definition.getPropagationBehavior());
                return new SimpleTransactionStatus(true);
            }

            @Override
            public void commit(TransactionStatus status) {
                events.add("commit");
            }

            @Override
            public void rollback(TransactionStatus status) {
                events.add("rollback");
            }
        };
        when(rows.saveAndFlush(any())).thenAnswer(call -> {
            OrderImportRow row = call.getArgument(0);
            events.add("save:" + row.getOutcome());
            return row;
        });
        processor = new OrderImportRowProcessor(intake, imports, rows,
                Clock.fixed(Instant.parse("2026-12-04T10:00:00Z"), ZoneOffset.UTC), transactions);
    }

    @Test
    @DisplayName("the order is created as the pharmacist who started the run; the thread is signed out afterwards")
    void createsAsTheStarterOfTheRun() {
        List<String> seen = new ArrayList<>();
        when(intake.createFromHospitalDRow(any(), any())).thenAnswer(call -> {
            var authentication = SecurityContextHolder.getContext().getAuthentication();
            seen.add(Actor.subject() + " " + authentication.getAuthorities().iterator().next().getAuthority());
            return response(7L, List.of(new Warning("PATIENT_SIMILAR_NAME", "similar", false)));
        });

        processor.process(1, "pharm-1", row(true));

        assertThat(seen).containsExactly("pharm-1 ROLE_PHARMACIST");
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        OrderImportRow saved = savedRow();
        assertThat(saved.getOutcome()).isEqualTo(OrderImportRow.Outcome.CREATED);
        assertThat(saved.getOrderId()).isEqualTo(7L);
        assertThat(saved.getWarningCodes()).isEqualTo("PATIENT_SIMILAR_NAME");
        // order and result share one new transaction
        assertThat(events).containsExactly(
                "begin:" + TransactionDefinition.PROPAGATION_REQUIRES_NEW, "save:CREATED", "commit");
    }

    @Test
    @DisplayName("a row that has a result is not processed again")
    void skipsFinishedRows() {
        when(rows.existsByImportIdAndLineNumber(1L, 2)).thenReturn(true);

        processor.process(1, "pharm-1", row(true));

        verifyNoInteractions(intake);
        assertThat(events).isEmpty();
    }

    @Test
    @DisplayName("a refused row: the order transaction is rolled back first, then the result is written in another one")
    void writesTheFailureAfterTheRollback() {
        when(intake.createFromHospitalDRow(any(), any())).thenThrow(new WarningException("CONFIRMATION_REQUIRED",
                "confirm", Map.of("warnings", List.of(new Warning("ORDER_CROSS_DAY_DUPLICATE", "x", true)))));

        processor.process(1, "pharm-1", row(true));

        String begin = "begin:" + TransactionDefinition.PROPAGATION_REQUIRES_NEW;
        assertThat(events).containsExactly(begin, "rollback", begin, "save:FAILED", "commit");
        assertThat(savedRow().getErrorCode()).isEqualTo("CONFIRMATION_REQUIRED");
        assertThat(savedRow().getWarningCodes()).isEqualTo("ORDER_CROSS_DAY_DUPLICATE");
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    @DisplayName("a database refusal and a bad date are results of the row, with a code and at most a field name")
    void classifiesRefusals() {
        assertThat(OrderImportRowFailure.from(new DataIntegrityViolationException("value Zyxquill")))
                .contains(OrderImportRowFailure.of("ROW_REJECTED_BY_DATABASE"));
        assertThat(OrderImportRowFailure.from(new IntakeParseException("INVALID_DATE_OF_BIRTH", "bad",
                Map.of("field", "pt_dob_yyyymmdd"))))
                .get().extracting(OrderImportRowFailure::fields).isEqualTo(List.of("pt_dob_yyyymmdd"));
        assertThat(OrderImportRowFailure.from(new IntakeParseException("X", "bad", Map.of("other", "y"))))
                .get().extracting(OrderImportRowFailure::fields).isEqualTo(List.of());
        assertThat(OrderImportRowFailure.from(new WarningException("CONFIRMATION_REQUIRED", "x", Map.of())))
                .get().extracting(OrderImportRowFailure::warningCodes).isEqualTo(List.of());
        // a server-side application error and any other exception are not about the row
        assertThat(OrderImportRowFailure.from(new ServerSide())).isEmpty();
        assertThat(OrderImportRowFailure.from(new IllegalStateException())).isEmpty();
    }

    @Test
    @DisplayName("a row with another column count fails without reaching the intake")
    void refusesAnotherColumnCount() {
        processor.process(1, "pharm-1", row(false));

        verifyNoInteractions(intake);
        assertThat(savedRow().getErrorCode()).isEqualTo("ROW_COLUMN_COUNT");
    }

    @Test
    @DisplayName("a technical failure stops the job with line and class name only: no message, no cause, no result")
    void stopsOnTechnicalFailures() {
        when(intake.createFromHospitalDRow(any(), any())).thenThrow(new IllegalStateException("patient Zyxquill"));

        assertThatThrownBy(() -> processor.process(1, "pharm-1", row(true)))
                .isInstanceOf(OrderImportStoppedException.class)
                .hasMessage("Order import stopped at line 2: IllegalStateException")
                .hasNoCause();

        verify(rows, never()).saveAndFlush(any());
        verify(imports).markStopped(1L, 2, "IllegalStateException");
    }

    @Test
    @DisplayName("the job still stops cleanly when even recording the line fails (database gone)")
    void stopsWhenTheLineCannotBeRecorded() {
        when(rows.existsByImportIdAndLineNumber(anyLong(), anyInt())).thenThrow(new IllegalStateException("down"));
        doThrow(new IllegalStateException("down")).when(imports).markStopped(anyLong(), anyInt(), any());

        assertThatThrownBy(() -> processor.process(1, "pharm-1", row(true)))
                .isInstanceOf(OrderImportStoppedException.class)
                .hasNoCause();
    }

    @Test
    @DisplayName("a failure after the commit leaves the committed result alone and the row counts as done")
    void keepsACommittedRow() {
        when(rows.existsByImportIdAndLineNumber(1L, 2)).thenReturn(false, true);
        when(intake.createFromHospitalDRow(any(), any())).thenThrow(new IllegalStateException("after commit"));

        processor.process(1, "pharm-1", row(true));

        verify(rows, never()).saveAndFlush(any());
        verify(imports, never()).markStopped(anyLong(), anyInt(), any());
    }

    private OrderImportRow savedRow() {
        ArgumentCaptor<OrderImportRow> saved = ArgumentCaptor.forClass(OrderImportRow.class);
        verify(rows, org.mockito.Mockito.atLeastOnce()).saveAndFlush(saved.capture());
        return saved.getValue();
    }

    private static OrderImportCsv.Row row(boolean columnCountMatches) {
        return new OrderImportCsv.Row(2, Map.of(), columnCountMatches);
    }

    private static OrderResponse response(Long id, List<Warning> warnings) {
        OrderResponse response = new OrderResponse();
        response.setId(id);
        response.setWarnings(warnings);
        return response;
    }

    private static final class ServerSide extends BaseAppException {
        private ServerSide() {
            super("error", "BROKEN", "broken", null, HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }
}
