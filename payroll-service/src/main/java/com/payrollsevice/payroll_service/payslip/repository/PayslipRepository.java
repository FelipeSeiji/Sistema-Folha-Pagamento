package com.payrollsevice.payroll_service.payslip.repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.payrollsevice.payroll_service.payslip.model.Payslip;

import jakarta.persistence.LockModeType;

public interface PayslipRepository extends JpaRepository<Payslip, UUID> {
    @Query("select p from Payslip p where p.payroll.id = :payrollId and p.current = true")
    List<Payslip> findByPayrollId(@Param("payrollId") UUID payrollId);

    List<Payslip> findByPayrollIdAndRevision(UUID payrollId, int revision);

    boolean existsByIrrfCompanyIdAndIrrfEmployeeIdAndIrrfPaymentMonthAndPayrollIdNotAndCurrentTrue(
        UUID companyId, UUID employeeId, LocalDate paymentMonth, UUID payrollId);

    @Query("select p from Payslip p where p.payroll.companyId in :companyIds and p.current = true")
    Page<Payslip> findByPayrollCompanyIdIn(@Param("companyIds") Collection<UUID> companyIds, Pageable pageable);

    @Query("select p.id from Payslip p where p.payroll.id = :payrollId and p.current = true")
    List<UUID> findIdsByPayrollId(@Param("payrollId") UUID payrollId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Payslip> findForUpdateById(UUID id);

    @Query("""
        select count(p) as payslipCount, coalesce(sum(p.totalEarnings), 0) as totalEarnings,
               coalesce(sum(p.totalDeductions), 0) as totalDeductions, coalesce(sum(p.netPay), 0) as netPay
        from Payslip p
        where p.payroll.id = :payrollId and p.current = true
        """)
    PayslipTotals summarizeByPayrollId(@Param("payrollId") UUID payrollId);

    interface PayslipTotals {
        long getPayslipCount();
        BigDecimal getTotalEarnings();
        BigDecimal getTotalDeductions();
        BigDecimal getNetPay();
    }
}
