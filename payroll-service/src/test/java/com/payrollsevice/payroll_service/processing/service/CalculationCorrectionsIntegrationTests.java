package com.payrollsevice.payroll_service.processing.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.RestClient;

import com.payrollsevice.payroll_service.attendanceSummary.model.AttendanceSummary;
import com.payrollsevice.payroll_service.attendanceSummary.repository.AttendanceSummaryRepository;
import com.payrollsevice.payroll_service.outbox.model.PayrollClosedMessage;
import com.payrollsevice.payroll_service.outbox.repository.PayrollOutboxRepository;
import com.payrollsevice.payroll_service.payslip.document.PayslipDocumentDispatcher;
import com.payrollsevice.payroll_service.payslip.dto.PayslipDtos;
import com.payrollsevice.payroll_service.payslip.repository.PayslipRepository;
import com.payrollsevice.payroll_service.personnel.PersonnelClient;
import com.payrollsevice.payroll_service.processing.dto.PayrollDtos;
import com.payrollsevice.payroll_service.processing.dto.PayrollDtos.CalculationRequest;
import com.payrollsevice.payroll_service.processing.dto.PayrollDtos.CorrectionRequest;
import com.payrollsevice.payroll_service.processing.model.Payroll;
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
class CalculationCorrectionsIntegrationTests {
    @LocalServerPort private int port;
    @MockitoBean private PersonnelClient personnelClient;
    @MockitoBean private JwtDecoder jwtDecoder;
    @MockitoBean private RabbitTemplate rabbit;
    @Autowired private RegularPayrollCalculator calculator;
    @Autowired private PayrollService payrollService;
    @Autowired private PayrollClosedConsumer consumer;
    @Autowired private PayslipDocumentDispatcher documents;
    @Autowired private PayrollRepository payrolls;
    @Autowired private PayrollCalculationRepository calculations;
    @Autowired private PayslipRepository payslips;
    @Autowired private PayrollOutboxRepository outbox;
    @Autowired private AttendanceSummaryRepository attendance;
    @Autowired private RubricRepository rubrics;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JsonMapper json;
    @Autowired private DataSource dataSource;

    @Test
    void correctionKeepsOldPayslipsInputsAndReplayWhilePublishingNewCurrentValues() {
        var fixture = fixture();
        var originalPreview = calculator.preview(fixture.id(), fixture.request(), fixture.principal());
        var original = calculator.calculate(fixture.id(), fixture.request(), fixture.principal());
        var originalSnapshot = calculator.snapshot(fixture.id(), fixture.principal());
        fixture.contracts().forEach(id -> jdbc.update("UPDATE tb_attendance_summary SET overtime_minutes = 120 WHERE contract_id = ?", id));
        var changed = withPaymentDate(fixture.request(), LocalDate.of(2026, 12, 5));
        var request = new CorrectionRequest("  Correct overtime minutes  ", 1, changed);
        var result = client(fixture.principal()).post().uri("/payroll/{id}/calculation-corrections", fixture.id())
            .body(request).retrieve().body(PayslipDtos.Response[].class);
        assertThat(result).hasSize(2).allSatisfy(value -> {
            assertThat(value.revision()).isEqualTo(2);
            assertThat(value.current()).isTrue();
            assertThat(value.totalEarnings()).isEqualByComparingTo("6090.00");
        });
        assertThat(result).extracting(PayslipDtos.Response::id).doesNotContainAnyElementsOf(original.stream().map(PayslipDtos.Response::id).toList());
        var history = client(fixture.principal()).get().uri("/payroll/{id}/calculation-revisions", fixture.id())
            .retrieve().toEntity(PayrollDtos.RevisionSummary[].class);
        assertThat(history.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(history.getBody()).extracting(PayrollDtos.RevisionSummary::revision).containsExactly(1, 2);
        assertThat(history.getBody()[1].reason()).isEqualTo("Correct overtime minutes");
        assertThat(history.getBody()[1].actor()).isEqualTo(fixture.principal().getSubject());
        var previous = client(fixture.principal()).get().uri("/payroll/{id}/calculation-revisions/1", fixture.id())
            .retrieve().body(PayrollDtos.RevisionResponse.class);
        assertThat(previous.snapshot()).isEqualTo(originalSnapshot);
        assertThat(previous.payslips()).allSatisfy(value -> assertThat(value.current()).isFalse());
        for (var old : original) {
            var stillReadable = client(fixture.principal()).get().uri("/payslip/{id}", old.id())
                .retrieve().body(PayslipDtos.Response.class);
            assertThat(stillReadable.revision()).isEqualTo(1);
            assertThat(stillReadable.current()).isFalse();
            assertThat(stillReadable.items()).usingRecursiveComparison()
                .withComparatorForType(BigDecimal::compareTo, BigDecimal.class).isEqualTo(old.items());
            assertThat(stillReadable.netPay()).isEqualByComparingTo(old.netPay());
        }
        assertThat(calculator.replayRevision(fixture.id(), 1, fixture.principal())).isEqualTo(originalPreview);
        assertThat(calculator.snapshot(fixture.id(), fixture.principal()).parameters()).isEqualTo(changed);
        assertThat(calculator.replay(fixture.id(), fixture.principal())).allSatisfy(value ->
            assertThat(value.totalEarnings()).isEqualByComparingTo("6090.00"));
        assertThat(payrolls.findById(fixture.id()).orElseThrow().getCalculationRevision()).isEqualTo(2);
        assertThat(payslips.findByPayrollId(fixture.id())).hasSize(2);
        assertThat(payslips.findByPayrollIdAndRevision(fixture.id(), 1)).hasSize(2);
        var page = json.readTree(client(fixture.principal()).get().uri("/payslip?size=1&page=0")
            .retrieve().body(String.class));
        assertThat(page.path("page").path("totalElements").asInt()).isEqualTo(2);
        assertThat(page.path("content").get(0).path("revision").asInt()).isEqualTo(2);
        assertThat(page.path("content").get(0).path("current").asBoolean()).isTrue();
        assertThat(outbox.findByPayrollId(fixture.id())).isEmpty();
        // Several superseded revisions must coexist without violating active-contract or IRRF keys.
        calculator.correct(fixture.id(), new CorrectionRequest("Confirm point correction", 2, changed), fixture.principal());
        assertThat(calculator.revisions(fixture.id(), fixture.principal())).hasSize(3);
        assertThat(payslips.findByPayrollId(fixture.id())).allSatisfy(value -> assertThat(value.getRevision()).isEqualTo(3));
    }

    @Test
    void closingReportsSummariesAndDocumentRequestsUseOnlyTheCurrentRevision() {
        var fixture = fixture();
        calculator.calculate(fixture.id(), fixture.request(), fixture.principal());
        fixture.contracts().forEach(id -> jdbc.update("UPDATE tb_attendance_summary SET absence_minutes = 60 WHERE contract_id = ?", id));
        var corrected = calculator.correct(fixture.id(), correction(fixture, 1), fixture.principal());
        payrollService.close(fixture.id(), fixture.principal());
        var event = outbox.findByPayrollId(fixture.id()).getFirst();
        consumer.consume(json.writeValueAsString(new PayrollClosedMessage(event.getId(), event.getEventType(),
            event.getOccurredAt(), event.getPayload())));
        BigDecimal expected = corrected.stream().map(PayslipDtos.Response::netPay).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(payrollService.findFinanceReport(fixture.id(), fixture.principal()).totalNetPay()).isEqualByComparingTo(expected);
        assertThat(payrollService.findFinanceReport(fixture.id(), fixture.principal()).entries()).hasSize(2);
        assertThat(payrollService.findSummary(fixture.id(), fixture.principal()).orElseThrow().payslipCount()).isEqualTo(2);
        assertThat(payrollService.findSummary(fixture.id(), fixture.principal()).orElseThrow().netPay()).isEqualByComparingTo(expected);
        doAnswer(invocation -> {
            CorrelationData correlation = invocation.getArgument(3);
            correlation.getFuture().complete(new CorrelationData.Confirm(true, null));
            return null;
        }).when(rabbit).convertAndSend(anyString(), anyString(), anyString(), any(CorrelationData.class));
        documents.enqueue(fixture.id(), fixture.principal());
        var sent = ArgumentCaptor.forClass(String.class);
        verify(rabbit, times(2)).convertAndSend(anyString(), anyString(), sent.capture(), any(CorrelationData.class));
        assertThat(sent.getAllValues()).containsExactlyInAnyOrderElementsOf(corrected.stream().map(value -> value.id().toString()).toList());
        assertThat(status(fixture, correction(fixture, 2), client(fixture.principal()))).isEqualTo(409);
    }

    @Test
    void validatesReasonExpectedRevisionAndNestedCalculationWithoutWriting() {
        var fixture = fixture();
        calculator.calculate(fixture.id(), fixture.request(), fixture.principal());
        var before = calculator.snapshot(fixture.id(), fixture.principal());
        for (var invalid : List.of(new CorrectionRequest(" ", 1, fixture.request()),
                new CorrectionRequest("x".repeat(1001), 1, fixture.request()),
                new CorrectionRequest("Reason", null, fixture.request()), new CorrectionRequest("Reason", 0, fixture.request()),
                new CorrectionRequest("Reason", 1, null))) {
            assertThat(status(fixture, invalid, client(fixture.principal()))).isEqualTo(400);
        }
        assertThat(status(fixture, correction(fixture, 999), client(fixture.principal()))).isEqualTo(409);
        assertThat(calculator.snapshot(fixture.id(), fixture.principal())).isEqualTo(before);
        assertThat(calculator.revisions(fixture.id(), fixture.principal())).hasSize(1);
    }

    @Test
    void draftClosedAndLegacyPayrollsCannotBeCorrected() {
        var fixture = fixture();
        assertThat(status(fixture, correction(fixture, 1), client(fixture.principal()))).isEqualTo(409);
        var legacy = payrolls.findById(fixture.id()).orElseThrow();
        legacy.setStatus(PayrollStatus.CALCULATED);
        legacy.setCalculationRevision(1);
        legacy = payrolls.saveAndFlush(legacy);
        assertThat(status(fixture, correction(fixture, 1), client(fixture.principal()))).isEqualTo(409);
        assertThat(calculations.existsByPayrollId(fixture.id())).isFalse();
        legacy.setStatus(PayrollStatus.CLOSED);
        payrolls.saveAndFlush(legacy);
        assertThat(status(fixture, correction(fixture, 1), client(fixture.principal()))).isEqualTo(409);
    }

    @Test
    void deniedCorrectionAndHistoryRequestsPreserveAllRevisions() {
        var fixture = fixture();
        calculator.calculate(fixture.id(), fixture.request(), fixture.principal());
        assertThat(status(fixture, correction(fixture, 1), RestClient.create("http://127.0.0.1:" + port))).isEqualTo(401);
        String invalid = UUID.randomUUID().toString();
        when(jwtDecoder.decode(invalid)).thenThrow(new BadJwtException("Invalid test token"));
        var invalidClient = RestClient.builder().baseUrl("http://127.0.0.1:" + port)
            .defaultHeaders(headers -> headers.setBearerAuth(invalid)).build();
        assertThat(status(fixture, correction(fixture, 1), invalidClient)).isEqualTo(401);
        for (var denied : List.of(principal(fixture.companyId(), "HR"), principal(UUID.randomUUID(), "FINANCE"))) {
            var http = client(denied);
            assertThat(status(fixture, correction(fixture, 1), http)).isEqualTo(403);
            for (var route : List.of("calculation-revisions", "calculation-revisions/1", "calculation-revisions/1/replay")) {
                assertThat(http.get().uri("/payroll/{id}/" + route, fixture.id())
                    .<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(403);
            }
        }
        for (var route : List.of("calculation-revisions", "calculation-revisions/1", "calculation-revisions/1/replay")) {
            assertThat(RestClient.create("http://127.0.0.1:" + port).get().uri("/payroll/{id}/" + route, fixture.id())
                .<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(401);
        }
        var http = client(fixture.principal());
        assertThat(http.get().uri("/payroll/{id}/calculation-revisions/999", fixture.id())
            .<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(404);
        assertThat(calculator.revisions(fixture.id(), fixture.principal())).hasSize(1);
        assertThat(payslips.findByPayrollId(fixture.id())).hasSize(2);
    }

    @Test
    void supersededPaymentMonthsDoNotBlockAnotherCurrentPayroll() {
        var fixture = fixture();
        calculator.calculate(fixture.id(), fixture.request(), fixture.principal());
        calculator.correct(fixture.id(), new CorrectionRequest("Pay next month", 1,
            withPaymentDate(fixture.request(), LocalDate.of(2026, 12, 5))), fixture.principal());
        var other = additionalPayroll(fixture);
        assertThat(calculator.calculate(other, fixture.request(), fixture.principal())).hasSize(2);
        // The newly occupied November payment blocks moving the original payroll back to that month.
        var otherPayroll = payrolls.findById(other).orElseThrow();
        assertThat(otherPayroll.getCalculationRevision()).isEqualTo(1);
        assertThat(status(fixture, correction(fixture, 2), client(fixture.principal()))).isEqualTo(422);
    }

    @Test
    @EnabledIfSystemProperty(named = "payroll.test.require-postgres", matches = "true")
    void concurrentCorrectionsRequireTheSameExpectedRevisionToSucceedOnlyOnce() throws Exception {
        var fixture = fixture();
        calculator.calculate(fixture.id(), fixture.request(), fixture.principal());
        var http = client(fixture.principal());
        assertThat(concurrently(() -> status(fixture, correction(fixture, 1), http),
            () -> status(fixture, correction(fixture, 1), http))).containsExactlyInAnyOrder(200, 409);
        assertThat(calculator.revisions(fixture.id(), fixture.principal())).hasSize(2);
        assertThat(payslips.findByPayrollId(fixture.id())).hasSize(2);
        assertThat(payslips.findByPayrollIdAndRevision(fixture.id(), 1)).hasSize(2);
    }

    @Test
    @EnabledIfSystemProperty(named = "payroll.test.require-postgres", matches = "true")
    void correctionAndClosingAreSerializedWithoutChangingAClosedPayroll() throws Exception {
        var fixture = fixture();
        calculator.calculate(fixture.id(), fixture.request(), fixture.principal());
        var http = client(fixture.principal());
        var statuses = concurrently(() -> status(fixture, correction(fixture, 1), http), () -> http.post()
            .uri("/payroll/{id}/close", fixture.id()).<Integer>exchange((sent, response) -> response.getStatusCode().value()));
        assertThat(statuses.get(0)).isIn(200, 409);
        assertThat(statuses.get(1)).isEqualTo(200);
        var payroll = payrolls.findById(fixture.id()).orElseThrow();
        assertThat(payroll.getStatus()).isEqualTo(PayrollStatus.CLOSED);
        assertThat(payroll.getCalculationRevision()).isEqualTo(statuses.get(0) == 200 ? 2 : 1);
        assertThat(outbox.findByPayrollId(fixture.id())).hasSize(1);
        assertThat(payslips.findByPayrollId(fixture.id())).hasSize(2);
    }

    @Test
    @EnabledIfSystemProperty(named = "payroll.test.require-postgres", matches = "true")
    void failedSecondPayslipRollsBackSupersessionSnapshotAndRevisionCounter() {
        var fixture = fixture();
        var original = calculator.calculate(fixture.id(), fixture.request(), fixture.principal());
        var before = calculator.snapshot(fixture.id(), fixture.principal());
        long version = payrolls.findById(fixture.id()).orElseThrow().getVersion();
        String constraint = "ck_correction_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.execute("ALTER TABLE tb_payslip ADD CONSTRAINT " + constraint
            + " CHECK (revision = 1 OR contract_id <> '" + fixture.contracts().getLast() + "')");
        try {
            assertThatThrownBy(() -> calculator.correct(fixture.id(), correction(fixture, 1), fixture.principal()))
                .isInstanceOf(DataIntegrityViolationException.class);
            assertThat(calculator.snapshot(fixture.id(), fixture.principal())).isEqualTo(before);
            assertThat(calculator.revisions(fixture.id(), fixture.principal())).hasSize(1);
            assertThat(payslips.findByPayrollId(fixture.id())).extracting(value -> value.getId())
                .containsExactlyInAnyOrderElementsOf(original.stream().map(PayslipDtos.Response::id).toList());
            var payroll = payrolls.findById(fixture.id()).orElseThrow();
            assertThat(payroll.getCalculationRevision()).isEqualTo(1);
            assertThat(payroll.getVersion()).isEqualTo(version);
            assertThat(payroll.getStatus()).isEqualTo(PayrollStatus.CALCULATED);
        } finally {
            jdbc.execute("ALTER TABLE tb_payslip DROP CONSTRAINT " + constraint);
        }
        assertThat(calculator.correct(fixture.id(), correction(fixture, 1), fixture.principal())).hasSize(2);
    }

    @Test
    @EnabledIfSystemProperty(named = "payroll.test.require-postgres", matches = "true")
    void migrationPreservesV9SnapshotsAndPayslipsAsRevisionOne() {
        var fixture = fixture();
        calculator.calculate(fixture.id(), fixture.request(), fixture.principal());
        String payload = json.writeValueAsString(calculator.snapshot(fixture.id(), fixture.principal()));
        String personnel = json.writeValueAsString(payrolls.findById(fixture.id()).orElseThrow().getSnapshotPayload());
        String schema = "correction_upgrade_" + UUID.randomUUID().toString().replace("-", "");
        UUID oldPayroll = UUID.randomUUID();
        UUID oldPayslip = UUID.randomUUID();
        try {
            Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).target("9").load().migrate();
            jdbc.update("INSERT INTO " + schema + ".tb_payroll (id,version,company_id,period,type,status,snapshot_captured_at,snapshot_payload) "
                + "VALUES (?,0,?,DATE '2026-11-01','REGULAR','CALCULATED',CURRENT_TIMESTAMP,CAST(? AS JSONB))",
                oldPayroll, fixture.companyId(), personnel);
            jdbc.update("INSERT INTO " + schema + ".tb_payroll_calculation VALUES (?,CAST(? AS JSONB))", oldPayroll, payload);
            jdbc.update("INSERT INTO " + schema + ".tb_payslip (id,payroll_id,contract_id,applied_base_salary,total_earnings,total_deductions,net_pay) "
                + "VALUES (?,?,?,1200,1200,50,1150)", oldPayslip, oldPayroll, UUID.randomUUID());
            Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).target("10").load().migrate();
            assertThat(jdbc.queryForObject("SELECT snapshot = CAST(? AS JSONB) FROM " + schema
                + ".tb_payroll_calculation WHERE payroll_id = ? AND revision = 1", Boolean.class, payload, oldPayroll)).isTrue();
            assertThat(jdbc.queryForObject("SELECT calculation_revision FROM " + schema + ".tb_payroll WHERE id = ?",
                Integer.class, oldPayroll)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT net_pay FROM " + schema + ".tb_payslip WHERE id = ?",
                BigDecimal.class, oldPayslip)).isEqualByComparingTo("1150.00");
            assertThat(jdbc.queryForObject("SELECT is_current FROM " + schema + ".tb_payslip WHERE id = ?", Boolean.class, oldPayslip)).isTrue();
        } finally {
            jdbc.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }

    private List<Integer> concurrently(Callable<Integer> first, Callable<Integer> second) throws Exception {
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var tasks = List.of(first, second).stream().map(action -> executor.submit(() -> {
                ready.countDown();
                if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Test barrier timed out");
                return action.call();
            })).toList();
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            return List.of(tasks.get(0).get(30, TimeUnit.SECONDS), tasks.get(1).get(30, TimeUnit.SECONDS));
        }
    }

    private int status(Fixture fixture, CorrectionRequest request, RestClient http) {
        return http.post().uri("/payroll/{id}/calculation-corrections", fixture.id()).body(request)
            .exchange((sent, response) -> response.getStatusCode().value());
    }

    private CorrectionRequest correction(Fixture fixture, int expected) {
        return new CorrectionRequest("Correct attendance", expected, fixture.request());
    }

    private CalculationRequest withPaymentDate(CalculationRequest request, LocalDate date) {
        return new CalculationRequest(request.salaryRubricId(), request.overtimeRubricId(), request.absenceRubricId(),
            request.inssRubricId(), request.irrfRubricId(), date, request.overtimeMultiplier());
    }

    private UUID additionalPayroll(Fixture original) {
        var period = YearMonth.of(2026, 10);
        var contracts = payrolls.findById(original.id()).orElseThrow().getSnapshotPayload().contracts().stream()
            .map(value -> new Payroll.Snapshot.Contract(value.contractId(), value.employeeId(), value.employeeName(), value.registrationNumber(),
                period.atDay(1), null, period.atDay(1), period.atEndOfMonth(), 200,
                List.of(new Payroll.Snapshot.SalaryPeriod(period.atDay(1), period.atEndOfMonth(), new BigDecimal("6000.00"))))).toList();
        return savePayroll(original.companyId(), period, contracts);
    }

    private Fixture fixture() {
        UUID company = UUID.randomUUID();
        var period = YearMonth.of(2026, 11);
        var contracts = java.util.stream.IntStream.range(0, 2).mapToObj(index -> new Payroll.Snapshot.Contract(
            UUID.randomUUID(), UUID.randomUUID(), "Test Employee " + index, "00" + index, period.atDay(1), null,
            period.atDay(1), period.atEndOfMonth(), 200,
            List.of(new Payroll.Snapshot.SalaryPeriod(period.atDay(1), period.atEndOfMonth(), new BigDecimal("6000.00"))))).toList();
        UUID id = savePayroll(company, period, contracts);
        var request = new CalculationRequest(rubric(company, "SALARY", RubricType.EARNING, true),
            rubric(company, "OVERTIME", RubricType.EARNING, true), rubric(company, "ABSENCE", RubricType.DEDUCTION, true),
            rubric(company, "INSS", RubricType.DEDUCTION, false), rubric(company, "IRRF", RubricType.DEDUCTION, false),
            period.atEndOfMonth(), new BigDecimal("1.50"));
        return new Fixture(id, company, contracts.stream().map(Payroll.Snapshot.Contract::contractId).toList(), request,
            principal(company, "FINANCE"));
    }

    private UUID savePayroll(UUID company, YearMonth period, List<Payroll.Snapshot.Contract> contracts) {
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
            attendance.saveAndFlush(summary);
        }
        return payroll.getId();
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
