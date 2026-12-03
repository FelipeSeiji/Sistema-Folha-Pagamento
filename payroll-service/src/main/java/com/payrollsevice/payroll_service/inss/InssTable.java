package com.payrollsevice.payroll_service.inss;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "tb_inss_table")
@Getter
@NoArgsConstructor
public class InssTable {
    @Id
    private String version;
    @Column(nullable = false)
    private LocalDate effectiveFrom;
    @Column(nullable = false)
    private LocalDate effectiveUntil;
    @Column(nullable = false, length = 1000)
    private String source;
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "tb_inss_bracket", joinColumns = @JoinColumn(name = "table_version"))
    @OrderColumn(name = "bracket_order")
    private List<Bracket> brackets;

    @Embeddable
    public record Bracket(
        @Column(name = "upper_limit", nullable = false, precision = 19, scale = 2) BigDecimal upperLimit,
        @Column(nullable = false, precision = 5, scale = 4) BigDecimal rate) {}

    public record Definition(String version, LocalDate effectiveFrom, LocalDate effectiveUntil,
                             String source, List<Bracket> brackets) {
        public Definition { brackets = List.copyOf(brackets); }
        public static Definition from(InssTable table) {
            return new Definition(table.getVersion(), table.getEffectiveFrom(), table.getEffectiveUntil(),
                table.getSource(), table.getBrackets());
        }
    }
}
