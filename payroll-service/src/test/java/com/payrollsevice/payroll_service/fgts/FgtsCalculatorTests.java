package com.payrollsevice.payroll_service.fgts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class FgtsCalculatorTests {
    @ParameterizedTest
    @CsvSource({"-15,0.00", "0,0.00", "0.01,0.00", "0.12,0.00", "0.13,0.01",
        "1000,80.00", "1621,129.68", "1734.99,138.79", "3000,240.00", "20000,1600.00"})
    void calculatesUncappedEmployerChargeWithTruncationPerEmployee(String base, String expected) {
        var result = calculator().calculate(new BigDecimal(base), LocalDate.of(2026, 11, 1), rule());
        assertThat(result.amount()).isEqualByComparingTo(expected);
        assertThat(result.remunerationBase()).isGreaterThanOrEqualTo(BigDecimal.ZERO);
    }

    @Test
    void truncatesEachEmployeeBeforeAddingTheEmployerTotal() {
        var first = calculator().calculate(new BigDecimal("1000.09"), LocalDate.of(2026, 11, 1), rule());
        var second = calculator().calculate(new BigDecimal("1000.09"), LocalDate.of(2026, 11, 1), rule());
        assertThat(first.amount().add(second.amount())).isEqualByComparingTo("160.00");
        // Applying 8% once to the combined base would incorrectly produce 160.01.
    }

    private FgtsCalculator calculator() {
        return new FgtsCalculator(null);
    }

    private FgtsRule rule() {
        var rule = mock(FgtsRule.class);
        when(rule.getVersion()).thenReturn("FGTS_CLT_2026_LAW_8036_ART_15");
        when(rule.getCategory()).thenReturn("REGULAR_CLT_EMPLOYEE");
        when(rule.getRate()).thenReturn(new BigDecimal("0.08"));
        when(rule.getEffectiveFrom()).thenReturn(LocalDate.of(2026, 1, 1));
        when(rule.getEffectiveUntil()).thenReturn(LocalDate.of(2026, 12, 31));
        when(rule.getSource()).thenReturn("https://www.planalto.gov.br/ccivil_03/leis/l8036consol.htm#art15");
        return rule;
    }
}
