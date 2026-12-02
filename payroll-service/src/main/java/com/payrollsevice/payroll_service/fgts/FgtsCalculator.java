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
        BigDecimal base = remuneration.max(BigDecimal.ZERO).setScale(2, RoundingMode.UNNECESSARY);
        BigDecimal amount = base.multiply(rule.getRate()).setScale(2, RoundingMode.DOWN);
        return new FgtsCalculation(rule.getVersion(), competence, rule.getEffectiveFrom(), rule.getEffectiveUntil(),
            rule.getSource(), rule.getCategory(), "TRUNCATE_PER_EMPLOYEE_2_DECIMALS", base, rule.getRate(), amount);
    }
}
