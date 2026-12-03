package com.payrollsevice.payroll_service.processing.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import com.payrollsevice.payroll_service.fgts.FgtsCalculator;
import com.payrollsevice.payroll_service.inss.InssCalculator;
import com.payrollsevice.payroll_service.irrf.IrrfCalculator;
import com.payrollsevice.payroll_service.payslip.dto.PayslipDtos;
import com.payrollsevice.payroll_service.processing.model.CalculationSnapshot;
import com.payrollsevice.payroll_service.processing.model.Payroll;
import com.payrollsevice.payroll_service.processing.model.PayrollType;

/** Pure V1 rules. Preserve this implementation for persisted REGULAR_V1 snapshots. */
public final class RegularPayrollCalculationV1 {
    public static final String VERSION = "REGULAR_V1";

    private RegularPayrollCalculationV1() {}

    public static List<PayslipDtos.Preview> calculate(CalculationSnapshot snapshot) {
        if (!VERSION.equals(snapshot.algorithmVersion()) || snapshot.type() != PayrollType.REGULAR) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Unsupported historical calculation version.");
        }
        var attendance = snapshot.attendance().stream()
            .collect(Collectors.toMap(CalculationSnapshot.Attendance::contractId, Function.identity()));
        var rubrics = snapshot.rubrics().stream()
            .collect(Collectors.toMap(CalculationSnapshot.Rubric::id, Function.identity()));
        return snapshot.personnel().contracts().stream()
            .map(contract -> calculate(snapshot, contract, attendance.get(contract.contractId()),
                rubrics.get(snapshot.parameters().salaryRubricId()), rubrics.get(snapshot.parameters().overtimeRubricId()),
                rubrics.get(snapshot.parameters().absenceRubricId()), rubrics.get(snapshot.parameters().inssRubricId()),
                rubrics.get(snapshot.parameters().irrfRubricId()))).toList();
    }

    private static PayslipDtos.Preview calculate(CalculationSnapshot snapshot, Payroll.Snapshot.Contract contract,
            CalculationSnapshot.Attendance attendance, CalculationSnapshot.Rubric salary,
            CalculationSnapshot.Rubric overtime, CalculationSnapshot.Rubric absence,
            CalculationSnapshot.Rubric inss, CalculationSnapshot.Rubric irrf) {
        var request = snapshot.parameters();
        long activeDays = ChronoUnit.DAYS.between(contract.periodStart(), contract.periodEnd()) + 1;
        BigDecimal salaryDays = contract.salaryPeriods().stream()
            .map(segment -> segment.salary().multiply(
                BigDecimal.valueOf(ChronoUnit.DAYS.between(segment.from(), segment.until()) + 1)))
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        int monthDays = YearMonth.from(snapshot.period()).lengthOfMonth();
        BigDecimal base = divideMoney(salaryDays, monthDays);
        long averageDivisor = activeDays * contract.monthlyWorkHours() * 60L;
        if (averageDivisor <= 0) {
            throw invalid("Invalid working hours or dates for contract " + contract.contractId() + ".");
        }

        BigDecimal overtimePay = divideMoney(
            salaryDays.multiply(BigDecimal.valueOf(attendance.overtimeMinutes())).multiply(request.overtimeMultiplier()), averageDivisor);
        BigDecimal absenceDeduction = divideMoney(
            salaryDays.multiply(BigDecimal.valueOf(attendance.absenceMinutes())), averageDivisor);

        var items = new java.util.ArrayList<PayslipDtos.ItemResponse>();
        items.add(item(salary, null, base));
        if (attendance.overtimeMinutes() > 0) {
            items.add(item(overtime, BigDecimal.valueOf(attendance.overtimeMinutes()), overtimePay));
        }
        if (attendance.absenceMinutes() > 0) {
            items.add(item(absence, BigDecimal.valueOf(attendance.absenceMinutes()), absenceDeduction));
        }

        BigDecimal earnings = base.add(overtimePay);
        if (earnings.precision() > 19 || absenceDeduction.precision() > 19) {
            throw invalid("Calculated totals exceed the supported range for contract " + contract.contractId() + ".");
        }
        BigDecimal inssBase = (salary.subjectToInss() ? base : BigDecimal.ZERO)
            .add(overtime.subjectToInss() ? overtimePay : BigDecimal.ZERO)
            .subtract(absence.subjectToInss() ? absenceDeduction : BigDecimal.ZERO);
        var contribution = InssCalculator.calculateV1(inssBase, snapshot.inssTable());
        items.add(item(inss, contribution.contributionBase(), contribution.amount()));
        BigDecimal taxableIncome = (salary.subjectToIrrf() ? base : BigDecimal.ZERO)
            .add(overtime.subjectToIrrf() ? overtimePay : BigDecimal.ZERO)
            .subtract(absence.subjectToIrrf() ? absenceDeduction : BigDecimal.ZERO);
        var incomeTax = IrrfCalculator.calculateV1(taxableIncome, contribution.amount(), request.paymentDate(), snapshot.irrfTable());
        items.add(item(irrf, null, incomeTax.amount()));
        BigDecimal fgtsBase = (salary.subjectToFgts() ? base : BigDecimal.ZERO)
            .add(overtime.subjectToFgts() ? overtimePay : BigDecimal.ZERO)
            .subtract(absence.subjectToFgts() ? absenceDeduction : BigDecimal.ZERO);
        var fgts = FgtsCalculator.calculateV1(fgtsBase, snapshot.period(), snapshot.fgtsRule());
        BigDecimal deductions = absenceDeduction.add(contribution.amount()).add(incomeTax.amount());
        if (deductions.precision() > 19) {
            throw invalid("Calculated deductions exceed the supported range.");
        }
        return new PayslipDtos.Preview(contract.contractId(), base, earnings, deductions, earnings.subtract(deductions),
            List.copyOf(items), contribution, incomeTax, fgts);
    }

    private static PayslipDtos.ItemResponse item(CalculationSnapshot.Rubric rubric, BigDecimal reference, BigDecimal amount) {
        return new PayslipDtos.ItemResponse(rubric.id(), rubric.code(), rubric.description(), rubric.type(), reference, amount);
    }

    private static BigDecimal divideMoney(BigDecimal amount, long divisor) {
        return amount.divide(BigDecimal.valueOf(divisor), 2, RoundingMode.HALF_UP);
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, message);
    }
}
