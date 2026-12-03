CREATE TABLE tb_payroll_adjustment_settlement (
    id UUID PRIMARY KEY,
    adjustment_id UUID NOT NULL REFERENCES tb_payroll_adjustment(id),
    request_id UUID NOT NULL,
    contract_id UUID NOT NULL,
    direction VARCHAR(20) NOT NULL CHECK (direction IN ('PAYABLE', 'RECOVERABLE')),
    amount NUMERIC(19,2) NOT NULL CHECK (amount > 0),
    settled_on DATE NOT NULL,
    reference_code VARCHAR(255) NOT NULL CHECK (LENGTH(TRIM(reference_code)) > 0),
    actor VARCHAR(255) NOT NULL CHECK (LENGTH(TRIM(actor)) > 0),
    recorded_at TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    CONSTRAINT uk_adjustment_settlement_request UNIQUE (adjustment_id, request_id)
);
CREATE INDEX ix_adjustment_settlement_history ON tb_payroll_adjustment_settlement (adjustment_id, recorded_at, id);
