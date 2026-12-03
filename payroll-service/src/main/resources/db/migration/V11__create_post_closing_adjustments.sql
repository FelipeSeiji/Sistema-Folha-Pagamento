CREATE TABLE tb_payroll_adjustment (
    id UUID PRIMARY KEY,
    payroll_id UUID NOT NULL REFERENCES tb_payroll(id),
    sequence_no INTEGER NOT NULL CHECK (sequence_no > 0),
    reason VARCHAR(1000) NOT NULL CHECK (LENGTH(TRIM(reason)) > 0),
    actor VARCHAR(255) NOT NULL CHECK (LENGTH(TRIM(actor)) > 0),
    recorded_at TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    snapshot JSONB NOT NULL,
    CONSTRAINT uk_payroll_adjustment_sequence UNIQUE (payroll_id, sequence_no)
);
-- Adjustments are independent financial records. Closed payrolls and payslips are not rewritten.
