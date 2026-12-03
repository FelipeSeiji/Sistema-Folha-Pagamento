package com.payrollsevice.payroll_service.irrf;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "tb_irrf_table")
@Getter
@NoArgsConstructor
public class IrrfTable {
    @Id
    private String version;
    @Column(nullable = false)
    private LocalDate effectiveFrom;
    @Column(nullable = false)
    private LocalDate effectiveUntil;
    @Column(nullable = false, length = 1000)
    private String source;
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal simplifiedDeduction;
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal fullReductionIncomeLimit;
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal fullReductionLimit;
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal partialReductionIncomeLimit;
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal reductionConstant;
    @Column(nullable = false, precision = 9, scale = 6)
    private BigDecimal reductionFactor;
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal withholdingWaiverLimit;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "tb_irrf_bracket", joinColumns = @JoinColumn(name = "table_version"))
    @OrderColumn(name = "bracket_order")
    private List<Bracket> brackets;

    public Parameters parameters() {
        return new Parameters(simplifiedDeduction, fullReductionIncomeLimit, fullReductionLimit,
            partialReductionIncomeLimit, reductionConstant, reductionFactor, withholdingWaiverLimit);
    }

    public record Parameters(BigDecimal simplifiedDeduction, BigDecimal fullReductionIncomeLimit,
                             BigDecimal fullReductionLimit, BigDecimal partialReductionIncomeLimit,
                             BigDecimal reductionConstant, BigDecimal reductionFactor,
                             BigDecimal withholdingWaiverLimit) {}

    @Embeddable
    public record Bracket(
        @Column(name = "upper_limit", precision = 19, scale = 2) BigDecimal upperLimit,
        @Column(nullable = false, precision = 5, scale = 4) BigDecimal rate,
        @Column(nullable = false, precision = 19, scale = 2) BigDecimal deduction) {}

    public record Definition(String version, LocalDate effectiveFrom, LocalDate effectiveUntil,
                             String source, Parameters parameters, List<Bracket> brackets) {
        public Definition { brackets = List.copyOf(brackets); }
        public static Definition from(IrrfTable table) {
            return new Definition(table.getVersion(), table.getEffectiveFrom(), table.getEffectiveUntil(),
                table.getSource(), table.parameters(), table.getBrackets());
        }
    }
}
