package com.payrollsevice.payroll_service.adjustment;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PayrollAdjustmentSettlementRepository extends JpaRepository<PayrollAdjustmentSettlement, UUID> {
    List<PayrollAdjustmentSettlement> findByAdjustmentIdOrderByRecordedAtAscIdAsc(UUID adjustmentId);
    Optional<PayrollAdjustmentSettlement> findByAdjustmentIdAndId(UUID adjustmentId, UUID id);
}
