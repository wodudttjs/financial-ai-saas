ALTER TABLE extracted_fields ADD COLUMN normalized_value TEXT;

ALTER TABLE validation_results ADD COLUMN score_impact INTEGER NOT NULL DEFAULT 0;
