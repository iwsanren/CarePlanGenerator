-- The result of the rule checks (sections, allergies) that ran when a version was written. Versions written before
-- this migration keep NULL in all three columns: they were never checked, and are reported as "not checked", never
-- as "nothing found". There is deliberately no CHECK constraint on the statuses: a result that the database refuses
-- must never be the reason a care plan cannot be saved. rule_check is JSON and is patient data (it holds the allergy
-- text the check ran against), like the content of the version.
ALTER TABLE IF EXISTS care_plan_versions ADD COLUMN IF NOT EXISTS section_status VARCHAR(30);
ALTER TABLE IF EXISTS care_plan_versions ADD COLUMN IF NOT EXISTS allergy_status VARCHAR(30);
ALTER TABLE IF EXISTS care_plan_versions ADD COLUMN IF NOT EXISTS rule_check TEXT;
