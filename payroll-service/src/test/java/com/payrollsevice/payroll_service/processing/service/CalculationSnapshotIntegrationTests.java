package com.payrollsevice.payroll_service.processing.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.RestClient;

import com.payrollsevice.payroll_service.attendanceSummary.model.AttendanceSummary;
import com.payrollsevice.payroll_service.attendanceSummary.repository.AttendanceSummaryRepository;
import com.payrollsevice.payroll_service.payslip.dto.PayslipDtos;
import com.payrollsevice.payroll_service.payslip.repository.PayslipRepository;
import com.payrollsevice.payroll_service.personnel.PersonnelClient;
import com.payrollsevice.payroll_service.processing.dto.PayrollDtos.CalculationRequest;
import com.payrollsevice.payroll_service.processing.model.CalculationSnapshot;
import com.payrollsevice.payroll_service.processing.model.Payroll;
import com.payrollsevice.payroll_service.processing.model.PayrollCalculation;
import com.payrollsevice.payroll_service.processing.model.PayrollStatus;
import com.payrollsevice.payroll_service.processing.model.PayrollType;
import com.payrollsevice.payroll_service.processing.repository.PayrollCalculationRepository;
import com.payrollsevice.payroll_service.processing.repository.PayrollRepository;
import com.payrollsevice.payroll_service.rubric.model.Rubric;
import com.payrollsevice.payroll_service.rubric.model.RubricType;
import com.payrollsevice.payroll_service.rubric.repository.RubricRepository;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class CalculationSnapshotIntegrationTests {
    @LocalServerPort private int port;
    @MockitoBean private PersonnelClient personnelClient;
    @MockitoBean private JwtDecoder jwtDecoder;
    @MockitoBean private RabbitTemplate rabbit;
    @Autowired private RegularPayrollCalculator calculator;
    @Autowired private PayrollService payrollService;
    @Autowired private PayrollRepository payrolls;
    @Autowired private PayrollCalculationRepository calculations;
    @Autowired private PayslipRepository payslips;
    @Autowired private AttendanceSummaryRepository attendance;
    @Autowired private RubricRepository rubrics;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JsonMapper json;

    @Test
    void definitiveCalculationCapturesAllInputsButPreviewDoesNotPersistThem() {
        var fixture = fixture(2);
        var preview = calculator.preview(fixture.id(), fixture.request(), fixture.principal());
        assertThat(preview.getFirst().totalEarnings()).isEqualByComparingTo("6410.25");
        assertThat(calculations.existsByPayrollId(fixture.id())).isFalse();
        assertThat(payslips.findByPayrollId(fixture.id())).isEmpty();
        var result = calculator.calculate(fixture.id(), fixture.request(), fixture.principal());
        var response = client(fixture.principal()).get().uri("/payroll/{id}/calculation-snapshot", fixture.id())
            .retrieve().toEntity(CalculationSnapshot.class);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        var snapshot = response.getBody();
        assertThat(snapshot.algorithmVersion()).isEqualTo("REGULAR_V1");
        assertThat(snapshot.capturedAt()).isNotNull();
        assertThat(snapshot.parameters()).isEqualTo(fixture.request());
        assertThat(snapshot.parameters().overtimeMultiplier()).isEqualByComparingTo("1.75");
        assertThat(snapshot.personnel().contracts()).hasSize(2);
        assertThat(snapshot.personnel().contracts().getFirst().salaryPeriods()).hasSize(2);
        assertThat(snapshot.attendance()).hasSize(2).allSatisfy(value -> {
            assertThat(value.workedMinutes()).isEqualTo(12000);
            assertThat(value.overtimeMinutes()).isEqualTo(120);
            assertThat(value.absenceMinutes()).isEqualTo(60);
        });
        assertThat(snapshot.rubrics()).hasSize(5);
        assertThat(snapshot.rubrics().getFirst().subjectToFgts()).isTrue();
        assertThat(snapshot.inssTable().brackets()).hasSize(4);
        assertThat(snapshot.irrfTable().brackets()).hasSize(5);
        assertThat(snapshot.fgtsRule().rate()).isEqualByComparingTo("0.08");
        assertThat(result).hasSize(preview.size());
        assertThat(calculator.replay(fixture.id(), fixture.principal())).isEqualTo(preview);
    }

    @Test
    void replayUsesOnlyPersistedInputsAfterAttendanceRubricAndTaxRuleChanges() {
        var fixture = fixture(2);
        var original = calculator.preview(fixture.id(), fixture.request(), fixture.principal());
        var saved = calculator.calculate(fixture.id(), fixture.request(), fixture.principal());
        payrollService.close(fixture.id(), fixture.principal());
        var snapshot = calculator.snapshot(fixture.id(), fixture.principal());
        var payrollVersion = payrolls.findById(fixture.id()).orElseThrow().getVersion();
        clearInvocations(personnelClient, rabbit);
        // Remove mutable attendance and change every applied rubric, including descriptions and incidences.
        fixture.contracts().forEach(id -> jdbc.update("DELETE FROM tb_attendance_summary WHERE contract_id = ?", id));
        jdbc.update("UPDATE tb_rubric SET description = 'Changed after calculation', subject_to_inss = false, "
            + "subject_to_irrf = false, subject_to_fgts = false WHERE company_id = ?", fixture.companyId());
        try {
            jdbc.update("UPDATE tb_inss_table SET effective_until = DATE '2026-10-31'");
            jdbc.update("UPDATE tb_irrf_table SET effective_until = DATE '2026-10-31'");
            jdbc.update("UPDATE tb_fgts_rule SET rate = 0.075");
            var response = client(fixture.principal()).get().uri("/payroll/{id}/calculation-replay", fixture.id())
                .retrieve().toEntity(PayslipDtos.Preview[].class);
            assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
            assertThat(response.getBody()).containsExactlyElementsOf(original);
            // Detached JSON round-trip is sufficient to recalculate, without Spring, repositories or saved totals.
            var detached = json.readValue(json.writeValueAsString(snapshot), CalculationSnapshot.class);
            assertThat(RegularPayrollCalculationV1.calculate(detached)).isEqualTo(original);
            assertThat(calculator.snapshot(fixture.id(), fixture.principal())).isEqualTo(snapshot);
            assertThat(payrolls.findById(fixture.id()).orElseThrow().getVersion()).isEqualTo(payrollVersion);
            assertThat(payslips.findByPayrollId(fixture.id())).extracting(value -> value.getId())
                .containsExactlyInAnyOrderElementsOf(saved.stream().map(PayslipDtos.Response::id).toList());
            assertThat(payrollService.findFinanceReport(fixture.id(), fixture.principal()).totalNetPay())
                .isEqualByComparingTo(original.stream().map(PayslipDtos.Preview::netPay).reduce(BigDecimal.ZERO, BigDecimal::add));
            verifyNoInteractions(personnelClient, rabbit);
        } finally {
            jdbc.update("UPDATE tb_inss_table SET effective_until = DATE '2026-12-31'");
            jdbc.update("UPDATE tb_irrf_table SET effective_until = DATE '2026-12-31'");
            jdbc.update("UPDATE tb_fgts_rule SET rate = 0.08");
        }
    }

    @Test
    void deniedHistoryRequestsCannotReadOrChangeTheSnapshot() {
        var fixture = fixture(1);
        calculator.calculate(fixture.id(), fixture.request(), fixture.principal());
        var before = calculator.snapshot(fixture.id(), fixture.principal());
        for (var route : List.of("calculation-snapshot", "calculation-replay")) {
            assertThat(RestClient.create("http://127.0.0.1:" + port).get()
                .uri("/payroll/{id}/" + route, fixture.id())
                .<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(401);
            for (var denied : List.of(principal(fixture.companyId(), "HR"), principal(UUID.randomUUID(), "FINANCE"))) {
                assertThat(client(denied).get().uri("/payroll/{id}/" + route, fixture.id())
                    .<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(403);
            }
            assertThat(client(fixture.principal()).head().uri("/payroll/{id}/" + route, fixture.id())
                .retrieve().toBodilessEntity().getHeaders().getCacheControl()).isEqualTo("no-store");
            assertThat(client(fixture.principal()).get().uri("/payroll/{id}/" + route, UUID.randomUUID())
                .<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(404);
            assertThat(client(fixture.principal()).post().uri("/payroll/{id}/" + route, fixture.id())
                .<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(403);
        }
        assertThat(calculator.snapshot(fixture.id(), fixture.principal())).isEqualTo(before);
    }

    @Test
    void oldPayrollsDoNotReceiveInventedHistoricalInputs() {
        var fixture = fixture(1);
        var payroll = payrolls.findById(fixture.id()).orElseThrow();
        payroll.setStatus(PayrollStatus.CLOSED);
        payrolls.saveAndFlush(payroll);
        for (var route : List.of("calculation-snapshot", "calculation-replay")) {
            assertThat(client(fixture.principal()).get().uri("/payroll/{id}/" + route, fixture.id())
                .<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(409);
        }
        assertThat(calculations.existsByPayrollId(fixture.id())).isFalse();
    }

    @Test
    void unknownAlgorithmVersionFailsExplicitlyAndSnapshotCannotBeOverwrittenThroughJpa() {
        var fixture = fixture(1);
        calculator.calculate(fixture.id(), fixture.request(), fixture.principal());
        var before = calculator.snapshot(fixture.id(), fixture.principal());
        var unknown = new CalculationSnapshot("REGULAR_UNKNOWN", before.capturedAt(), before.companyId(), before.period(),
            before.type(), before.personnel(), before.parameters(), before.attendance(), before.rubrics(),
            before.inssTable(), before.irrfTable(), before.fgtsRule());
        assertThatThrownBy(() -> RegularPayrollCalculationV1.calculate(unknown)).hasMessageContaining("409");
        calculations.saveAndFlush(new PayrollCalculation(fixture.id(), unknown));
        assertThat(calculator.snapshot(fixture.id(), fixture.principal())).isEqualTo(before);
    }

    @Test
    void emptyPayrollStillHasAReproducibleCalculationRecord() {
        var fixture = fixture(0);
        assertThat(calculator.calculate(fixture.id(), fixture.request(), fixture.principal())).isEmpty();
        assertThat(calculator.snapshot(fixture.id(), fixture.principal()).personnel().contracts()).isEmpty();
        assertThat(calculator.replay(fixture.id(), fixture.principal())).isEmpty();
        assertThat(payrolls.findById(fixture.id()).orElseThrow().getStatus()).isEqualTo(PayrollStatus.CALCULATED);
    }

    @Test
    @EnabledIfSystemProperty(named = "payroll.test.require-postgres", matches = "true")
    void postgresStoresNativeJsonbAndRollsBackSnapshotAndPayslipsTogether() {
        var fixture = fixture(2);
        String constraint = "ck_snapshot_reject_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.execute("ALTER TABLE tb_payslip ADD CONSTRAINT " + constraint
            + " CHECK (contract_id <> '" + fixture.contracts().getLast() + "')");
        try {
            assertThatThrownBy(() -> calculator.calculate(fixture.id(), fixture.request(), fixture.principal()))
                .isInstanceOf(DataIntegrityViolationException.class);
            assertThat(calculations.existsByPayrollId(fixture.id())).isFalse();
            assertThat(payslips.findByPayrollId(fixture.id())).isEmpty();
            assertThat(payrolls.findById(fixture.id()).orElseThrow().getStatus()).isEqualTo(PayrollStatus.DRAFT);
        } finally {
            jdbc.execute("ALTER TABLE tb_payslip DROP CONSTRAINT " + constraint);
        }
        calculator.calculate(fixture.id(), fixture.request(), fixture.principal());
        assertThat(jdbc.queryForObject("SELECT pg_typeof(snapshot)::text FROM tb_payroll_calculation WHERE payroll_id = ?",
            String.class, fixture.id())).isEqualTo("jsonb");
        assertThat(jdbc.queryForObject("SELECT snapshot ->> 'algorithmVersion' FROM tb_payroll_calculation WHERE payroll_id = ?",
            String.class, fixture.id())).isEqualTo("REGULAR_V1");
        assertThat(calculator.replay(fixture.id(), fixture.principal())).hasSize(2);
    }

    private Fixture fixture(int count) {
        UUID company = UUID.randomUUID();
        var period = YearMonth.of(2026, 11);
        var contracts = java.util.stream.IntStream.range(0, count).mapToObj(index -> {
            var salaries = List.of(new Payroll.Snapshot.SalaryPeriod(period.atDay(1), period.atDay(15), new BigDecimal("6000.00")),
                new Payroll.Snapshot.SalaryPeriod(period.atDay(16), period.atEndOfMonth(), new BigDecimal("6600.00")));
            return new Payroll.Snapshot.Contract(UUID.randomUUID(), UUID.randomUUID(), "Test Employee " + index,
                "00" + index, period.atDay(1), null, period.atDay(1), period.atEndOfMonth(), 200, salaries);
        }).toList();
        var payroll = new Payroll();
        payroll.setCompanyId(company);
        payroll.setPeriod(period.atDay(1));
        payroll.setType(PayrollType.REGULAR);
        payroll.setSnapshotCapturedAt(Instant.now());
        payroll.setSnapshotPayload(new Payroll.Snapshot(contracts));
        payrolls.saveAndFlush(payroll);
        for (var contract : contracts) {
            var summary = new AttendanceSummary();
            summary.setCompanyId(company);
            summary.setContractId(contract.contractId());
            summary.setPeriod(period.atDay(1));
            summary.setWorkedMinutes(12000);
            summary.setOvertimeMinutes(120);
            summary.setAbsenceMinutes(60);
            attendance.saveAndFlush(summary);
        }
        var request = new CalculationRequest(rubric(company, "SALARY", RubricType.EARNING, true),
            rubric(company, "OVERTIME", RubricType.EARNING, true), rubric(company, "ABSENCE", RubricType.DEDUCTION, true),
            rubric(company, "INSS", RubricType.DEDUCTION, false), rubric(company, "IRRF", RubricType.DEDUCTION, false),
            period.atEndOfMonth(), new BigDecimal("1.75"));
        return new Fixture(payroll.getId(), company, contracts.stream().map(Payroll.Snapshot.Contract::contractId).toList(),
            request, principal(company, "FINANCE"));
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
            .claim("realm_access", Map.of("roles", List.of(role))).claim("company_ids", List.of(company.toString())).build();
    }

    private RestClient client(Jwt principal) {
        when(jwtDecoder.decode(principal.getTokenValue())).thenReturn(principal);
        return RestClient.builder().baseUrl("http://127.0.0.1:" + port)
            .defaultHeaders(headers -> headers.setBearerAuth(principal.getTokenValue())).build();
    }

    private record Fixture(UUID id, UUID companyId, List<UUID> contracts, CalculationRequest request, Jwt principal) {}
}
