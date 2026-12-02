package com.payrollsevice.payroll_service.inss;

import java.time.LocalDate;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface InssTableRepository extends JpaRepository<InssTable, String> {
    List<InssTable> findByEffectiveFromLessThanEqualAndEffectiveUntilGreaterThanEqual(LocalDate from, LocalDate until);
}
