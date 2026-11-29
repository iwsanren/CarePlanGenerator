-- One row for every content a care plan has had: each successful generation and each upload. The contents are patient
-- data. Rows are only inserted, and go away with their care plan (ON DELETE CASCADE).
CREATE TABLE IF NOT EXISTS care_plan_versions (
    id                 BIGSERIAL PRIMARY KEY,
    care_plan_id       BIGINT                   NOT NULL,
    version_no         INTEGER                  NOT NULL,           -- 1, 2, 3, ... within one care plan
    source             VARCHAR(20)              NOT NULL
                       CONSTRAINT ck_care_plan_versions_source CHECK (source IN ('GENERATED', 'UPLOADED')),
    content            TEXT                     NOT NULL,
    created_by_subject VARCHAR(255)             NOT NULL,           -- 'system' for generated content
    created_at         TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(),
    CONSTRAINT uk_care_plan_versions_number UNIQUE (care_plan_id, version_no)
);

-- Flyway runs before Hibernate. On an empty database care_plans does not exist yet: there is nothing to reference or
-- to copy, and Hibernate adds the same foreign key (same name, same delete rule) from the CarePlanVersion entity after
-- it has created care_plans. On an existing database the key is added and the current contents become version 1.
DO $$
BEGIN
    IF to_regclass('care_plans') IS NULL THEN
        RETURN;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint
                    WHERE conname = 'fk_care_plan_versions_care_plan'
                      AND conrelid = 'care_plan_versions'::regclass) THEN
        ALTER TABLE care_plan_versions
            ADD CONSTRAINT fk_care_plan_versions_care_plan
            FOREIGN KEY (care_plan_id) REFERENCES care_plans (id) ON DELETE CASCADE;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                    WHERE table_schema = current_schema()
                      AND table_name = 'care_plans' AND column_name = 'content') THEN
        RETURN;
    END IF;

    -- Columns that Hibernate (not Flyway) adds, such as is_uploaded, may be missing on an old database. Reading them
    -- through to_jsonb gives NULL for a missing column instead of an error.
    -- Who: the uploader is the last user who changed the order; 'legacy' (the default of V1) if that is unknown.
    -- When: the best time the row has; the time of this migration if it has none.
    INSERT INTO care_plan_versions (care_plan_id, version_no, source, content, created_by_subject, created_at)
    SELECT c.id,
           1,
           CASE WHEN j.doc ->> 'is_uploaded' = 'true' THEN 'UPLOADED' ELSE 'GENERATED' END,
           c.content,
           CASE WHEN j.doc ->> 'is_uploaded' = 'true'
                THEN COALESCE(to_jsonb(o) ->> 'updated_by_subject', 'legacy')
                ELSE 'system'
           END,
           COALESCE((j.doc ->> 'finished_at')::timestamp,
                    (j.doc ->> 'updated_at')::timestamp,
                    (j.doc ->> 'created_at')::timestamp,
                    now())
      FROM care_plans c
     CROSS JOIN LATERAL (SELECT to_jsonb(c) AS doc) j
      LEFT JOIN orders o ON o.id = c.order_id
     WHERE c.content IS NOT NULL
       AND NOT EXISTS (SELECT 1 FROM care_plan_versions v WHERE v.care_plan_id = c.id);
END $$;
