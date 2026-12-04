package com.page24.backend.batch;

/**
 * A technical failure that stops the job so that it can be restarted. Spring Batch writes the stack trace of what a
 * step throws into its metadata tables and into the log, and the message of the original exception can quote the row.
 * So this carries the line number and the class name of the original failure, and deliberately no cause.
 */
final class OrderImportStoppedException extends RuntimeException {

    OrderImportStoppedException(int lineNumber, String reason) {
        super("Order import stopped at line " + lineNumber + ": " + reason);
    }
}
