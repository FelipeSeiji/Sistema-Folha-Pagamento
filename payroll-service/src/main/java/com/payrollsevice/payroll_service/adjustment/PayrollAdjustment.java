package com.payrollsevice.payroll_service.adjustment;

import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "tb_payroll_adjustment")
@Immutable
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PayrollAdjustment {
    @Id @GeneratedValue
    private UUID id;
    @Column(nullable = false, updatable = false)
    private UUID payrollId;
    @Column(name = "sequence_no", nullable = false, updatable = false)
    private int sequence;
    @Column(nullable = false, updatable = false, length = 1000)
    private String reason;
    @Column(nullable = false, updatable = false, length = 255)
    private String actor;
    @Column(nullable = false, updatable = false)
    private Instant recordedAt;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, updatable = false)
    private AdjustmentSnapshot snapshot;

    public PayrollAdjustment(UUID payrollId, int sequence, String reason, String actor,
                             Instant recordedAt, AdjustmentSnapshot snapshot) {
        this.payrollId = payrollId;
        this.sequence = sequence;
        this.reason = reason;
        this.actor = actor;
        this.recordedAt = recordedAt;
        this.snapshot = snapshot;
    }
}
