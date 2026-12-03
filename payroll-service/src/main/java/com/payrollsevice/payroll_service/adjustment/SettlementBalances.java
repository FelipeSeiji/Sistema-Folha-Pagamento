package com.payrollsevice.payroll_service.adjustment;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import com.payrollsevice.payroll_service.adjustment.SettlementDtos.Balance;
import com.payrollsevice.payroll_service.adjustment.SettlementDtos.Direction;
import com.payrollsevice.payroll_service.adjustment.SettlementDtos.Entry;
import com.payrollsevice.payroll_service.adjustment.SettlementDtos.Overview;
import com.payrollsevice.payroll_service.adjustment.SettlementDtos.Status;
import com.payrollsevice.payroll_service.adjustment.SettlementDtos.Totals;

final class SettlementBalances {
    private SettlementBalances() {}

    static Overview calculate(AdjustmentSnapshot snapshot, List<Entry> history) {
        var paid = new HashMap<UUID, BigDecimal>();
        var recovered = new HashMap<UUID, BigDecimal>();
        for (var entry : history) {
            var amounts = entry.direction() == Direction.PAYABLE ? paid : recovered;
            amounts.merge(entry.contractId(), entry.amount(), BigDecimal::add);
        }
        var balances = snapshot.lines().stream().map(line -> {
            var payment = paid.getOrDefault(line.contractId(), new BigDecimal("0.00"));
            var recovery = recovered.getOrDefault(line.contractId(), new BigDecimal("0.00"));
            var payableRemaining = line.payable().subtract(payment);
            var recoverableRemaining = line.recoverable().subtract(recovery);
            var due = line.payable().add(line.recoverable());
            var settled = payment.add(recovery);
            var status = due.signum() == 0 ? Status.NO_BALANCE : settled.signum() == 0 ? Status.PENDING
                : settled.compareTo(due) == 0 ? Status.SETTLED : Status.PARTIALLY_SETTLED;
            return new Balance(line.contractId(), line.employeeId(), line.employeeName(), line.registrationNumber(),
                line.payable(), payment, payableRemaining, line.recoverable(), recovery, recoverableRemaining, status);
        }).toList();
        return new Overview(balances, new Totals(sum(balances, Balance::payable), sum(balances, Balance::paid),
            sum(balances, Balance::payableRemaining), sum(balances, Balance::recoverable),
            sum(balances, Balance::recovered), sum(balances, Balance::recoverableRemaining)), history);
    }

    private static BigDecimal sum(List<Balance> lines, Function<Balance, BigDecimal> amount) {
        return lines.stream().map(amount).reduce(new BigDecimal("0.00"), BigDecimal::add);
    }
}
