package com.payrollsevice.payroll_service.adjustment;

import static org.assertj.core.api.Assertions.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import com.payrollsevice.payroll_service.adjustment.AdjustmentSnapshot.Amounts;

class AdjustmentCalculatorTests {
    private final UUID contract = UUID.randomUUID();
    private final UUID employee = UUID.randomUUID();
    private final UUID payslip = UUID.randomUUID();

    @Test
    void usesPreviousTargetsAndPreservesOriginalIdentityAtCentPrecision() {
        var original = amounts("1000.00", "100.00");
        var baseline = new AdjustmentCalculator.Baseline(employee, "Employee", "001", payslip, original, amounts("1100.00", "100.00"));
        var result = AdjustmentCalculator.calculate(Map.of(contract, baseline), List.of(revised("1100.01", "100.00")));
        var line = result.lines().getFirst();
        assertThat(line.employeeId()).isEqualTo(employee);
        assertThat(line.sourcePayslipId()).isEqualTo(payslip);
        assertThat(line.original()).isEqualTo(original);
        assertThat(line.difference().netPay()).isEqualByComparingTo("0.01");
        assertThat(result.totals().payable()).isEqualByComparingTo("0.01");
        assertThat(result.totals().recoverable()).isZero();
    }

    @Test
    void acceptsZeroNetReclassificationAndNegativeRevisedNet() {
        var baseline = new AdjustmentCalculator.Baseline(employee, "Employee", "001", payslip, amounts("100", "10"), amounts("100", "10"));
        var map = Map.of(contract, baseline);
        var zeroNet = AdjustmentCalculator.calculate(map, List.of(revised("110", "20")));
        assertThat(zeroNet.totals().earningsDifference()).isEqualByComparingTo("10");
        assertThat(zeroNet.totals().deductionsDifference()).isEqualByComparingTo("10");
        assertThat(zeroNet.totals().netDifference()).isZero();
        var recovery = AdjustmentCalculator.calculate(map, List.of(revised("0", "10")));
        assertThat(recovery.totals().recoverable()).isEqualByComparingTo("100");
    }

    @Test
    void rejectsEmptyUnchangedDuplicateAndForeignContractLines() {
        var baseline = new AdjustmentCalculator.Baseline(employee, "Employee", "001", payslip, amounts("100", "10"), amounts("100", "10"));
        var map = Map.of(contract, baseline);
        for (var lines : List.<List<AdjustmentDtos.RevisedAmounts>>of(List.of(), List.of(revised("100", "10")),
                List.of(revised("101", "10"), revised("102", "10")),
                List.of(new AdjustmentDtos.RevisedAmounts(UUID.randomUUID(), BigDecimal.ONE, BigDecimal.ZERO)))) {
            assertThatThrownBy(() -> AdjustmentCalculator.calculate(map, lines)).isInstanceOfSatisfying(ResponseStatusException.class,
                exception -> assertThat(exception.getStatusCode().value()).isEqualTo(422));
        }
    }

    private AdjustmentDtos.RevisedAmounts revised(String earnings, String deductions) {
        return new AdjustmentDtos.RevisedAmounts(contract, new BigDecimal(earnings), new BigDecimal(deductions));
    }
    private Amounts amounts(String earnings, String deductions) {
        return new Amounts(new BigDecimal(earnings), new BigDecimal(deductions), new BigDecimal(earnings).subtract(new BigDecimal(deductions)));
    }
}
