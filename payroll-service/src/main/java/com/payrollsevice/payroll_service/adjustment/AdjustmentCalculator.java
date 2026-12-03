package com.payrollsevice.payroll_service.adjustment;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import com.payrollsevice.payroll_service.adjustment.AdjustmentSnapshot.Amounts;
import com.payrollsevice.payroll_service.adjustment.AdjustmentSnapshot.Line;
import com.payrollsevice.payroll_service.adjustment.AdjustmentSnapshot.Totals;

public final class AdjustmentCalculator {
    private AdjustmentCalculator() {}

    public record Baseline(UUID employeeId, String employeeName, String registrationNumber, UUID sourcePayslipId,
                           Amounts original, Amounts before) {}
    public record Result(List<Line> lines, Totals totals) {
        public Result { lines = List.copyOf(lines); }
    }

    public static Result calculate(Map<UUID, Baseline> baselines, List<AdjustmentDtos.RevisedAmounts> requests) {
        var seen = new HashSet<UUID>();
        var lines = requests.stream().map(request -> {
            if (!seen.add(request.contractId())) throw invalid("Each contract must appear only once.");
            var baseline = baselines.get(request.contractId());
            if (baseline == null) throw invalid("Contract is absent from the closed payroll.");
            var earnings = request.totalEarnings().setScale(2, RoundingMode.UNNECESSARY);
            var deductions = request.totalDeductions().setScale(2, RoundingMode.UNNECESSARY);
            var after = new Amounts(earnings, deductions, earnings.subtract(deductions));
            var before = baseline.before();
            var difference = new Amounts(earnings.subtract(before.totalEarnings()),
                deductions.subtract(before.totalDeductions()), after.netPay().subtract(before.netPay()));
            return new Line(request.contractId(), baseline.employeeId(), baseline.employeeName(), baseline.registrationNumber(),
                baseline.sourcePayslipId(), baseline.original(), before, after, difference,
                difference.netPay().max(BigDecimal.ZERO), difference.netPay().negate().max(BigDecimal.ZERO));
        }).toList();
        if (lines.isEmpty() || lines.stream().allMatch(line -> line.difference().totalEarnings().signum() == 0
                && line.difference().totalDeductions().signum() == 0)) {
            throw invalid("The adjustment does not change the previously recorded amounts.");
        }
        var earnings = lines.stream().map(line -> line.difference().totalEarnings()).reduce(BigDecimal.ZERO, BigDecimal::add);
        var deductions = lines.stream().map(line -> line.difference().totalDeductions()).reduce(BigDecimal.ZERO, BigDecimal::add);
        var net = lines.stream().map(line -> line.difference().netPay()).reduce(BigDecimal.ZERO, BigDecimal::add);
        var payable = lines.stream().map(Line::payable).reduce(BigDecimal.ZERO, BigDecimal::add);
        var recoverable = lines.stream().map(Line::recoverable).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Result(lines, new Totals(earnings, deductions, net, payable, recoverable));
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, message);
    }
}
