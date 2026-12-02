package com.page24.backend.dto;

/**
 * Body of a return.
 *
 * @param reason why the version is returned; required, at most 1000 characters. It can contain patient data, so it is
 *               never logged, audited or repeated in an error.
 */
public record ReturnVersionRequest(String reason) {

    /** Leaves the reason out of every log line. */
    @Override
    public String toString() {
        return "ReturnVersionRequest[]";
    }
}
