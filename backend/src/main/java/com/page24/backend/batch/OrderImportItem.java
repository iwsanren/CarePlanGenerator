package com.page24.backend.batch;

/** What the step passes from the reader to the writer. toString leaves the row's values out. */
record OrderImportItem(long importId, String runBySubject, OrderImportCsv.Row row) {

    @Override
    public String toString() {
        return "OrderImportItem[import " + importId + ", line " + row.lineNumber() + "]";
    }
}
