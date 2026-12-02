package com.payrollsevice.payroll_service.irrf;

import java.time.LocalDate;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface IrrfTableRepository extends JpaRepository<IrrfTable, String> {
    List<IrrfTable> findByEffectiveFromLessThanEqualAndEffectiveUntilGreaterThanEqual(LocalDate from, LocalDate until);
}
