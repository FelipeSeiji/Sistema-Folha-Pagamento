package com.payrollsevice.payroll_service.irrf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.payrollsevice.payroll_service.irrf.IrrfCalculation.DeductionMethod;

class IrrfCalculatorTests {
    private final List<IrrfTable.Bracket> brackets = List.of(
        bracket("2428.80", "0", "0"), bracket("2826.65", "0.075", "182.16"),
        bracket("3751.05", "0.15", "394.16"), bracket("4664.68", "0.225", "675.49"),
        bracket(null, "0.275", "908.73"));

    @ParameterizedTest
    @CsvSource({"0,0.00", "2428.79,0.00", "2428.80,0.00", "2428.81,0.00",
        "2826.64,29.83", "2826.65,29.83", "2826.66,29.84", "3751.04,168.49",
        "3751.05,168.49", "3751.06,168.50", "4664.67,374.06", "4664.68,374.06",
        "4664.69,374.06", "5000.02,466.28", "7000,1016.27"})
    void appliesProgressiveSlicesWithoutIntermediateRoundingAtEveryBracketBoundary(String base, String expected) {
        assertThat(IrrfCalculator.progressive(decimal(base), brackets)).isEqualByComparingTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"0,0,0.00", "4999.99,0,0.00", "5000,0,0.00", "5000.01,0,0.00",
        "6000,0,394.54", "6000,649.60,382.88", "7349.99,0,945.54", "7350,0,945.54",
        "7350.01,0,945.55", "7607.20,0,1016.27", "20000,988.07,4319.55"})
    void appliesReductionToTaxableIncomeBeforeDeductionsAndMatchesRevenueExamples(
            String gross, String inss, String expected) {
        assertThat(calculate(gross, inss).amount()).isEqualByComparingTo(expected);
    }

    @Test
    void choosesSimplifiedOrInssDeductionWithoutAddingBoth() {
        var simplified = calculate("6000", "500");
        assertThat(simplified.deductionMethod()).isEqualTo(DeductionMethod.SIMPLIFIED);
        assertThat(simplified.appliedDeduction()).isEqualByComparingTo("607.20");
        assertThat(simplified.calculationBase()).isEqualByComparingTo("5392.80");
        var legal = calculate("6000", "649.60");
        assertThat(legal.deductionMethod()).isEqualTo(DeductionMethod.LEGAL_INSS);
        assertThat(legal.calculationBase()).isEqualByComparingTo("5350.40");
        assertThat(legal.taxBeforeReduction()).isEqualByComparingTo("562.63");
        assertThat(legal.reduction()).isEqualByComparingTo("179.75");
        assertThat(calculate("6000", "607.20").deductionMethod()).isEqualTo(DeductionMethod.LEGAL_INSS);
    }

    @ParameterizedTest
    @CsvSource({"5027.91,9.99,0.00", "5027.93,10.00,0.00", "5027.96,10.01,10.01"})
    void waivesSmallMonthlyWithholdingAfterReduction(String gross, String taxAfterReduction, String withheld) {
        var result = calculate(gross, "0");
        assertThat(result.taxAfterReduction()).isEqualByComparingTo(taxAfterReduction);
        assertThat(result.amount()).isEqualByComparingTo(withheld);
    }

    @Test
    void limitsNegativeIncomeAndDeductionsToZeroTaxBase() {
        assertThat(calculate("-15", "0").taxableIncome()).isEqualByComparingTo("0.00");
        var result = calculate("100", "200");
        assertThat(result.calculationBase()).isEqualByComparingTo("0.00");
        assertThat(result.amount()).isEqualByComparingTo("0.00");
    }

    private IrrfCalculation calculate(String gross, String inss) {
        var table = mock(IrrfTable.class);
        when(table.getVersion()).thenReturn("RFB_2026_LAWS_15191_15270");
        when(table.getEffectiveFrom()).thenReturn(LocalDate.of(2026, 1, 1));
        when(table.getEffectiveUntil()).thenReturn(LocalDate.of(2026, 12, 31));
        when(table.getSource()).thenReturn("https://www.gov.br/receitafederal/pt-br/assuntos/meu-imposto-de-renda/tabelas/2026");
        when(table.getBrackets()).thenReturn(brackets);
        when(table.parameters()).thenReturn(new IrrfTable.Parameters(decimal("607.20"), decimal("5000.00"),
            decimal("312.89"), decimal("7350.00"), decimal("978.62"), decimal("0.133145"), decimal("10.00")));
        return new IrrfCalculator(null).calculate(decimal(gross), decimal(inss), LocalDate.of(2026, 11, 30), table);
    }

    private static IrrfTable.Bracket bracket(String upper, String rate, String deduction) {
        return new IrrfTable.Bracket(upper == null ? null : decimal(upper), decimal(rate), decimal(deduction));
    }

    private static BigDecimal decimal(String value) {
        return new BigDecimal(value);
    }
}
