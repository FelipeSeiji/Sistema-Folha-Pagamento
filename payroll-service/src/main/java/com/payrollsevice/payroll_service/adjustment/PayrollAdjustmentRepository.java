package com.payrollsevice.payroll_service.adjustment;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PayrollAdjustmentRepository extends JpaRepository<PayrollAdjustment, UUID> {
    List<PayrollAdjustment> findByPayrollIdOrderBySequenceAsc(UUID payrollId);
    Optional<PayrollAdjustment> findByPayrollIdAndSequence(UUID payrollId, int sequence);
}
