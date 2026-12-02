package com.payrollsevice.payroll_service.inss;

import static org.assertj.core.api.Assertions.assertThat;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class InssCalculatorTests {
    private final List<InssTable.Bracket> brackets = List.of(
        new InssTable.Bracket(new BigDecimal("1621.00"), new BigDecimal("0.075")),
        new InssTable.Bracket(new BigDecimal("2902.84"), new BigDecimal("0.09")),
        new InssTable.Bracket(new BigDecimal("4354.27"), new BigDecimal("0.12")),
        new InssTable.Bracket(new BigDecimal("8475.55"), new BigDecimal("0.14")));

    @ParameterizedTest
    @CsvSource({"0,0.00", "0.01,0.00", "100,7.50", "1620.99,121.57", "1621,121.57",
        "1621.01,121.57", "2902.83,236.93", "2902.84,236.93", "2902.85,236.93",
        "4354.26,411.10", "4354.27,411.10", "4354.28,411.10",
        "8475.54,988.07", "8475.55,988.07", "8475.56,988.07", "20000,988.07",
        "3000,248.58", "3030,252.18"})
    void appliesProgressiveBracketsWithTruncationAtEachBracket(String base, String expected) {
        assertThat(InssCalculator.progressive(new BigDecimal(base), brackets)).isEqualByComparingTo(expected);
    }
}
