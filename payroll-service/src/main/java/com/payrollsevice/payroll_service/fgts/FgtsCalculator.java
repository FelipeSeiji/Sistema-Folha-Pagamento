package com.payrollsevice.payroll_service.fgts;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class FgtsCalculator {
    private static final String CATEGORY = "REGULAR_CLT_EMPLOYEE";
    private final FgtsRuleRepository repository;

    public FgtsRule requireRule(LocalDate competence) {
        var rules = repository.findByCategoryAndEffectiveFromLessThanEqualAndEffectiveUntilGreaterThanEqual(
            CATEGORY, competence, competence);
        if (rules.size() != 1) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT,
                "Exactly one FGTS rule is required for competence " + competence + ".");
        }
        return rules.getFirst();
    }

    public FgtsCalculation calculate(BigDecimal remuneration, LocalDate competence, FgtsRule rule) {
        return calculateV1(remuneration, competence, FgtsRule.Definition.from(rule));
    }

    public static FgtsCalculation calculateV1(BigDecimal remuneration, LocalDate competence, FgtsRule.Definition rule) {
        BigDecimal base = remuneration.max(BigDecimal.ZERO).setScale(2, RoundingMode.UNNECESSARY);
        BigDecimal amount = base.multiply(rule.rate()).setScale(2, RoundingMode.DOWN);
        return new FgtsCalculation(rule.version(), competence, rule.effectiveFrom(), rule.effectiveUntil(),
            rule.source(), rule.category(), "TRUNCATE_PER_EMPLOYEE_2_DECIMALS", base, rule.rate(), amount);
    }
}
