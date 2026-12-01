-- Allergies entered with an order of an existing patient that were not written to the patient record, because they
-- differ from it or the patient's identity was not confirmed. Kept so that they are not lost; the care plan prompt
-- reads them together with the record. On an empty database there is no orders table yet and Hibernate creates the
-- column from the entity.
ALTER TABLE IF EXISTS orders ADD COLUMN IF NOT EXISTS reported_allergies TEXT;
