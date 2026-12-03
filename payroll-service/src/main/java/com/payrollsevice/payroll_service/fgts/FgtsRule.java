package com.payrollsevice.payroll_service.fgts;

import java.math.BigDecimal;
import java.time.LocalDate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "tb_fgts_rule")
@Getter
@NoArgsConstructor
public class FgtsRule {
    @Id
    private String version;
    @Column(nullable = false)
    private LocalDate effectiveFrom;
    @Column(nullable = false)
    private LocalDate effectiveUntil;
    @Column(nullable = false, length = 1000)
    private String source;
    @Column(nullable = false, length = 50)
    private String category;
    @Column(nullable = false, precision = 5, scale = 4)
    private BigDecimal rate;

    public record Definition(String version, LocalDate effectiveFrom, LocalDate effectiveUntil,
                             String source, String category, BigDecimal rate) {
        public static Definition from(FgtsRule rule) {
            return new Definition(rule.getVersion(), rule.getEffectiveFrom(), rule.getEffectiveUntil(),
                rule.getSource(), rule.getCategory(), rule.getRate());
        }
    }
}
