package com.payrollsevice.payroll_service.irrf;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record IrrfCalculation(String tableVersion, LocalDate effectiveFrom, LocalDate effectiveUntil,
                              String source, String roundingRule, LocalDate paymentDate,
                              BigDecimal taxableIncome, BigDecimal inssDeduction, DeductionMethod deductionMethod,
                              BigDecimal appliedDeduction, BigDecimal calculationBase,
                              BigDecimal unroundedTax, BigDecimal unroundedReduction,
                              BigDecimal taxBeforeReduction, BigDecimal reduction, BigDecimal taxAfterReduction,
                              BigDecimal waivedAmount, BigDecimal amount, IrrfTable.Parameters parameters,
                              List<IrrfTable.Bracket> brackets) {
    public IrrfCalculation {
        brackets = List.copyOf(brackets);
    }

    public enum DeductionMethod { LEGAL_INSS, SIMPLIFIED }
}
