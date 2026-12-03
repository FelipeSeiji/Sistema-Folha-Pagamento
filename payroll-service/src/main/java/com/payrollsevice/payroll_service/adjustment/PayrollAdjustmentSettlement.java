package com.payrollsevice.payroll_service.adjustment;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Enumerated;
import jakarta.persistence.EnumType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "tb_payroll_adjustment_settlement")
@Immutable
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PayrollAdjustmentSettlement {
    @Id @GeneratedValue private UUID id;
    @Column(nullable = false, updatable = false) private UUID adjustmentId;
    @Column(nullable = false, updatable = false) private UUID requestId;
    @Column(nullable = false, updatable = false) private UUID contractId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 20) private SettlementDtos.Direction direction;
    @Column(nullable = false, updatable = false, precision = 19, scale = 2) private BigDecimal amount;
    @Column(nullable = false, updatable = false) private LocalDate settledOn;
    @Column(name = "reference_code", nullable = false, updatable = false, length = 255) private String reference;
    @Column(nullable = false, updatable = false, length = 255) private String actor;
    @Column(nullable = false, updatable = false) private Instant recordedAt;

    public PayrollAdjustmentSettlement(UUID adjustmentId, SettlementDtos.Request request,
                                       SettlementDtos.Direction direction, String actor, Instant recordedAt) {
        this.adjustmentId = adjustmentId;
        this.requestId = request.requestId();
        this.contractId = request.contractId();
        this.direction = direction;
        this.amount = request.amount().setScale(2, RoundingMode.UNNECESSARY);
        this.settledOn = request.settledOn();
        this.reference = request.reference();
        this.actor = actor;
        this.recordedAt = recordedAt;
    }
}
