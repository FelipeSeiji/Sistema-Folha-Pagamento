package com.payrollsevice.payroll_service.inss;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record InssCalculation(String tableVersion, LocalDate effectiveFrom, LocalDate effectiveUntil,
                              String source, String roundingRule, BigDecimal remunerationBase,
                              BigDecimal contributionBase, BigDecimal amount, List<InssTable.Bracket> brackets) {
    public InssCalculation {
        brackets = List.copyOf(brackets);
    }
}
