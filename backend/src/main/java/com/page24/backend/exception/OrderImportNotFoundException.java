package com.page24.backend.exception;

import org.springframework.http.HttpStatus;

public class OrderImportNotFoundException extends BaseAppException {

    public OrderImportNotFoundException(Long importId) {
        super("not_found", "IMPORT_NOT_FOUND", "Order import " + importId + " not found", null, HttpStatus.NOT_FOUND);
    }
}
