package com.page24.backend.dto;

import com.page24.backend.security.AuditTarget;

/** The answer to an upload or a restart: the import runs in the background. */
public record OrderImportAccepted(Long importId) implements AuditTarget {

    @Override
    public Long auditTargetId() {
        return importId;
    }
}
