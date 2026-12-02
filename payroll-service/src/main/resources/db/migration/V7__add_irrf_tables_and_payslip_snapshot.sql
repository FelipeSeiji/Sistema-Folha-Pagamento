CREATE TABLE tb_irrf_table (
    version VARCHAR(255) PRIMARY KEY,
    effective_from DATE NOT NULL,
    effective_until DATE NOT NULL,
    source VARCHAR(1000) NOT NULL,
    simplified_deduction NUMERIC(19,2) NOT NULL CHECK (simplified_deduction >= 0),
    full_reduction_income_limit NUMERIC(19,2) NOT NULL,
    full_reduction_limit NUMERIC(19,2) NOT NULL,
    partial_reduction_income_limit NUMERIC(19,2) NOT NULL,
    reduction_constant NUMERIC(19,2) NOT NULL,
    reduction_factor NUMERIC(9,6) NOT NULL,
    withholding_waiver_limit NUMERIC(19,2) NOT NULL,
    CONSTRAINT ck_irrf_table_dates CHECK (effective_until >= effective_from),
    CONSTRAINT uk_irrf_table_start UNIQUE (effective_from)
);

CREATE TABLE tb_irrf_bracket (
    table_version VARCHAR(255) NOT NULL REFERENCES tb_irrf_table(version),
    bracket_order INTEGER NOT NULL,
    upper_limit NUMERIC(19,2) CHECK (upper_limit > 0),
    rate NUMERIC(5,4) NOT NULL CHECK (rate >= 0 AND rate <= 1),
    deduction NUMERIC(19,2) NOT NULL CHECK (deduction >= 0),
    PRIMARY KEY (table_version, bracket_order)
);

-- Validated coverage only; future payment periods require an explicitly verified table.
INSERT INTO tb_irrf_table VALUES ('RFB_2026_LAWS_15191_15270', DATE '2026-01-01', DATE '2026-12-31',
    'https://www.gov.br/receitafederal/pt-br/assuntos/meu-imposto-de-renda/tabelas/2026',
    607.20, 5000.00, 312.89, 7350.00, 978.62, 0.133145, 10.00);
INSERT INTO tb_irrf_bracket (table_version, bracket_order, upper_limit, rate, deduction) VALUES
    ('RFB_2026_LAWS_15191_15270', 0, 2428.80, 0, 0),
    ('RFB_2026_LAWS_15191_15270', 1, 2826.65, 0.075, 182.16),
    ('RFB_2026_LAWS_15191_15270', 2, 3751.05, 0.15, 394.16),
    ('RFB_2026_LAWS_15191_15270', 3, 4664.68, 0.225, 675.49),
    ('RFB_2026_LAWS_15191_15270', 4, NULL, 0.275, 908.73);

-- Historical/manual payslips retain null evidence. The identity columns enforce the
-- supported single-payment-per-company/employee/month scope even under concurrency.
ALTER TABLE tb_payslip ADD COLUMN irrf_calculation JSONB;
ALTER TABLE tb_payslip ADD COLUMN irrf_company_id UUID;
ALTER TABLE tb_payslip ADD COLUMN irrf_employee_id UUID;
ALTER TABLE tb_payslip ADD COLUMN irrf_payment_month DATE;
ALTER TABLE tb_payslip ADD CONSTRAINT uk_payslip_irrf_month
    UNIQUE (irrf_company_id, irrf_employee_id, irrf_payment_month);
ALTER TABLE tb_payslip ADD CONSTRAINT ck_payslip_irrf_identity CHECK (
    (irrf_calculation IS NULL AND irrf_company_id IS NULL AND irrf_employee_id IS NULL AND irrf_payment_month IS NULL)
    OR (irrf_calculation IS NOT NULL AND irrf_company_id IS NOT NULL AND irrf_employee_id IS NOT NULL
        AND irrf_payment_month IS NOT NULL AND EXTRACT(DAY FROM irrf_payment_month) = 1)
);
