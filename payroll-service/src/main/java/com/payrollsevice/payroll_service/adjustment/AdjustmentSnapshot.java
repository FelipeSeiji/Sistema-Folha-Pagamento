package com.payrollsevice.payroll_service.adjustment;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public record AdjustmentSnapshot(UUID companyId, LocalDate period, int closedRevision, List<Line> lines, Totals totals) {
    public AdjustmentSnapshot { lines = List.copyOf(lines); }

    public record Amounts(BigDecimal totalEarnings, BigDecimal totalDeductions, BigDecimal netPay) {}

    public record Line(UUID contractId, UUID employeeId, String employeeName, String registrationNumber,
                       UUID sourcePayslipId, Amounts original, Amounts before, Amounts after,
                       Amounts difference, BigDecimal payable, BigDecimal recoverable) {}

    public record Totals(BigDecimal earningsDifference, BigDecimal deductionsDifference,
                         BigDecimal netDifference, BigDecimal payable, BigDecimal recoverable) {}
}
