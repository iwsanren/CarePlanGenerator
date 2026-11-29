package com.page24.backend.exception;

import org.springframework.http.HttpStatus;

/** Thrown when a care plan has no version with the requested number. */
public class CarePlanVersionNotFoundException extends BaseAppException {

    public CarePlanVersionNotFoundException() {
        super("error", "CAREPLAN_VERSION_NOT_FOUND", "Care plan version not found", null, HttpStatus.NOT_FOUND);
    }
}
