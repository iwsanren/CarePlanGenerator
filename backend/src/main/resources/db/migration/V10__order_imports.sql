-- Bulk order import from CSV (package batch). The Spring Batch metadata stays in the V2 tables.
--
-- order_imports: one row per accepted file. file_content is the file itself and therefore patient data. It is cleared
-- when the job completes, and after the retention period for every import the running application is not holding.
-- The file name is deliberately not stored: it can contain a patient name.
CREATE TABLE IF NOT EXISTS order_imports (
    id                   BIGSERIAL PRIMARY KEY,
    submitted_by_subject VARCHAR(255)             NOT NULL,
    run_by_subject       VARCHAR(255)             NOT NULL,  -- who started the current or latest run
    created_at           TIMESTAMP WITH TIME ZONE NOT NULL,
    total_rows           INTEGER                  NOT NULL,
    file_content         BYTEA,
    file_deleted_at      TIMESTAMP WITH TIME ZONE,
    stopped_at_line      INTEGER,                             -- set when a technical error stopped the latest run
    stopped_reason       VARCHAR(100)                         -- an exception class name, never a message
);

-- One result per data row, holding no value from the file: the line number, codes and field names only.
-- A row of a created order is inserted in the same transaction as the order. Together with the unique constraint this
-- is what keeps a restart from creating an order twice.
-- order_id has no foreign key on purpose: deleting a patient deletes their orders, the import result stays.
CREATE TABLE IF NOT EXISTS order_import_rows (
    id            BIGSERIAL PRIMARY KEY,
    import_id     BIGINT                   NOT NULL,
    line_number   INTEGER                  NOT NULL,
    outcome       VARCHAR(16)              NOT NULL
                  CONSTRAINT ck_order_import_rows_outcome CHECK (outcome IN ('CREATED', 'FAILED')),
    order_id      BIGINT,
    error_code    VARCHAR(64),
    error_fields  VARCHAR(1000),
    warning_codes VARCHAR(500),
    created_at    TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uk_order_import_rows_line UNIQUE (import_id, line_number),
    CONSTRAINT fk_order_import_rows_import FOREIGN KEY (import_id) REFERENCES order_imports (id) ON DELETE CASCADE
);
