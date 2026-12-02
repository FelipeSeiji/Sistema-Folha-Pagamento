package com.payrollsevice.payroll_service.fgts;

import java.math.BigDecimal;
import java.time.LocalDate;

public record FgtsCalculation(String ruleVersion, LocalDate competence, LocalDate effectiveFrom,
                              LocalDate effectiveUntil, String source, String category, String roundingRule,
                              BigDecimal remunerationBase, BigDecimal rate, BigDecimal amount) {}
