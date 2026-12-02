package com.payrollsevice.payroll_service.inss;

import static org.assertj.core.api.Assertions.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.web.server.ResponseStatusException;
import com.payrollsevice.payroll_service.personnel.PersonnelClient;
import com.payrollsevice.payroll_service.processing.model.*;
import com.payrollsevice.payroll_service.processing.repository.PayrollRepository;
import com.payrollsevice.payroll_service.processing.service.RegularPayrollCalculator;
import com.payrollsevice.payroll_service.processing.dto.PayrollDtos.CalculationRequest;
import com.payrollsevice.payroll_service.payslip.repository.PayslipRepository;
import com.payrollsevice.payroll_service.attendanceSummary.model.AttendanceSummary;
import com.payrollsevice.payroll_service.attendanceSummary.repository.AttendanceSummaryRepository;
import com.payrollsevice.payroll_service.rubric.model.*;
import com.payrollsevice.payroll_service.rubric.repository.RubricRepository;

@SpringBootTest
@ActiveProfiles("test")
class InssIntegrationTests {
    @MockitoBean PersonnelClient personnel;
    @MockitoBean JwtDecoder decoder;
    @Autowired RegularPayrollCalculator calculator;
    @Autowired InssCalculator inss;
    @Autowired PayrollRepository payrolls;
    @Autowired PayslipRepository payslips;
    @Autowired AttendanceSummaryRepository attendance;
    @Autowired RubricRepository rubrics;

    @Test
    void previewAndCalculationPersistIdenticalTaxEvidenceWithoutPreviewWrites() {
        var fixture = fixture("3000.00", true, true, true);
        var preview = calculator.preview(fixture.payroll().getId(), fixture.request(), fixture.principal()).getFirst();
        assertThat(payslips.findByPayrollId(fixture.payroll().getId())).isEmpty();
        assertThat(preview.inssCalculation().remunerationBase()).isEqualByComparingTo("3030.00");
        assertThat(preview.inssCalculation().amount()).isEqualByComparingTo("252.18");
        assertThat(preview.totalDeductions()).isEqualByComparingTo("267.18");
        assertThat(preview.netPay()).isEqualByComparingTo("2777.82");
        var result = calculator.calculate(fixture.payroll().getId(), fixture.request(), fixture.principal()).getFirst();
        var saved = payslips.findById(result.id()).orElseThrow();
        assertThat(saved.getInssCalculation()).isEqualTo(preview.inssCalculation());
        assertThat(saved.getInssCalculation().tableVersion()).isEqualTo("MPS_MF_13_2026");
        assertThat(saved.getInssCalculation().brackets()).hasSize(4);
        assertThat(result.items()).filteredOn(item -> item.rubricId().equals(fixture.request().inssRubricId()))
            .singleElement().satisfies(item -> assertThat(item.amount()).isEqualByComparingTo("252.18"));
        assertThat(saved.getNetPay()).isEqualByComparingTo(preview.netPay());
    }

    @Test
    void capsContributionBaseAndHonorsIncidenceFlags() {
        var fixture = fixture("20000.00", true, false, false);
        var result = calculator.calculate(fixture.payroll().getId(), fixture.request(), fixture.principal()).getFirst();
        assertThat(result.inssCalculation().remunerationBase()).isEqualByComparingTo("20000.00");
        assertThat(result.inssCalculation().contributionBase()).isEqualByComparingTo("8475.55");
        assertThat(result.inssCalculation().amount()).isEqualByComparingTo("988.07");
    }

    @Test
    void rejectsCompetencesOutsideRegisteredValidity() {
        assertThat(inss.requireTable(LocalDate.of(2026, 1, 1)).getVersion()).isEqualTo("MPS_MF_13_2026");
        assertThat(inss.requireTable(LocalDate.of(2026, 12, 1)).getVersion()).isEqualTo("MPS_MF_13_2026");
        for (var period : List.of(LocalDate.of(2025, 12, 1), LocalDate.of(2027, 1, 1))) {
            assertThatThrownBy(() -> inss.requireTable(period)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("422");
        }
    }

    @Test
    void invalidInssRubricRollsBackCalculation() {
        var fixture = fixture("3000.00", true, true, true);
        var rubric = rubrics.findById(fixture.request().inssRubricId()).orElseThrow();
        rubric.setSubjectToInss(true);
        rubrics.saveAndFlush(rubric);
        assertThatThrownBy(() -> calculator.calculate(fixture.payroll().getId(), fixture.request(), fixture.principal()))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("422");
        assertThat(payslips.findByPayrollId(fixture.payroll().getId())).isEmpty();
        assertThat(payrolls.findById(fixture.payroll().getId()).orElseThrow().getStatus()).isEqualTo(PayrollStatus.DRAFT);
    }

    @Test
    void clampsNegativeTaxBaseToZero() {
        var fixture = fixture("3000.00", false, false, true);
        var result = calculator.calculate(fixture.payroll().getId(), fixture.request(), fixture.principal()).getFirst();
        assertThat(result.inssCalculation().remunerationBase()).isEqualByComparingTo("0.00");
        assertThat(result.inssCalculation().amount()).isEqualByComparingTo("0.00");
        assertThat(result.totalDeductions()).isEqualByComparingTo("15.00");
    }

    @Test
    void missingTableLeavesPayrollDraftWithoutPayslips() {
        var fixture = fixture("3000.00", true, true, true);
        fixture.payroll().setPeriod(LocalDate.of(2027, 1, 1));
        payrolls.saveAndFlush(fixture.payroll());
        assertThatThrownBy(() -> calculator.calculate(fixture.payroll().getId(), fixture.request(), fixture.principal()))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("422");
        assertThat(payslips.findByPayrollId(fixture.payroll().getId())).isEmpty();
        assertThat(payrolls.findById(fixture.payroll().getId()).orElseThrow().getStatus()).isEqualTo(PayrollStatus.DRAFT);
    }

    private Fixture fixture(String salary, boolean salaryIncidence, boolean overtimeIncidence, boolean absenceIncidence) {
        var company = UUID.randomUUID();
        var contract = UUID.randomUUID();
        var period = YearMonth.of(2026, 11);
        var payroll = new Payroll();
        payroll.setCompanyId(company);
        payroll.setPeriod(period.atDay(1));
        payroll.setType(PayrollType.REGULAR);
        payroll.setSnapshotCapturedAt(Instant.now());
        payroll.setSnapshotPayload(new Payroll.Snapshot(List.of(new Payroll.Snapshot.Contract(contract,
            UUID.randomUUID(), "Test Employee", "001", period.atDay(1), null, period.atDay(1), period.atEndOfMonth(),
            200, List.of(new Payroll.Snapshot.SalaryPeriod(period.atDay(1), period.atEndOfMonth(), new BigDecimal(salary)))))));
        payrolls.saveAndFlush(payroll);
        var summary = new AttendanceSummary();
        summary.setCompanyId(company);
        summary.setContractId(contract);
        summary.setPeriod(period.atDay(1));
        summary.setOvertimeMinutes(120);
        summary.setAbsenceMinutes(60);
        attendance.saveAndFlush(summary);
        var request = new CalculationRequest(rubric(company, "SALARY", RubricType.EARNING, salaryIncidence),
            rubric(company, "OVERTIME", RubricType.EARNING, overtimeIncidence),
            rubric(company, "ABSENCE", RubricType.DEDUCTION, absenceIncidence),
            rubric(company, "INSS", RubricType.DEDUCTION, false),
            rubric(company, "IRRF", RubricType.DEDUCTION, false), period.atEndOfMonth(), new BigDecimal("1.50"));
        var principal = Jwt.withTokenValue("test").header("alg", "RS256").subject("finance")
            .claim("company_ids", List.of(company.toString())).build();
        return new Fixture(payroll, request, principal);
    }

    private UUID rubric(UUID company, String code, RubricType type, boolean incidence) {
        var rubric = new Rubric();
        rubric.setCompanyId(company);
        rubric.setCode(code);
        rubric.setDescription(code);
        rubric.setType(type);
        rubric.setSubjectToInss(incidence);
        return rubrics.saveAndFlush(rubric).getId();
    }

    private record Fixture(Payroll payroll, CalculationRequest request, Jwt principal) {}
}
