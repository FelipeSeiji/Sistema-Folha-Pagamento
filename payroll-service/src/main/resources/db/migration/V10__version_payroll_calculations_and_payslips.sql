ALTER TABLE tb_payroll ADD COLUMN calculation_revision INTEGER NOT NULL DEFAULT 0;
ALTER TABLE tb_payroll ADD CONSTRAINT ck_payroll_calculation_revision CHECK (calculation_revision >= 0);
UPDATE tb_payroll SET calculation_revision = 1 WHERE status IN ('CALCULATED', 'CLOSED');

-- Copy existing inputs verbatim as revision 1. Unknown historical actors stay null.
CREATE TABLE tb_payroll_calculation_revision (
    payroll_id UUID NOT NULL REFERENCES tb_payroll(id),
    revision INTEGER NOT NULL CHECK (revision > 0),
    reason VARCHAR(1000),
    actor VARCHAR(255),
    snapshot JSONB NOT NULL,
    PRIMARY KEY (payroll_id, revision),
    CONSTRAINT ck_calculation_revision_reason CHECK (
        (revision = 1 AND reason IS NULL)
        OR (revision > 1 AND reason IS NOT NULL AND LENGTH(TRIM(reason)) > 0)
    )
);
INSERT INTO tb_payroll_calculation_revision (payroll_id, revision, reason, actor, snapshot)
    SELECT payroll_id, 1, NULL, NULL, snapshot FROM tb_payroll_calculation;
DROP TABLE tb_payroll_calculation;
ALTER TABLE tb_payroll_calculation_revision RENAME TO tb_payroll_calculation;

ALTER TABLE tb_payslip ADD COLUMN revision INTEGER NOT NULL DEFAULT 1 CHECK (revision > 0);
-- TRUE identifies the current revision. NULL releases unique keys for historical rows.
ALTER TABLE tb_payslip ADD COLUMN is_current BOOLEAN DEFAULT TRUE;
ALTER TABLE tb_payslip ADD CONSTRAINT ck_payslip_current_marker CHECK (is_current IS NULL OR is_current = TRUE);
ALTER TABLE tb_payslip DROP CONSTRAINT uk_payslip_payroll_contract;
ALTER TABLE tb_payslip DROP CONSTRAINT uk_payslip_irrf_month;
ALTER TABLE tb_payslip ADD CONSTRAINT uk_payslip_payroll_contract_revision UNIQUE (payroll_id, contract_id, revision);
ALTER TABLE tb_payslip ADD CONSTRAINT uk_payslip_current_contract UNIQUE (payroll_id, contract_id, is_current);
ALTER TABLE tb_payslip ADD CONSTRAINT uk_payslip_irrf_month
    UNIQUE (irrf_company_id, irrf_employee_id, irrf_payment_month, is_current);
