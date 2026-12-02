package com.payrollsevice.payroll_service.processing.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.payrollsevice.payroll_service.attendanceSummary.model.AttendanceSummary;
import com.payrollsevice.payroll_service.attendanceSummary.repository.AttendanceSummaryRepository;
import com.payrollsevice.payroll_service.payslip.dto.PayslipDtos;
import com.payrollsevice.payroll_service.payslip.model.Payslip;
import com.payrollsevice.payroll_service.payslip.repository.PayslipRepository;
import com.payrollsevice.payroll_service.processing.dto.PayrollDtos.CalculationRequest;
import com.payrollsevice.payroll_service.processing.model.Payroll;
import com.payrollsevice.payroll_service.processing.model.Payroll.Snapshot.Contract;
import com.payrollsevice.payroll_service.processing.model.PayrollStatus;
import com.payrollsevice.payroll_service.processing.repository.PayrollRepository;
import com.payrollsevice.payroll_service.rubric.model.Rubric;
import com.payrollsevice.payroll_service.rubric.model.RubricType;
import com.payrollsevice.payroll_service.rubric.repository.RubricRepository;

import com.payrollsevice.payroll_service.security.PayrollCompanyAccess;

import lombok.RequiredArgsConstructor;
import com.payrollsevice.payroll_service.inss.InssCalculator;
import com.payrollsevice.payroll_service.inss.InssTable;
import com.payrollsevice.payroll_service.irrf.IrrfCalculator;
import com.payrollsevice.payroll_service.irrf.IrrfTable;
import com.payrollsevice.payroll_service.fgts.FgtsCalculator;
import com.payrollsevice.payroll_service.fgts.FgtsRule;

@Service
@RequiredArgsConstructor
public class RegularPayrollCalculator {
    private final FgtsCalculator fgtsCalculator;
    private final InssCalculator inssCalculator;
    private final IrrfCalculator irrfCalculator;
    private final PayrollRepository payrollRepository;
    private final PayslipRepository payslipRepository;
    private final AttendanceSummaryRepository attendanceRepository;
    private final RubricRepository rubricRepository;

    @Transactional(readOnly = true)
    public List<PayslipDtos.Preview> preview(UUID payrollId, CalculationRequest request, Jwt principal) {
        Payroll payroll = payrollRepository.findById(payrollId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Payroll not found."));
        PayrollCompanyAccess.require(principal, payroll.getCompanyId());
        return calculatePayslips(payroll, request).stream().map(PayslipDtos.Preview::from).toList();
    }

    @Transactional
    public List<PayslipDtos.Response> calculate(UUID payrollId, CalculationRequest request, Jwt principal) {
        Payroll payroll = payrollRepository.findForUpdateById(payrollId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Payroll not found."));
        PayrollCompanyAccess.require(principal, payroll.getCompanyId());
        if (payroll.getStatus() != PayrollStatus.DRAFT) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only draft payrolls can be calculated.");
        }

        List<Payslip> payslips = calculatePayslips(payroll, request);
        payroll.setStatus(PayrollStatus.CALCULATED);
        return payslipRepository.saveAllAndFlush(payslips).stream().map(PayslipDtos.Response::from).toList();
    }

    private List<Payslip> calculatePayslips(Payroll payroll, CalculationRequest request) {
        var contracts = payroll.getSnapshotPayload().contracts();
        if (contracts.isEmpty()) {
            return List.of();
        }

        var rubricIds = List.of(request.salaryRubricId(), request.overtimeRubricId(), request.absenceRubricId(),
            request.inssRubricId(), request.irrfRubricId());
        if (rubricIds.stream().distinct().count() != rubricIds.size()) {
            throw invalid("Calculation requires five distinct rubrics.");
        }
        var rubrics = rubricRepository.findAllById(rubricIds).stream()
            .collect(Collectors.toMap(Rubric::getId, Function.identity()));
        Rubric salary = requireRubric(rubrics, request.salaryRubricId(), payroll.getCompanyId(), RubricType.EARNING);
        Rubric overtime = requireRubric(rubrics, request.overtimeRubricId(), payroll.getCompanyId(), RubricType.EARNING);
        Rubric absence = requireRubric(rubrics, request.absenceRubricId(), payroll.getCompanyId(), RubricType.DEDUCTION);
        Rubric inss = requireRubric(rubrics, request.inssRubricId(), payroll.getCompanyId(), RubricType.DEDUCTION);
        if (inss.isSubjectToInss() || inss.isSubjectToIrrf() || inss.isSubjectToFgts()) {
            throw invalid("The INSS deduction rubric must not generate tax bases.");
        }
        Rubric irrf = requireRubric(rubrics, request.irrfRubricId(), payroll.getCompanyId(), RubricType.DEDUCTION);
        if (irrf.isSubjectToInss() || irrf.isSubjectToIrrf() || irrf.isSubjectToFgts()) {
            throw invalid("The IRRF deduction rubric must not generate tax bases.");
        }
        if (request.paymentDate().isBefore(payroll.getPeriod())) {
            throw invalid("Payment date cannot precede the payroll competence.");
        }
        var irrfTable = irrfCalculator.requireTable(request.paymentDate());
        if (contracts.stream().map(Contract::employeeId).distinct().count() != contracts.size()) {
            throw invalid("Multiple contracts for the same employee require consolidated INSS calculation.");
        }
        var table = inssCalculator.requireTable(payroll.getPeriod());
        var fgtsRule = fgtsCalculator.requireRule(payroll.getPeriod());
        var contractIds = contracts.stream().map(Contract::contractId).toList();
        var attendance = attendanceRepository.findByPeriodAndContractIdIn(payroll.getPeriod(), contractIds).stream()
            .collect(Collectors.toMap(AttendanceSummary::getContractId, Function.identity()));

        return contracts.stream().map(contract -> {
            if (payslipRepository.existsByIrrfCompanyIdAndIrrfEmployeeIdAndIrrfPaymentMonthAndPayrollIdNot(
                    payroll.getCompanyId(), contract.employeeId(), request.paymentDate().withDayOfMonth(1), payroll.getId())) {
                throw invalid("Another payroll exists for this employee and payment month; accumulated IRRF is not supported.");
            }
            AttendanceSummary summary = attendance.get(contract.contractId());
            if (summary == null) {
                throw invalid("Attendance summary is missing for contract " + contract.contractId() + ".");
            }
            return calculate(payroll, contract, summary, salary, overtime, absence, inss, irrf, table, irrfTable, fgtsRule, request);
        }).toList();
    }

    private Payslip calculate(Payroll payroll, Contract contract, AttendanceSummary attendance,
                                     Rubric salary, Rubric overtime, Rubric absence, Rubric inss, Rubric irrf,
                                     InssTable table, IrrfTable irrfTable, FgtsRule fgtsRule, CalculationRequest request) {
        long activeDays = ChronoUnit.DAYS.between(contract.periodStart(), contract.periodEnd()) + 1;
        BigDecimal salaryDays = contract.salaryPeriods().stream()
            .map(segment -> segment.salary().multiply(
                BigDecimal.valueOf(ChronoUnit.DAYS.between(segment.from(), segment.until()) + 1)))
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        int monthDays = YearMonth.from(payroll.getPeriod()).lengthOfMonth();
        BigDecimal base = divideMoney(salaryDays, monthDays);
        long averageDivisor = activeDays * contract.monthlyWorkHours() * 60L;
        if (averageDivisor <= 0) {
            throw invalid("Invalid working hours or dates for contract " + contract.contractId() + ".");
        }

        BigDecimal overtimePay = divideMoney(
            salaryDays.multiply(BigDecimal.valueOf(attendance.getOvertimeMinutes())).multiply(request.overtimeMultiplier()), averageDivisor);
        BigDecimal absenceDeduction = divideMoney(
            salaryDays.multiply(BigDecimal.valueOf(attendance.getAbsenceMinutes())), averageDivisor);

        Payslip payslip = new Payslip();
        payslip.setPayroll(payroll);
        payslip.setContractId(contract.contractId());
        payslip.setAppliedBaseSalary(base);
        payslip.getItems().add(new PayslipDtos.ItemRequest(salary.getId(), null, base).toItem(salary));
        if (attendance.getOvertimeMinutes() > 0) {
            payslip.getItems().add(new PayslipDtos.ItemRequest(overtime.getId(),
                BigDecimal.valueOf(attendance.getOvertimeMinutes()), overtimePay).toItem(overtime));
        }
        if (attendance.getAbsenceMinutes() > 0) {
            payslip.getItems().add(new PayslipDtos.ItemRequest(absence.getId(),
                BigDecimal.valueOf(attendance.getAbsenceMinutes()), absenceDeduction).toItem(absence));
        }

        BigDecimal earnings = base.add(overtimePay);
        if (earnings.precision() > 19 || absenceDeduction.precision() > 19) {
            throw invalid("Calculated totals exceed the supported range for contract " + contract.contractId() + ".");
        }
        BigDecimal inssBase = (salary.isSubjectToInss() ? base : BigDecimal.ZERO)
            .add(overtime.isSubjectToInss() ? overtimePay : BigDecimal.ZERO)
            .subtract(absence.isSubjectToInss() ? absenceDeduction : BigDecimal.ZERO);
        var contribution = inssCalculator.calculate(inssBase, table);
        payslip.setInssCalculation(contribution);
        payslip.getItems().add(new PayslipDtos.ItemRequest(inss.getId(), contribution.contributionBase(),
            contribution.amount()).toItem(inss));
        BigDecimal taxableIncome = (salary.isSubjectToIrrf() ? base : BigDecimal.ZERO)
            .add(overtime.isSubjectToIrrf() ? overtimePay : BigDecimal.ZERO)
            .subtract(absence.isSubjectToIrrf() ? absenceDeduction : BigDecimal.ZERO);
        var incomeTax = irrfCalculator.calculate(taxableIncome, contribution.amount(), request.paymentDate(), irrfTable);
        payslip.setIrrfCalculation(incomeTax);
        payslip.setIrrfCompanyId(payroll.getCompanyId());
        payslip.setIrrfEmployeeId(contract.employeeId());
        payslip.setIrrfPaymentMonth(request.paymentDate().withDayOfMonth(1));
        payslip.getItems().add(new PayslipDtos.ItemRequest(irrf.getId(), null,
            incomeTax.amount()).toItem(irrf));
        BigDecimal fgtsBase = (salary.isSubjectToFgts() ? base : BigDecimal.ZERO)
            .add(overtime.isSubjectToFgts() ? overtimePay : BigDecimal.ZERO)
            .subtract(absence.isSubjectToFgts() ? absenceDeduction : BigDecimal.ZERO);
        payslip.setFgtsCalculation(fgtsCalculator.calculate(fgtsBase, payroll.getPeriod(), fgtsRule));
        BigDecimal deductions = absenceDeduction.add(contribution.amount()).add(incomeTax.amount());
        if (deductions.precision() > 19) {
            throw invalid("Calculated deductions exceed the supported range.");
        }
        payslip.setTotalEarnings(earnings);
        payslip.setTotalDeductions(deductions);
        payslip.setNetPay(earnings.subtract(deductions));
        return payslip;
    }

    private static Rubric requireRubric(Map<UUID, Rubric> rubrics, UUID id, UUID companyId, RubricType type) {
        Rubric rubric = rubrics.get(id);
        if (rubric == null || !companyId.equals(rubric.getCompanyId()) || rubric.getType() != type) {
            throw invalid("Rubric " + id + " must belong to the payroll company and have type " + type + ".");
        }
        return rubric;
    }

    private static BigDecimal divideMoney(BigDecimal amount, long divisor) {
        return amount.divide(BigDecimal.valueOf(divisor), 2, RoundingMode.HALF_UP);
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, message);
    }
}
