CREATE TABLE tb_fgts_rule (
    version VARCHAR(255) PRIMARY KEY,
    effective_from DATE NOT NULL,
    effective_until DATE NOT NULL,
    source VARCHAR(1000) NOT NULL,
    category VARCHAR(50) NOT NULL,
    rate NUMERIC(5,4) NOT NULL CHECK (rate > 0 AND rate <= 1),
    CONSTRAINT ck_fgts_rule_dates CHECK (effective_until >= effective_from),
    CONSTRAINT uk_fgts_rule_category_start UNIQUE (category, effective_from)
);

-- Explicitly verified coverage, not the statutory expiry date of the 8% rate.
INSERT INTO tb_fgts_rule (version, effective_from, effective_until, source, category, rate)
VALUES ('FGTS_CLT_2026_LAW_8036_ART_15', DATE '2026-01-01', DATE '2026-12-31',
    'https://www.planalto.gov.br/ccivil_03/leis/l8036consol.htm#art15', 'REGULAR_CLT_EMPLOYEE', 0.08);

-- Historical and manual payslips have no retroactively fabricated FGTS evidence.
ALTER TABLE tb_payslip ADD COLUMN fgts_calculation JSONB;
