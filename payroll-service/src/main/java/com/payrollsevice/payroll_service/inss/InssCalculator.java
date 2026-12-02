package com.payrollsevice.payroll_service.inss;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class InssCalculator {
    private final InssTableRepository repository;

    public InssTable requireTable(LocalDate period) {
        var tables = repository.findByEffectiveFromLessThanEqualAndEffectiveUntilGreaterThanEqual(period, period);
        if (tables.size() != 1) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT,
                "Exactly one INSS table is required for competence " + period + ".");
        }
        return tables.getFirst();
    }

    public InssCalculation calculate(BigDecimal remuneration, InssTable table) {
        BigDecimal base = remuneration.max(BigDecimal.ZERO).setScale(2, RoundingMode.UNNECESSARY);
        BigDecimal capped = base.min(table.getBrackets().getLast().upperLimit());
        return new InssCalculation(table.getVersion(), table.getEffectiveFrom(), table.getEffectiveUntil(),
            table.getSource(), "TRUNCATE_EACH_BRACKET_2_DECIMALS", base, capped,
            progressive(capped, table.getBrackets()), table.getBrackets());
    }

    static BigDecimal progressive(BigDecimal base, List<InssTable.Bracket> brackets) {
        BigDecimal previous = BigDecimal.ZERO;
        BigDecimal total = BigDecimal.ZERO.setScale(2);
        for (var bracket : brackets) {
            if (bracket.upperLimit().compareTo(previous) <= 0
                    || bracket.rate().signum() <= 0 || bracket.rate().compareTo(BigDecimal.ONE) > 0) {
                throw new IllegalStateException("Invalid INSS bracket configuration.");
            }
            BigDecimal slice = base.min(bracket.upperLimit()).subtract(previous).max(BigDecimal.ZERO);
            total = total.add(slice.multiply(bracket.rate()).setScale(2, RoundingMode.DOWN));
            previous = bracket.upperLimit();
        }
        return total;
    }
}
