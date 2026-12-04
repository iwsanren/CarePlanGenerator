package com.page24.backend.batch;

import com.page24.backend.entity.OrderImport;
import com.page24.backend.exception.BaseAppException;
import com.page24.backend.repository.OrderImportRepository;
import com.page24.backend.repository.OrderImportRowRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.util.unit.DataSize;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The cases a running application cannot easily be brought into; the rest is in OrderImportPostgresTest. */
class OrderImportServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-04T10:00:00Z");

    private final OrderImportRepository imports = mock(OrderImportRepository.class);
    private final OrderImportLauncher launcher = mock(OrderImportLauncher.class);
    private final OrderImportService service = new OrderImportService(imports,
            mock(OrderImportRowRepository.class), launcher,
            new OrderImportProperties(DataSize.ofKilobytes(256), 50, Duration.ofHours(24)),
            Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    @DisplayName("an upload that cannot be read is refused")
    void refusesUnreadableUploads() throws IOException {
        MultipartFile file = mock(MultipartFile.class);
        when(file.getSize()).thenReturn(10L);
        when(file.getBytes()).thenThrow(new IOException("disk"));

        assertThatThrownBy(() -> service.submit(file))
                .satisfies(failure -> assertThat(codeOf(failure)).isEqualTo("IMPORT_FILE_UNREADABLE"));
    }

    @ParameterizedTest
    @EnumSource(value = BatchStatus.class, names = {"UNKNOWN", "ABANDONED"})
    @DisplayName("an execution Batch will not restart is refused, and the reservation is given back")
    void refusesStatesBatchCannotRestart(BatchStatus status) {
        stored(NOW, new byte[] {1});
        JobExecution execution = mock(JobExecution.class);
        when(execution.getStatus()).thenReturn(status);
        when(launcher.lastExecution(5)).thenReturn(Optional.of(execution));

        assertThatThrownBy(() -> service.restart(5L))
                .satisfies(failure -> assertThat(codeOf(failure)).isEqualTo("IMPORT_NOT_RESTARTABLE"));

        verify(launcher).release(5);
        verify(launcher, never()).launch(anyLong());
    }

    @Test
    @DisplayName("if the run cannot be queued, the failure comes back and the launcher keeps no reservation of ours")
    void passesOnAFailureToQueue() {
        stored(NOW, new byte[] {1});
        doThrow(new IllegalStateException("shut down")).when(launcher).launch(5);

        assertThatThrownBy(() -> service.restart(5L)).isInstanceOf(IllegalStateException.class);

        // launch() releases by itself: releasing again here could drop a reservation made by someone else since
        verify(launcher, never()).release(5);
    }

    private void stored(Instant createdAt, byte[] content) {
        OrderImport stored = OrderImport.received("pharm", 1, content, createdAt);
        when(imports.findById(5L)).thenReturn(Optional.of(stored));
        when(launcher.reserve(5)).thenReturn(true);
    }

    private static String codeOf(Throwable failure) {
        return ((BaseAppException) failure).getCode();
    }
}
