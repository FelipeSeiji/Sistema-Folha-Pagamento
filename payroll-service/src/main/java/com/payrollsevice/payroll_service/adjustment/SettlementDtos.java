package com.payrollsevice.payroll_service.adjustment;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PastOrPresent;
import jakarta.validation.constraints.Size;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SettlementDtos {
    public enum Direction { PAYABLE, RECOVERABLE }
    public enum Status { PENDING, PARTIALLY_SETTLED, SETTLED, NO_BALANCE }

    public record Request(@NotNull UUID requestId, @NotNull UUID contractId,
                          @NotNull @DecimalMin("0.01") @Digits(integer = 17, fraction = 2) BigDecimal amount,
                          @NotNull @PastOrPresent LocalDate settledOn,
                          @NotBlank @Size(max = 255) String reference) {
        public Request { reference = reference == null ? null : reference.trim(); }
    }

    public record Entry(UUID id, UUID requestId, UUID contractId, Direction direction, BigDecimal amount,
                        LocalDate settledOn, String reference, String actor, Instant recordedAt) {
        public static Entry from(PayrollAdjustmentSettlement entity) {
            return new Entry(entity.getId(), entity.getRequestId(), entity.getContractId(), entity.getDirection(),
                entity.getAmount(), entity.getSettledOn(), entity.getReference(), entity.getActor(), entity.getRecordedAt());
        }
    }

    public record Balance(UUID contractId, UUID employeeId, String employeeName, String registrationNumber,
                          BigDecimal payable, BigDecimal paid, BigDecimal payableRemaining,
                          BigDecimal recoverable, BigDecimal recovered, BigDecimal recoverableRemaining, Status status) {}
    public record Totals(BigDecimal payable, BigDecimal paid, BigDecimal payableRemaining,
                         BigDecimal recoverable, BigDecimal recovered, BigDecimal recoverableRemaining) {}
    public record Overview(List<Balance> balances, Totals totals, List<Entry> history) {
        public Overview { balances = List.copyOf(balances); history = List.copyOf(history); }
    }
}
