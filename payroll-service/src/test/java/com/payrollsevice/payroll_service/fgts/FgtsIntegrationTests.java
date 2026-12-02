package com.payrollsevice.payroll_service.fgts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import com.payrollsevice.payroll_service.attendanceSummary.model.AttendanceSummary;
import com.payrollsevice.payroll_service.attendanceSummary.repository.AttendanceSummaryRepository;
import com.payrollsevice.payroll_service.payslip.dto.PayslipDtos;
import com.payrollsevice.payroll_service.payslip.model.Payslip;
import com.payrollsevice.payroll_service.payslip.repository.PayslipRepository;
import com.payrollsevice.payroll_service.personnel.PersonnelClient;
import com.payrollsevice.payroll_service.processing.dto.PayrollDtos.CalculationRequest;
import com.payrollsevice.payroll_service.processing.model.Payroll;
import com.payrollsevice.payroll_service.processing.model.PayrollStatus;
import com.payrollsevice.payroll_service.processing.model.PayrollType;
import com.payrollsevice.payroll_service.processing.repository.PayrollRepository;
import com.payrollsevice.payroll_service.processing.service.RegularPayrollCalculator;
import com.payrollsevice.payroll_service.rubric.model.Rubric;
import com.payrollsevice.payroll_service.rubric.model.RubricType;
import com.payrollsevice.payroll_service.rubric.repository.RubricRepository;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class FgtsIntegrationTests {
    private static final String RULE = "FGTS_CLT_2026_LAW_8036_ART_15";
    @LocalServerPort private int port;
    @MockitoBean private PersonnelClient personnelClient;
    @MockitoBean private JwtDecoder jwtDecoder;
    @MockitoBean private RabbitTemplate rabbit;
    @Autowired private RegularPayrollCalculator calculator;
    @Autowired private FgtsCalculator fgts;
    @Autowired private PayrollRepository payrolls;
    @Autowired private PayslipRepository payslips;
    @Autowired private AttendanceSummaryRepository attendance;
    @Autowired private RubricRepository rubrics;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void httpPreviewAndDefinitiveCalculationPersistEmployerChargeWithoutChangingNetPay() {
        var fixture = fixture("6000.00", 1);
        var http = client(fixture.principal());
        var preview = http.post().uri("/payroll/{id}/calculation-preview", fixture.id()).body(fixture.request())
            .retrieve().body(PayslipDtos.Preview[].class)[0];
        assertThat(payslips.findByPayrollId(fixture.id())).isEmpty();
        assertThat(payrolls.findById(fixture.id()).orElseThrow().getStatus()).isEqualTo(PayrollStatus.DRAFT);
        assertThat(preview.fgtsCalculation().remunerationBase()).isEqualByComparingTo("6000.00");
        assertThat(preview.fgtsCalculation().rate()).isEqualByComparingTo("0.08");
        assertThat(preview.fgtsCalculation().amount()).isEqualByComparingTo("480.00");
        assertThat(preview.totalEarnings()).isEqualByComparingTo("6000.00");
        assertThat(preview.totalDeductions()).isEqualByComparingTo("1026.61");
        assertThat(preview.netPay()).isEqualByComparingTo("4973.39");
        assertThat(preview.items()).hasSize(3); // Salary, INSS and IRRF; FGTS is not a deduction item.
        var result = http.post().uri("/payroll/{id}/calculate", fixture.id()).body(fixture.request())
            .retrieve().body(PayslipDtos.Response[].class)[0];
        var saved = http.get().uri("/payslip/{id}", result.id()).retrieve().body(PayslipDtos.Response.class);
        assertThat(saved.fgtsCalculation()).isEqualTo(preview.fgtsCalculation());
        assertThat(saved.fgtsCalculation().ruleVersion()).isEqualTo(RULE);
        assertThat(saved.fgtsCalculation().competence()).isEqualTo(LocalDate.of(2026, 11, 1));
        assertThat(saved.netPay()).isEqualByComparingTo(preview.netPay());
        assertThat(saved.totalDeductions()).isEqualByComparingTo(preview.totalDeductions());
        // Replacing the current rule cannot rewrite the persisted historical evidence.
        try {
            jdbc.update("UPDATE tb_fgts_rule SET rate = 0.075 WHERE version = ?", RULE);
            assertThat(payslips.findById(result.id()).orElseThrow().getFgtsCalculation()).isEqualTo(preview.fgtsCalculation());
        } finally {
            jdbc.update("UPDATE tb_fgts_rule SET rate = 0.08 WHERE version = ?", RULE);
        }
    }

    @Test
    void usesProportionalSalaryOvertimeAndAbsencesAsFgtsBase() {
        var fixture = fixture("3000.00", 16);
        jdbc.update("UPDATE tb_attendance_summary SET overtime_minutes = 120, absence_minutes = 60 WHERE contract_id = ?",
            fixture.contractId());
        var preview = calculator.preview(fixture.id(), fixture.request(), fixture.principal()).getFirst();
        assertThat(preview.appliedBaseSalary()).isEqualByComparingTo("1500.00");
        assertThat(preview.totalEarnings()).isEqualByComparingTo("1545.00");
        assertThat(preview.fgtsCalculation().remunerationBase()).isEqualByComparingTo("1530.00");
        assertThat(preview.fgtsCalculation().amount()).isEqualByComparingTo("122.40");
    }

    @Test
    void changingFgtsIncidencesDoesNotAffectInssIrrfOrEmployeeTotals() {
        var fixture = fixture("6000.00", 1);
        jdbc.update("UPDATE tb_attendance_summary SET overtime_minutes = 120, absence_minutes = 60 WHERE contract_id = ?",
            fixture.contractId());
        var normal = calculator.preview(fixture.id(), fixture.request(), fixture.principal()).getFirst();
        assertThat(normal.fgtsCalculation().remunerationBase()).isEqualByComparingTo("6060.00");
        jdbc.update("UPDATE tb_rubric SET subject_to_fgts = false WHERE id = ?", fixture.request().salaryRubricId());
        var changed = calculator.preview(fixture.id(), fixture.request(), fixture.principal()).getFirst();
        assertThat(changed.fgtsCalculation().remunerationBase()).isEqualByComparingTo("60.00");
        assertThat(changed.fgtsCalculation().amount()).isEqualByComparingTo("4.80");
        assertThat(changed.inssCalculation()).isEqualTo(normal.inssCalculation());
        assertThat(changed.irrfCalculation()).isEqualTo(normal.irrfCalculation());
        assertThat(changed.totalEarnings()).isEqualByComparingTo(normal.totalEarnings());
        assertThat(changed.totalDeductions()).isEqualByComparingTo(normal.totalDeductions());
        assertThat(changed.netPay()).isEqualByComparingTo(normal.netPay());
        assertThat(changed.items()).isEqualTo(normal.items());
    }

    @Test
    void excludesNonIncidentAbsenceAndClampsNegativeBase() {
        var fixture = fixture("6000.00", 1);
        jdbc.update("UPDATE tb_attendance_summary SET absence_minutes = 60 WHERE contract_id = ?", fixture.contractId());
        jdbc.update("UPDATE tb_rubric SET subject_to_fgts = false WHERE id = ?", fixture.request().absenceRubricId());
        assertThat(calculator.preview(fixture.id(), fixture.request(), fixture.principal()).getFirst()
            .fgtsCalculation().remunerationBase()).isEqualByComparingTo("6000.00");
        jdbc.update("UPDATE tb_rubric SET subject_to_fgts = false WHERE id = ?", fixture.request().salaryRubricId());
        jdbc.update("UPDATE tb_rubric SET subject_to_fgts = true WHERE id = ?", fixture.request().absenceRubricId());
        var zero = calculator.calculate(fixture.id(), fixture.request(), fixture.principal()).getFirst();
        assertThat(zero.fgtsCalculation().remunerationBase()).isEqualByComparingTo("0.00");
        assertThat(zero.fgtsCalculation().amount()).isEqualByComparingTo("0.00");
    }

    @Test
    void doesNotCapFgtsAtTheInssCeiling() {
        var fixture = fixture("20000.00", 1);
        var result = calculator.calculate(fixture.id(), fixture.request(), fixture.principal()).getFirst();
        assertThat(result.inssCalculation().contributionBase()).isEqualByComparingTo("8475.55");
        assertThat(result.fgtsCalculation().remunerationBase()).isEqualByComparingTo("20000.00");
        assertThat(result.fgtsCalculation().amount()).isEqualByComparingTo("1600.00");
    }

    @Test
    void selectsFgtsByCompetenceRatherThanPaymentDate() {
        var fixture = fixture("6000.00", 1);
        var request = new CalculationRequest(fixture.request().salaryRubricId(), fixture.request().overtimeRubricId(),
            fixture.request().absenceRubricId(), fixture.request().inssRubricId(), fixture.request().irrfRubricId(),
            LocalDate.of(2026, 12, 5), fixture.request().overtimeMultiplier());
        var preview = calculator.preview(fixture.id(), request, fixture.principal()).getFirst();
        assertThat(preview.fgtsCalculation().competence()).isEqualTo(LocalDate.of(2026, 11, 1));
        assertThat(preview.irrfCalculation().paymentDate()).isEqualTo(LocalDate.of(2026, 12, 5));
        assertThat(fgts.requireRule(LocalDate.of(2026, 1, 1)).getVersion()).isEqualTo(RULE);
        assertThat(fgts.requireRule(LocalDate.of(2026, 12, 1)).getVersion()).isEqualTo(RULE);
        assertThatThrownBy(() -> fgts.requireRule(LocalDate.of(2025, 12, 1)))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("422");
        assertThatThrownBy(() -> fgts.requireRule(LocalDate.of(2027, 1, 1)))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("422");
    }

    @Test
    void missingRuleRejectsTheCalculationWithoutPartialWrites() {
        var fixture = fixture("6000.00", 1);
        try {
            jdbc.update("UPDATE tb_fgts_rule SET effective_until = DATE '2026-10-31' WHERE version = ?", RULE);
            assertThatThrownBy(() -> calculator.calculate(fixture.id(), fixture.request(), fixture.principal()))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("FGTS rule");
            assertDraftWithoutPayslips(fixture);
        } finally {
            jdbc.update("UPDATE tb_fgts_rule SET effective_until = DATE '2026-12-31' WHERE version = ?", RULE);
        }
    }

    @Test
    void manualPayslipsDoNotReceiveFabricatedFgtsEvidence() {
        var fixture = fixture("6000.00", 1);
        var legacy = new Payslip();
        legacy.setPayroll(payrolls.findById(fixture.id()).orElseThrow());
        legacy.setContractId(fixture.contractId());
        legacy.setAppliedBaseSalary(new BigDecimal("6000.00"));
        legacy.setTotalEarnings(new BigDecimal("6000.00"));
        legacy.setTotalDeductions(BigDecimal.ZERO);
        legacy.setNetPay(new BigDecimal("6000.00"));
        payslips.saveAndFlush(legacy);
        var response = client(fixture.principal()).get().uri("/payslip/{id}", legacy.getId())
            .retrieve().body(PayslipDtos.Response.class);
        assertThat(response.fgtsCalculation()).isNull();
        assertThat(response.netPay()).isEqualByComparingTo("6000.00");
    }

    @Test
    void deniedRequestsDoNotPersistChargesOrChangePayrollState() {
        var fixture = fixture("6000.00", 1);
        for (var route : List.of("calculation-preview", "calculate")) {
            assertThat(RestClient.create("http://127.0.0.1:" + port).post()
                .uri("/payroll/{id}/" + route, fixture.id()).body(fixture.request())
                .<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(401);
            for (var forbidden : List.of(principal(fixture.companyId(), "HR"), principal(UUID.randomUUID(), "FINANCE"))) {
                assertThat(client(forbidden).post().uri("/payroll/{id}/" + route, fixture.id()).body(fixture.request())
                    .<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(403);
            }
        }
        assertDraftWithoutPayslips(fixture);
    }

    @Test
    @EnabledIfSystemProperty(named = "payroll.test.require-postgres", matches = "true")
    void persistsNativeJsonbWithTheAppliedBaseRateAndAmount() {
        var fixture = fixture("1734.99", 1);
        var result = calculator.calculate(fixture.id(), fixture.request(), fixture.principal()).getFirst();
        assertThat(jdbc.queryForObject("SELECT pg_typeof(fgts_calculation)::text FROM tb_payslip WHERE id = ?",
            String.class, result.id())).isEqualTo("jsonb");
        assertThat(jdbc.queryForObject("SELECT fgts_calculation ->> 'ruleVersion' FROM tb_payslip WHERE id = ?",
            String.class, result.id())).isEqualTo(RULE);
        assertThat(jdbc.queryForObject("SELECT fgts_calculation ->> 'amount' FROM tb_payslip WHERE id = ?",
            String.class, result.id())).isEqualTo("138.79");
        assertThat(result.fgtsCalculation().rate()).isEqualByComparingTo("0.08");
        assertThat(result.fgtsCalculation().remunerationBase()).isEqualByComparingTo("1734.99");
    }

    private void assertDraftWithoutPayslips(Fixture fixture) {
        assertThat(payslips.findByPayrollId(fixture.id())).isEmpty();
        assertThat(payrolls.findById(fixture.id()).orElseThrow().getStatus()).isEqualTo(PayrollStatus.DRAFT);
    }

    private Fixture fixture(String salary, int firstDay) {
        UUID company = UUID.randomUUID();
        UUID contract = UUID.randomUUID();
        var period = YearMonth.of(2026, 11);
        var start = period.atDay(firstDay);
        var payroll = new Payroll();
        payroll.setCompanyId(company);
        payroll.setPeriod(period.atDay(1));
        payroll.setType(PayrollType.REGULAR);
        payroll.setSnapshotCapturedAt(Instant.now());
        payroll.setSnapshotPayload(new Payroll.Snapshot(List.of(new Payroll.Snapshot.Contract(contract, UUID.randomUUID(),
            "Test Employee", "001", start, null, start, period.atEndOfMonth(), 200,
            List.of(new Payroll.Snapshot.SalaryPeriod(start, period.atEndOfMonth(), new BigDecimal(salary)))))));
        payrolls.saveAndFlush(payroll);
        var summary = new AttendanceSummary();
        summary.setCompanyId(company);
        summary.setContractId(contract);
        summary.setPeriod(period.atDay(1));
        attendance.saveAndFlush(summary);
        var request = new CalculationRequest(rubric(company, "SALARY", RubricType.EARNING, true),
            rubric(company, "OVERTIME", RubricType.EARNING, true), rubric(company, "ABSENCE", RubricType.DEDUCTION, true),
            rubric(company, "INSS", RubricType.DEDUCTION, false), rubric(company, "IRRF", RubricType.DEDUCTION, false),
            period.atEndOfMonth(), new BigDecimal("1.50"));
        return new Fixture(payroll.getId(), company, contract, request, principal(company, "FINANCE"));
    }

    private UUID rubric(UUID company, String code, RubricType type, boolean incidence) {
        var rubric = new Rubric();
        rubric.setCompanyId(company);
        rubric.setCode(code);
        rubric.setDescription(code);
        rubric.setType(type);
        rubric.setSubjectToInss(incidence);
        rubric.setSubjectToIrrf(incidence);
        rubric.setSubjectToFgts(incidence);
        return rubrics.saveAndFlush(rubric).getId();
    }

    private Jwt principal(UUID company, String role) {
        return Jwt.withTokenValue(UUID.randomUUID().toString()).header("alg", "RS256").subject("test-finance")
            .claim("realm_access", Map.of("roles", List.of(role)))
            .claim("company_ids", List.of(company.toString())).build();
    }

    private RestClient client(Jwt principal) {
        when(jwtDecoder.decode(principal.getTokenValue())).thenReturn(principal);
        return RestClient.builder().baseUrl("http://127.0.0.1:" + port)
            .defaultHeaders(headers -> headers.setBearerAuth(principal.getTokenValue())).build();
    }

    private record Fixture(UUID id, UUID companyId, UUID contractId, CalculationRequest request, Jwt principal) {}
}
