package com.payrollsevice.payroll_service.fgts;

import java.time.LocalDate;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface FgtsRuleRepository extends JpaRepository<FgtsRule, String> {
    List<FgtsRule> findByCategoryAndEffectiveFromLessThanEqualAndEffectiveUntilGreaterThanEqual(
        String category, LocalDate from, LocalDate until);
}
