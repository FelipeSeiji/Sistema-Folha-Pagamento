CREATE TABLE tb_payroll_calculation (
    payroll_id UUID PRIMARY KEY REFERENCES tb_payroll(id),
    snapshot JSONB NOT NULL
);
-- Existing calculated/closed payrolls have no fabricated historical inputs.
