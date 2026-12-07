-- ADR-0023: severity decides which findings become inline comments.

-- A guideline rule's severity, from its "Severity:" line (NULL when the rule has none: it then sets no floor).
ALTER TABLE guideline_chunks ADD COLUMN severity text CHECK (severity IN ('HIGH', 'MEDIUM', 'LOW'));

-- A finding's final severity (the model's, raised to the floor of the rules it cites; NULL for suppressed findings and
-- runs before review-v4) and the raw value the model gave (kept for evaluation: did the model agree with the label?).
ALTER TABLE review_findings ADD COLUMN severity text CHECK (severity IN ('HIGH', 'MEDIUM', 'LOW'));
ALTER TABLE review_findings ADD COLUMN model_severity text NOT NULL DEFAULT '';
