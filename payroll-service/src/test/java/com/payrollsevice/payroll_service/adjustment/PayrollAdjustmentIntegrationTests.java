package com.payrollsevice.payroll_service.adjustment;
import com.payrollsevice.payroll_service.payslip.document.PayslipDocumentWorker;
import com.payrollsevice.payroll_service.payslip.document.PayslipDocumentRepository;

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
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.RestClient;

import com.payrollsevice.payroll_service.attendanceSummary.model.AttendanceSummary;
import com.payrollsevice.payroll_service.attendanceSummary.repository.AttendanceSummaryRepository;
import com.payrollsevice.payroll_service.outbox.model.PayrollClosedMessage;
import com.payrollsevice.payroll_service.outbox.repository.PayrollOutboxRepository;
import com.payrollsevice.payroll_service.payslip.repository.PayslipRepository;
import com.payrollsevice.payroll_service.personnel.PersonnelClient;
import com.payrollsevice.payroll_service.processing.dto.PayrollDtos.CalculationRequest;
import com.payrollsevice.payroll_service.processing.model.Payroll;
import com.payrollsevice.payroll_service.processing.model.PayrollStatus;
import com.payrollsevice.payroll_service.processing.model.PayrollType;
import com.payrollsevice.payroll_service.processing.repository.PayrollRepository;
import com.payrollsevice.payroll_service.rubric.model.Rubric;
import com.payrollsevice.payroll_service.rubric.model.RubricType;
import com.payrollsevice.payroll_service.rubric.repository.RubricRepository;
import com.payrollsevice.payroll_service.processing.service.RegularPayrollCalculator;
import com.payrollsevice.payroll_service.processing.service.PayrollService;
import com.payrollsevice.payroll_service.processing.service.PayrollClosedConsumer;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class PayrollAdjustmentIntegrationTests {
    @LocalServerPort private int port;
    @MockitoBean private PersonnelClient personnelClient;
    @MockitoBean private JwtDecoder jwtDecoder;
    @MockitoBean private RabbitTemplate rabbit;
    @Autowired private RegularPayrollCalculator calculator;
    @Autowired private PayrollService payrollService;
    @Autowired private PayrollClosedConsumer consumer;
    @Autowired private PayrollRepository payrolls;
    @Autowired private PayslipRepository payslips;
    @Autowired private PayrollOutboxRepository outbox;
    @Autowired private AttendanceSummaryRepository attendance;
    @Autowired private RubricRepository rubrics;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JsonMapper json;

    @Autowired private PayrollAdjustmentService service;
    @Autowired private PayrollAdjustmentRepository adjustments;
    @Autowired private PayslipDocumentWorker worker;
    @Autowired private PayslipDocumentRepository pdfs;

    @Test
    void recordsCumulativeDifferencesWhilePreservingOriginalFinancialRecords() {
        var f = closed();
        var root = payrolls.findById(f.id()).orElseThrow();
        var snapshot = calculator.snapshot(f.id(), f.principal());
        var report = payrollService.findFinanceReport(f.id(), f.principal());
        var receipts = json.writeValueAsString(calculator.revision(f.id(), 1, f.principal()).payslips());
        var event = outbox.findByPayrollId(f.id()).getFirst();
        consumer.consume(json.writeValueAsString(new PayrollClosedMessage(event.getId(), event.getEventType(), event.getOccurredAt(), event.getPayload())));
        var summary = payrollService.findSummary(f.id(), f.principal()).orElseThrow();
        var receipt = payslips.findByPayrollId(f.id()).getFirst();
        worker.generate(receipt.getId().toString());
        byte[] pdf = pdfs.findById(receipt.getId()).orElseThrow().getPdf();
        var http = client(f.principal());
        var preview = http.post().uri("/payroll/{id}/adjustments/preview", f.id()).body(request(f, 0))
            .retrieve().toEntity(AdjustmentDtos.Preview.class);
        assertThat(preview.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(adjustments.findByPayrollIdOrderBySequenceAsc(f.id())).isEmpty();
        var result = http.post().uri("/payroll/{id}/adjustments", f.id()).body(request(f, 0)).retrieve().toEntity(AdjustmentDtos.Response.class);
        assertThat(result.getStatusCode().value()).isEqualTo(201);
        assertThat(result.getHeaders().getLocation().getPath()).endsWith("/adjustments/1");
        var first = result.getBody();
        assertThat(first.snapshot()).isEqualTo(preview.getBody().snapshot());
        assertThat(first.metadata().reason()).isEqualTo("Reconcile closed payroll");
        assertThat(first.metadata().actor()).isEqualTo("test-finance");
        assertThat(first.snapshot().totals().payable()).isEqualByComparingTo("100.00");
        assertThat(first.snapshot().totals().recoverable()).isEqualByComparingTo("50.00");
        assertThat(first.snapshot().totals().netDifference()).isEqualByComparingTo("50.00");
        assertThat(service.find(f.id(), 1, f.principal())).isEqualTo(first);
        var second = service.create(f.id(), new AdjustmentDtos.Request("Further reconciliation", 1,
            List.of(new AdjustmentDtos.RevisedAmounts(f.contracts().getFirst(), new BigDecimal("6125.00"), new BigDecimal("1026.61")))), f.principal());
        assertThat(second.snapshot().totals().payable()).isEqualByComparingTo("25.00");
        assertThat(second.snapshot().lines().getFirst().before().totalEarnings()).isEqualByComparingTo("6100.00");
        assertThat(second.snapshot().lines().getFirst().original().totalEarnings()).isEqualByComparingTo("6000.00");
        var history = http.get().uri("/payroll/{id}/adjustments", f.id()).retrieve().toEntity(AdjustmentDtos.Summary[].class);
        assertThat(history.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(history.getBody()).extracting(AdjustmentDtos.Summary::sequence).containsExactly(1, 2);
        assertThat(http.get().uri("/payroll/{id}/adjustments/1", f.id()).retrieve().body(AdjustmentDtos.Response.class)).isEqualTo(first);
        assertThat(payrollService.findFinanceReport(f.id(), f.principal())).isEqualTo(report);
        assertThat(payrollService.findSummary(f.id(), f.principal()).orElseThrow()).isEqualTo(summary);
        assertThat(calculator.snapshot(f.id(), f.principal())).isEqualTo(snapshot);
        assertThat(json.writeValueAsString(calculator.revision(f.id(), 1, f.principal()).payslips())).isEqualTo(receipts);
        var after = payrolls.findById(f.id()).orElseThrow();
        assertThat(after.getVersion()).isEqualTo(root.getVersion());
        assertThat(after.getCalculationRevision()).isEqualTo(root.getCalculationRevision());
        assertThat(after.getStatus()).isEqualTo(PayrollStatus.CLOSED);
        assertThat(after.getSnapshotPayload()).isEqualTo(root.getSnapshotPayload());
        assertThat(pdfs.findById(receipt.getId()).orElseThrow().getPdf()).isEqualTo(pdf);
        assertThat(outbox.findByPayrollId(f.id())).hasSize(1);
        jdbc.update("UPDATE tb_attendance_summary SET absence_minutes = 60 WHERE contract_id = ?", f.contracts().getFirst());
        assertThat(service.find(f.id(), 1, f.principal())).isEqualTo(first);
    }

    @Test
    void rejectsInvalidRequestsStaleSequencesAndForeignContractsWithoutWriting() {
        var f = closed();
        var http = client(f.principal());
        var lines = request(f, 0).lines();
        for (var invalid : List.of(new AdjustmentDtos.Request(" ", 0, lines),
                new AdjustmentDtos.Request("x".repeat(1001), 0, lines), new AdjustmentDtos.Request("Reason", null, lines),
                new AdjustmentDtos.Request("Reason", -1, lines), new AdjustmentDtos.Request("Reason", 0, List.of()),
                new AdjustmentDtos.Request("Reason", 0, java.util.Arrays.asList((AdjustmentDtos.RevisedAmounts) null)),
                new AdjustmentDtos.Request("Reason", 0, List.of(new AdjustmentDtos.RevisedAmounts(f.contracts().getFirst(), new BigDecimal("1.001"), BigDecimal.ZERO))),
                new AdjustmentDtos.Request("Reason", 0, List.of(new AdjustmentDtos.RevisedAmounts(f.contracts().getFirst(), new BigDecimal("-1"), BigDecimal.ZERO))))) {
            assertThat(status(f, invalid, http)).isEqualTo(400);
        }
        assertThat(status(f, request(f, 999), http)).isEqualTo(409);
        assertThat(status(f, new AdjustmentDtos.Request("Reason", 0, List.of(lines.getFirst(), lines.getFirst())), http)).isEqualTo(422);
        assertThat(status(f, new AdjustmentDtos.Request("Reason", 0, List.of(new AdjustmentDtos.RevisedAmounts(UUID.randomUUID(), BigDecimal.TEN, BigDecimal.ZERO))), http)).isEqualTo(422);
        assertThat(adjustments.findByPayrollIdOrderBySequenceAsc(f.id())).isEmpty();
        service.create(f.id(), request(f, 0), f.principal());
        assertThat(status(f, request(f, 0), http)).isEqualTo(409);
        assertThat(status(f, request(f, 1), http)).isEqualTo(422);
        assertThat(adjustments.findByPayrollIdOrderBySequenceAsc(f.id())).hasSize(1);
        assertThat(http.get().uri("/payroll/{id}/adjustments/999", f.id()).<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(404);
    }

    @Test
    void requiresClosedPayrollFinanceRoleAndCompanyForEveryRoute() {
        var draft = fixture();
        assertThat(status(draft, request(draft, 0), client(draft.principal()))).isEqualTo(409);
        calculator.calculate(draft.id(), draft.request(), draft.principal());
        assertThat(status(draft, request(draft, 0), client(draft.principal()))).isEqualTo(409);
        var f = closed();
        assertThat(status(f, request(f, 0), RestClient.create("http://127.0.0.1:" + port))).isEqualTo(401);
        for (var denied : List.of(principal(f.companyId(), "HR"), principal(UUID.randomUUID(), "FINANCE"))) {
            var http = client(denied);
            assertThat(status(f, request(f, 0), http)).isEqualTo(403);
            assertThat(http.post().uri("/payroll/{id}/adjustments/preview", f.id()).body(request(f, 0))
                .<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(403);
            for (var suffix : List.of("", "/1")) assertThat(http.get().uri("/payroll/{id}/adjustments" + suffix, f.id())
                .<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(403);
        }
        assertThat(client(f.principal()).delete().uri("/payroll/{id}/adjustments/1", f.id())
            .<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(403);
        assertThat(adjustments.findByPayrollIdOrderBySequenceAsc(f.id())).isEmpty();
    }

    @Test
    @EnabledIfSystemProperty(named = "payroll.test.require-postgres", matches = "true")
    void concurrentAdjustmentsRecordOnlyOneSequenceAndPersistJsonb() throws Exception {
        var f = closed();
        var http = client(f.principal());
        assertThat(concurrently(() -> status(f, request(f, 0), http), () -> status(f, request(f, 0), http))).containsExactlyInAnyOrder(201, 409);
        assertThat(adjustments.findByPayrollIdOrderBySequenceAsc(f.id())).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT jsonb_typeof(snapshot) FROM tb_payroll_adjustment WHERE payroll_id = ?", String.class, f.id())).isEqualTo("object");
        assertThat(jdbc.queryForObject("SELECT (snapshot->'totals'->>'payable')::numeric FROM tb_payroll_adjustment WHERE payroll_id = ?", BigDecimal.class, f.id())).isEqualByComparingTo("100.00");
    }

    @Test
    @EnabledIfSystemProperty(named = "payroll.test.require-postgres", matches = "true")
    void persistenceFailureRollsBackAndAllowsRetryWithSameSequence() {
        var f = closed();
        long version = payrolls.findById(f.id()).orElseThrow().getVersion();
        String constraint = "ck_adjustment_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.execute("ALTER TABLE tb_payroll_adjustment ADD CONSTRAINT " + constraint + " CHECK (payroll_id <> '" + f.id() + "')");
        try {
            assertThatThrownBy(() -> service.create(f.id(), request(f, 0), f.principal())).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(adjustments.findByPayrollIdOrderBySequenceAsc(f.id())).isEmpty();
            assertThat(payrolls.findById(f.id()).orElseThrow().getVersion()).isEqualTo(version);
            assertThat(payslips.findByPayrollId(f.id())).hasSize(2);
        } finally { jdbc.execute("ALTER TABLE tb_payroll_adjustment DROP CONSTRAINT " + constraint); }
        assertThat(service.create(f.id(), request(f, 0), f.principal()).metadata().sequence()).isEqualTo(1);
    }

    private Fixture closed() {
        var f = fixture();
        calculator.calculate(f.id(), f.request(), f.principal());
        payrollService.close(f.id(), f.principal());
        return f;
    }
    private AdjustmentDtos.Request request(Fixture f, int sequence) {
        return new AdjustmentDtos.Request("  Reconcile closed payroll  ", sequence, List.of(
            new AdjustmentDtos.RevisedAmounts(f.contracts().getFirst(), new BigDecimal("6100.00"), new BigDecimal("1026.61")),
            new AdjustmentDtos.RevisedAmounts(f.contracts().getLast(), new BigDecimal("6000.00"), new BigDecimal("1076.61"))));
    }
    private int status(Fixture f, AdjustmentDtos.Request request, RestClient http) {
        return http.post().uri("/payroll/{id}/adjustments", f.id()).body(request).exchange((sent, response) -> response.getStatusCode().value());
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
