package com.payrollsevice.payroll_service.adjustment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class AdjustmentDtos {
    public record Request(@NotBlank @Size(max = 1000) String reason,
                          @NotNull @Min(0) Integer expectedSequence,
                          @NotEmpty List<@NotNull @Valid RevisedAmounts> lines) {
        public Request {
            reason = reason == null ? null : reason.trim();
            lines = lines == null ? null : java.util.Collections.unmodifiableList(new java.util.ArrayList<>(lines));
        }
    }

    public record RevisedAmounts(@NotNull UUID contractId,
                                 @NotNull @PositiveOrZero @Digits(integer = 17, fraction = 2) BigDecimal totalEarnings,
                                 @NotNull @PositiveOrZero @Digits(integer = 17, fraction = 2) BigDecimal totalDeductions) {}

    public record Preview(int baseSequence, AdjustmentSnapshot snapshot) {}

    public record Summary(UUID id, int sequence, Instant recordedAt, String reason, String actor, AdjustmentSnapshot.Totals totals) {
        public static Summary from(PayrollAdjustment entity) {
            return new Summary(entity.getId(), entity.getSequence(), entity.getRecordedAt(), entity.getReason(),
                entity.getActor(), entity.getSnapshot().totals());
        }
    }

    public record Response(Summary metadata, AdjustmentSnapshot snapshot) {
        public static Response from(PayrollAdjustment entity) {
            return new Response(Summary.from(entity), entity.getSnapshot());
        }
    }
}
