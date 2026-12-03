package com.payrollsevice.payroll_service.processing.model;

import java.util.UUID;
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
@Immutable
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PayrollCalculation {
    @Id
    private UUID payrollId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, updatable = false)
    private CalculationSnapshot snapshot;

    public PayrollCalculation(UUID payrollId, CalculationSnapshot snapshot) {
        this.payrollId = payrollId;
        this.snapshot = snapshot;
    }
}
