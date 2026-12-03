package com.payrollsevice.payroll_service.processing.repository;

import java.util.UUID;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import com.payrollsevice.payroll_service.processing.model.PayrollCalculation;

public interface PayrollCalculationRepository extends JpaRepository<PayrollCalculation, PayrollCalculation.Key> {
    boolean existsByPayrollId(UUID payrollId);
    Optional<PayrollCalculation> findByPayrollIdAndRevision(UUID payrollId, int revision);
    List<PayrollCalculation> findByPayrollIdOrderByRevisionAsc(UUID payrollId);
}
