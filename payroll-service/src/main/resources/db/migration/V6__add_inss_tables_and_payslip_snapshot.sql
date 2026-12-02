CREATE TABLE tb_inss_table (
    version VARCHAR(255) PRIMARY KEY,
    effective_from DATE NOT NULL,
    effective_until DATE NOT NULL,
    source VARCHAR(1000) NOT NULL,
    CONSTRAINT ck_inss_table_dates CHECK (effective_until >= effective_from),
    CONSTRAINT uk_inss_table_start UNIQUE (effective_from)
);

CREATE TABLE tb_inss_bracket (
    table_version VARCHAR(255) NOT NULL REFERENCES tb_inss_table(version),
    bracket_order INTEGER NOT NULL,
    upper_limit NUMERIC(19,2) NOT NULL CHECK (upper_limit > 0),
    rate NUMERIC(5,4) NOT NULL CHECK (rate > 0 AND rate <= 1),
    PRIMARY KEY (table_version, bracket_order)
);

INSERT INTO tb_inss_table (version, effective_from, effective_until, source)
VALUES ('MPS_MF_13_2026', DATE '2026-01-01', DATE '2026-12-31',
    'https://www.gov.br/previdencia/pt-br/assuntos/rpps/documentos/PortariaInterministerialMPSMF13de9dejaneirode2026.pdf');
INSERT INTO tb_inss_bracket (table_version, bracket_order, upper_limit, rate) VALUES
    ('MPS_MF_13_2026', 0, 1621.00, 0.075),
    ('MPS_MF_13_2026', 1, 2902.84, 0.09),
    ('MPS_MF_13_2026', 2, 4354.27, 0.12),
    ('MPS_MF_13_2026', 3, 8475.55, 0.14);

-- Null preserves historical and manually entered payslips without inventing tax evidence.
ALTER TABLE tb_payslip ADD COLUMN inss_calculation JSONB;
