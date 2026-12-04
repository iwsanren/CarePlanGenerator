package com.page24.backend.security;

/** A result of an audited method that names what was acted on. */
public interface AuditTarget {
    Long auditTargetId();
}
