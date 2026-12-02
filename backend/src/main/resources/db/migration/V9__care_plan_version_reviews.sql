-- A pharmacist's decision on a care plan version: approved, or returned with a reason. Rows are only inserted, never
-- changed: the state of a version is its latest row, no row means "not reviewed yet". A version can be approved and
-- later returned (the way back), so one version can have several rows. Rows go away with their version (ON DELETE
-- CASCADE), and so with the patient.
-- reason is free text and may contain patient data: it is kept only here, and is never written to the audit events or
-- the application log. checks_acknowledged records that the reviewer ticked "I have seen the checks above"; it is
-- only filled for approvals.
CREATE TABLE IF NOT EXISTS care_plan_version_reviews (
    id                   BIGSERIAL PRIMARY KEY,
    care_plan_version_id BIGINT                   NOT NULL,
    decision             VARCHAR(20)              NOT NULL
                         CONSTRAINT ck_care_plan_version_reviews_decision CHECK (decision IN ('APPROVED', 'RETURNED')),
    reviewer_subject     VARCHAR(255)             NOT NULL,
    decided_at           TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(),
    reason               TEXT,
    checks_acknowledged  BOOLEAN,
    -- a return without a reason is refused by the database too
    CONSTRAINT ck_care_plan_version_reviews_reason
        CHECK (decision <> 'RETURNED' OR (reason IS NOT NULL AND length(btrim(reason)) > 0)),
    CONSTRAINT fk_care_plan_version_reviews_version
        FOREIGN KEY (care_plan_version_id) REFERENCES care_plan_versions (id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS ix_care_plan_version_reviews_version
    ON care_plan_version_reviews (care_plan_version_id, id);
