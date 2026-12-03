package com.payrollsevice.payroll_service.irrf;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.payrollsevice.payroll_service.irrf.IrrfCalculation.DeductionMethod;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class IrrfCalculator {
    private final IrrfTableRepository repository;

    public IrrfTable requireTable(LocalDate paymentDate) {
        var tables = repository.findByEffectiveFromLessThanEqualAndEffectiveUntilGreaterThanEqual(paymentDate, paymentDate);
        if (tables.size() != 1) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT,
                "Exactly one IRRF table is required for payment date " + paymentDate + ".");
        }
        return tables.getFirst();
    }

    public IrrfCalculation calculate(BigDecimal remuneration, BigDecimal inss, LocalDate paymentDate, IrrfTable table) {
        return calculateV1(remuneration, inss, paymentDate, IrrfTable.Definition.from(table));
    }

    public static IrrfCalculation calculateV1(BigDecimal remuneration, BigDecimal inss, LocalDate paymentDate, IrrfTable.Definition table) {
        BigDecimal income = remuneration.max(BigDecimal.ZERO).setScale(2, RoundingMode.UNNECESSARY);
        var parameters = table.parameters();
        boolean legal = inss.compareTo(parameters.simplifiedDeduction()) >= 0;
        BigDecimal deduction = legal ? inss : parameters.simplifiedDeduction();
        BigDecimal base = income.subtract(deduction).max(BigDecimal.ZERO);
        BigDecimal tax = unroundedProgressive(base, table.brackets());
        BigDecimal reduction = BigDecimal.ZERO.setScale(2);
        if (income.compareTo(parameters.fullReductionIncomeLimit()) <= 0) {
            reduction = tax.min(parameters.fullReductionLimit());
        } else if (income.compareTo(parameters.partialReductionIncomeLimit()) <= 0) {
            reduction = parameters.reductionConstant().subtract(parameters.reductionFactor().multiply(income))
                .max(BigDecimal.ZERO).min(tax);
        }
        BigDecimal afterReduction = money(tax.subtract(reduction).max(BigDecimal.ZERO));
        BigDecimal waived = afterReduction.compareTo(parameters.withholdingWaiverLimit()) <= 0
            ? afterReduction : BigDecimal.ZERO.setScale(2);
        return new IrrfCalculation(table.version(), table.effectiveFrom(), table.effectiveUntil(),
            table.source(), "PROGRESSIVE_FULL_PRECISION_TRUNCATE_FINAL_2_DECIMALS", paymentDate, income, inss,
            legal ? DeductionMethod.LEGAL_INSS : DeductionMethod.SIMPLIFIED, deduction, base,
            tax, reduction, money(tax), money(reduction), afterReduction, waived, afterReduction.subtract(waived),
            parameters, table.brackets());
    }

    static BigDecimal progressive(BigDecimal base, List<IrrfTable.Bracket> brackets) {
        return money(unroundedProgressive(base, brackets));
    }

    private static BigDecimal unroundedProgressive(BigDecimal base, List<IrrfTable.Bracket> brackets) {
        if (brackets.isEmpty() || brackets.getLast().upperLimit() != null) {
            throw new IllegalStateException("IRRF table must end with an unbounded bracket.");
        }
        BigDecimal previous = BigDecimal.ZERO;
        BigDecimal total = BigDecimal.ZERO;
        for (var bracket : brackets) {
            BigDecimal upper = bracket.upperLimit() == null ? base : bracket.upperLimit();
            if (bracket.upperLimit() != null && upper.compareTo(previous) <= 0
                    || bracket.rate().signum() < 0 || bracket.rate().compareTo(BigDecimal.ONE) > 0) {
                throw new IllegalStateException("Invalid IRRF bracket configuration.");
            }
            BigDecimal slice = base.min(upper).subtract(previous).max(BigDecimal.ZERO);
            total = total.add(slice.multiply(bracket.rate()));
            previous = upper;
        }
        return total;
    }

    private static BigDecimal money(BigDecimal value) {
        return value.setScale(2, RoundingMode.DOWN);
    }
}
