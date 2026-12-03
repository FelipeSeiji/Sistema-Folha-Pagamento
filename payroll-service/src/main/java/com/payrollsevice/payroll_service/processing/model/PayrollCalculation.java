package com.payrollsevice.payroll_service.processing.model;

import java.util.UUID;
import java.io.Serializable;
import jakarta.persistence.IdClass;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "tb_payroll_calculation")
@IdClass(PayrollCalculation.Key.class)
@Immutable
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PayrollCalculation {
    @Id
    private UUID payrollId;

    @Id
    private Integer revision;

    @Column(updatable = false, length = 1000)
    private String reason;

    @Column(updatable = false, length = 255)
    private String actor;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, updatable = false)
    private CalculationSnapshot snapshot;

    public PayrollCalculation(UUID payrollId, CalculationSnapshot snapshot) {
        this(payrollId, 1, null, null, snapshot);
    }

    public PayrollCalculation(UUID payrollId, int revision, String reason, String actor, CalculationSnapshot snapshot) {
        this.payrollId = payrollId;
        this.revision = revision;
        this.reason = reason;
        this.actor = actor;
        this.snapshot = snapshot;
    }
    public record Key(UUID payrollId, Integer revision) implements Serializable {}
}
