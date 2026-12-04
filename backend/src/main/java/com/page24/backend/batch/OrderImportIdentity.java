package com.page24.backend.batch;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.function.Supplier;

/**
 * The job thread has no signed-in user, but order creation is protected by role and records who did it. A run is done
 * in the name of the pharmacist who started it (upload or restart): only a pharmacist can do either, so that is the
 * one role set here. It is what they were when they started the run; a role withdrawn during the run is not seen.
 */
final class OrderImportIdentity {

    private static final String ROLE = "ROLE_PHARMACIST";

    private OrderImportIdentity() {
    }

    static <T> T runAs(String subject, Supplier<T> work) {
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                subject, null, List.of(new SimpleGrantedAuthority(ROLE))));
        SecurityContextHolder.setContext(context);
        try {
            return work.get();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
