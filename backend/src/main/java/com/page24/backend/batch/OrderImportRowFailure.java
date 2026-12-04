package com.page24.backend.batch;

import com.page24.backend.dto.Warning;
import com.page24.backend.exception.BaseAppException;
import jakarta.validation.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * What is kept about a row that was refused: codes and field names, never a message or a value.
 */
record OrderImportRowFailure(String code, List<String> fields, List<String> warningCodes) {

    static final String COLUMN_COUNT = "ROW_COLUMN_COUNT";
    static final String VALIDATION_FAILED = "VALIDATION_FAILED";
    static final String REJECTED_BY_DATABASE = "ROW_REJECTED_BY_DATABASE";

    static OrderImportRowFailure of(String code) {
        return new OrderImportRowFailure(code, List.of(), List.of());
    }

    /**
     * The failure of this row, or empty when the exception is not about the row (database or queue unavailable, a
     * programming error): then the job stops and the row stays without a result.
     */
    static Optional<OrderImportRowFailure> from(RuntimeException failure) {
        if (failure instanceof BaseAppException refused && !refused.getHttpStatus().is5xxServerError()) {
            return Optional.of(new OrderImportRowFailure(refused.getCode(), fieldOf(refused.getDetail()),
                    warningsOf(refused.getDetail())));
        }
        if (failure instanceof ConstraintViolationException invalid) {
            List<String> fields = invalid.getConstraintViolations().stream()
                    .map(violation -> violation.getPropertyPath().toString())
                    .distinct()
                    .sorted()
                    .toList();
            return Optional.of(new OrderImportRowFailure(VALIDATION_FAILED, fields, List.of()));
        }
        // the database refuses this row's values, for example a text longer than its column
        if (failure instanceof DataIntegrityViolationException) {
            return Optional.of(of(REJECTED_BY_DATABASE));
        }
        return Optional.empty();
    }

    private static List<String> fieldOf(Object detail) {
        return detail instanceof Map<?, ?> map && map.get("field") instanceof String field ? List.of(field) : List.of();
    }

    private static List<String> warningsOf(Object detail) {
        if (detail instanceof Map<?, ?> map && map.get("warnings") instanceof List<?> warnings) {
            return warnings.stream()
                    .filter(Warning.class::isInstance)
                    .map(warning -> ((Warning) warning).code())
                    .toList();
        }
        return List.of();
    }
}
