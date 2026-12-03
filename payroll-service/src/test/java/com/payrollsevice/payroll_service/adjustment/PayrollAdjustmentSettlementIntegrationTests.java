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
class PayrollAdjustmentSettlementIntegrationTests {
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
    @Autowired private PayrollAdjustmentSettlementService settlements;
    @Autowired private PayrollAdjustmentSettlementRepository settlementRows;
    @Autowired private PayrollAdjustmentRepository adjustments;
    @Autowired private PayslipDocumentWorker worker;
    @Autowired private PayslipDocumentRepository pdfs;


    @Test
    void partialAndFullPaymentsKeepRecoveryBalancesAndOriginalFinancialHistoryIntact() {
        var f = adjusted();
        var adjustment = service.find(f.id(), 1, f.principal());
        var original = calculator.revision(f.id(), 1, f.principal());
        var root = payrolls.findById(f.id()).orElseThrow();
        var report = payrollService.findFinanceReport(f.id(), f.principal());
        var event = outbox.findByPayrollId(f.id()).getFirst();
        consumer.consume(json.writeValueAsString(new PayrollClosedMessage(event.getId(), event.getEventType(), event.getOccurredAt(), event.getPayload())));
        var summary = payrollService.findSummary(f.id(), f.principal()).orElseThrow();
        var receipt = payslips.findByPayrollId(f.id()).getFirst();
        worker.generate(receipt.getId().toString());
        var pdf = pdfs.findById(receipt.getId()).orElseThrow().getPdf();
        var http = client(f.principal());
        var initial = settlements.overview(f.id(), 1, f.principal());
        assertThat(initial.balances()).allSatisfy(line -> assertThat(line.status()).isEqualTo(SettlementDtos.Status.PENDING));
        var request = payment(f, "40.01");
        var response = http.post().uri(route(f)).body(request).retrieve().toEntity(SettlementDtos.Entry.class);
        assertThat(response.getStatusCode().value()).isEqualTo(201);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        var first = response.getBody();
        assertThat(response.getHeaders().getLocation().getPath()).endsWith("/settlements/" + first.id());
        assertThat(first.actor()).isEqualTo("test-finance");
        assertThat(first.reference()).isEqualTo("BANK-001");
        assertThat(first.recordedAt()).isNotNull();
        assertThat(first.direction()).isEqualTo(SettlementDtos.Direction.PAYABLE);
        assertThat(http.get().uri(response.getHeaders().getLocation()).retrieve().body(SettlementDtos.Entry.class)).isEqualTo(first);
        var partial = http.get().uri(route(f)).retrieve().toEntity(SettlementDtos.Overview.class);
        assertThat(partial.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(partial.getBody().totals().paid()).isEqualByComparingTo("40.01");
        assertThat(partial.getBody().totals().payableRemaining()).isEqualByComparingTo("59.99");
        assertThat(partial.getBody().totals().recoverableRemaining()).isEqualByComparingTo("50.00");
        assertThat(partial.getBody().balances().getFirst().status()).isEqualTo(SettlementDtos.Status.PARTIALLY_SETTLED);
        settlements.create(f.id(), 1, payment(f, "59.99"), f.principal());
        var recovery = new SettlementDtos.Request(UUID.randomUUID(), f.contracts().getLast(), new BigDecimal("50.00"), LocalDate.of(2026, 11, 30), "RECOVERY-001");
        assertThat(settlements.create(f.id(), 1, recovery, f.principal()).direction()).isEqualTo(SettlementDtos.Direction.RECOVERABLE);
        var completed = settlements.overview(f.id(), 1, f.principal());
        assertThat(completed.balances()).allSatisfy(line -> assertThat(line.status()).isEqualTo(SettlementDtos.Status.SETTLED));
        assertThat(completed.totals().paid()).isEqualByComparingTo("100.00");
        assertThat(completed.totals().recovered()).isEqualByComparingTo("50.00");
        assertThat(completed.totals().payableRemaining()).isZero();
        assertThat(completed.totals().recoverableRemaining()).isZero();
        assertThat(completed.history()).hasSize(3);
        assertThat(completed.history().getFirst()).isEqualTo(first);
        assertThat(status(f, payment(f, "0.01"), http)).isEqualTo(422);
        assertThat(service.find(f.id(), 1, f.principal())).isEqualTo(adjustment);
        assertThat(calculator.revision(f.id(), 1, f.principal())).isEqualTo(original);
        assertThat(payrollService.findFinanceReport(f.id(), f.principal())).isEqualTo(report);
        assertThat(payrollService.findSummary(f.id(), f.principal()).orElseThrow()).isEqualTo(summary);
        var after = payrolls.findById(f.id()).orElseThrow();
        assertThat(after.getVersion()).isEqualTo(root.getVersion());
        assertThat(after.getStatus()).isEqualTo(root.getStatus());
        assertThat(after.getCalculationRevision()).isEqualTo(root.getCalculationRevision());
        assertThat(pdfs.findById(receipt.getId()).orElseThrow().getPdf()).isEqualTo(pdf);
        assertThat(outbox.findByPayrollId(f.id())).hasSize(1);
        // A later adjustment is a separate obligation and never resets prior settlements.
        service.create(f.id(), new AdjustmentDtos.Request("Further difference", 1, List.of(new AdjustmentDtos.RevisedAmounts(
            f.contracts().getFirst(), new BigDecimal("6125.00"), new BigDecimal("1026.61")))), f.principal());
        assertThat(settlements.overview(f.id(), 2, f.principal()).totals().payableRemaining()).isEqualByComparingTo("25.00");
        assertThat(settlements.overview(f.id(), 1, f.principal())).isEqualTo(completed);
    }

    @Test
    void retriesReturnOriginalRecordAndConflictingReuseCannotChangeHistory() {
        var f = adjusted();
        var request = payment(f, "100.00");
        var first = settlements.create(f.id(), 1, request, f.principal());
        var http = client(f.principal());
        var retry = http.post().uri(route(f)).body(request).retrieve().body(SettlementDtos.Entry.class);
        assertThat(retry).isEqualTo(first);
        var changed = new SettlementDtos.Request(request.requestId(), request.contractId(), new BigDecimal("99.00"), request.settledOn(), request.reference());
        assertThat(status(f, changed, http)).isEqualTo(409);
        assertThat(settlements.overview(f.id(), 1, f.principal()).history()).containsExactly(first);
    }

    @Test
    void validatesInputAndRejectsOverpaymentForeignContractsAndZeroNetAdjustments() {
        var f = adjusted();
        var http = client(f.principal());
        var good = payment(f, "10.00");
        for (var invalid : List.of(
                new SettlementDtos.Request(null, good.contractId(), good.amount(), good.settledOn(), good.reference()),
                new SettlementDtos.Request(good.requestId(), null, good.amount(), good.settledOn(), good.reference()),
                new SettlementDtos.Request(good.requestId(), good.contractId(), null, good.settledOn(), good.reference()),
                new SettlementDtos.Request(good.requestId(), good.contractId(), BigDecimal.ZERO, good.settledOn(), good.reference()),
                new SettlementDtos.Request(good.requestId(), good.contractId(), new BigDecimal("-1"), good.settledOn(), good.reference()),
                new SettlementDtos.Request(good.requestId(), good.contractId(), new BigDecimal("0.001"), good.settledOn(), good.reference()),
                new SettlementDtos.Request(good.requestId(), good.contractId(), good.amount(), null, good.reference()),
                new SettlementDtos.Request(good.requestId(), good.contractId(), good.amount(), LocalDate.now().plusDays(1), good.reference()),
                new SettlementDtos.Request(good.requestId(), good.contractId(), good.amount(), good.settledOn(), " "),
                new SettlementDtos.Request(good.requestId(), good.contractId(), good.amount(), good.settledOn(), "x".repeat(256)))) {
            assertThat(status(f, invalid, http)).isEqualTo(400);
        }
        assertThat(status(f, payment(f, "100.01"), http)).isEqualTo(422);
        var foreign = new SettlementDtos.Request(UUID.randomUUID(), UUID.randomUUID(), BigDecimal.ONE, good.settledOn(), "REF");
        assertThat(status(f, foreign, http)).isEqualTo(422);
        assertThat(http.post().uri("/payroll/{id}/adjustments/999/settlements", f.id()).body(good)
            .<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(404);
        assertThat(http.get().uri(route(f) + "/" + UUID.randomUUID()).<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(404);
        service.create(f.id(), new AdjustmentDtos.Request("Reclassification", 1, List.of(new AdjustmentDtos.RevisedAmounts(
            f.contracts().getFirst(), new BigDecimal("6110.00"), new BigDecimal("1036.61")))), f.principal());
        assertThat(settlements.overview(f.id(), 2, f.principal()).balances().getFirst().status()).isEqualTo(SettlementDtos.Status.NO_BALANCE);
        assertThat(http.post().uri("/payroll/{id}/adjustments/2/settlements", f.id()).body(good)
            .<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(422);
        assertThat(settlements.overview(f.id(), 1, f.principal()).history()).isEmpty();
    }

    @Test
    void everyRouteRequiresAuthenticationFinanceAndTheActualPayrollCompany() {
        var f = adjusted();
        var entry = settlements.create(f.id(), 1, payment(f, "10.00"), f.principal());
        var anonymous = RestClient.create("http://127.0.0.1:" + port);
        String invalid = UUID.randomUUID().toString();
        when(jwtDecoder.decode(invalid)).thenThrow(new BadJwtException("Invalid token"));
        var invalidClient = RestClient.builder().baseUrl("http://127.0.0.1:" + port).defaultHeaders(h -> h.setBearerAuth(invalid)).build();
        for (var http : List.of(anonymous, invalidClient)) {
            assertThat(status(f, payment(f, "1.00"), http)).isEqualTo(401);
            for (var suffix : List.of("", "/" + entry.id())) assertThat(http.get().uri(route(f) + suffix)
                .<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(401);
        }
        for (var principal : List.of(principal(f.companyId(), "HR"), principal(UUID.randomUUID(), "FINANCE"))) {
            var http = client(principal);
            assertThat(status(f, payment(f, "1.00"), http)).isEqualTo(403);
            for (var suffix : List.of("", "/" + entry.id())) assertThat(http.get().uri(route(f) + suffix)
                .<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(403);
        }
        var http = client(f.principal());
        assertThat(http.delete().uri(route(f) + "/" + entry.id()).<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(403);
        assertThat(http.put().uri(route(f) + "/" + entry.id()).body(payment(f, "1.00"))
            .<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(403);
        // An ID belonging to another adjustment cannot be read through this parent.
        var other = adjusted();
        assertThat(client(other.principal()).get().uri(route(other) + "/" + entry.id())
            .<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(404);
        assertThat(settlements.overview(f.id(), 1, f.principal()).history()).containsExactly(entry);
    }

    @Test
    @EnabledIfSystemProperty(named = "payroll.test.require-postgres", matches = "true")
    void concurrentPaymentsCannotExceedTheRemainingBalance() throws Exception {
        var f = adjusted();
        var http = client(f.principal());
        assertThat(concurrently(() -> status(f, payment(f, "80.00"), http), () -> status(f, payment(f, "80.00"), http)))
            .containsExactlyInAnyOrder(201, 422);
        var result = settlements.overview(f.id(), 1, f.principal());
        assertThat(result.history()).hasSize(1);
        assertThat(result.totals().paid()).isEqualByComparingTo("80.00");
        assertThat(result.totals().payableRemaining()).isEqualByComparingTo("20.00");
    }

    @Test
    @EnabledIfSystemProperty(named = "payroll.test.require-postgres", matches = "true")
    void concurrentRetriesRecordOnlyOneSettlement() throws Exception {
        var f = adjusted();
        var http = client(f.principal());
        var request = payment(f, "100.00");
        assertThat(concurrently(() -> status(f, request, http), () -> status(f, request, http))).containsExactly(201, 201);
        assertThat(settlements.overview(f.id(), 1, f.principal()).history()).hasSize(1);
    }

    @Test
    @EnabledIfSystemProperty(named = "payroll.test.require-postgres", matches = "true")
    void failedPersistenceLeavesBalanceAndHistoryUnchangedAndRetrySucceeds() {
        var f = adjusted();
        var before = settlements.overview(f.id(), 1, f.principal());
        var adjustment = service.find(f.id(), 1, f.principal());
        var request = payment(f, "10.00");
        String constraint = "ck_settlement_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.execute("ALTER TABLE tb_payroll_adjustment_settlement ADD CONSTRAINT " + constraint + " CHECK (adjustment_id <> '" + adjustment.metadata().id() + "')");
        try {
            assertThatThrownBy(() -> settlements.create(f.id(), 1, request, f.principal())).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(settlements.overview(f.id(), 1, f.principal())).isEqualTo(before);
            assertThat(service.find(f.id(), 1, f.principal())).isEqualTo(adjustment);
        } finally { jdbc.execute("ALTER TABLE tb_payroll_adjustment_settlement DROP CONSTRAINT " + constraint); }
        var saved = settlements.create(f.id(), 1, request, f.principal());
        assertThat(saved.amount()).isEqualByComparingTo("10.00");
        assertThat(settlementRows.findByAdjustmentIdOrderByRecordedAtAscIdAsc(adjustment.metadata().id())).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT amount FROM tb_payroll_adjustment_settlement WHERE id = ?", BigDecimal.class, saved.id())).isEqualByComparingTo("10.00");
    }

    @Test
    void rejectsOpenPayrollsAndMissingParentsWithoutCreatingSettlements() {
        var f = fixture();
        var http = client(f.principal());
        assertThat(status(f, payment(f, "1.00"), http)).isEqualTo(409);
        calculator.calculate(f.id(), f.request(), f.principal());
        assertThat(status(f, payment(f, "1.00"), http)).isEqualTo(409);
        payrollService.close(f.id(), f.principal());
        assertThat(status(f, payment(f, "1.00"), http)).isEqualTo(404);
        assertThat(http.get().uri(route(f)).<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(404);
        assertThat(http.post().uri("/payroll/{id}/adjustments/1/settlements", UUID.randomUUID()).body(payment(f, "1.00"))
            .<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(404);
    }

    private Fixture adjusted() {
        var f = closed();
        service.create(f.id(), request(f, 0), f.principal());
        return f;
    }
    private String route(Fixture f) { return "/payroll/" + f.id() + "/adjustments/1/settlements"; }
    private SettlementDtos.Request payment(Fixture f, String amount) {
        return new SettlementDtos.Request(UUID.randomUUID(), f.contracts().getFirst(), new BigDecimal(amount), LocalDate.of(2026, 11, 30), "  BANK-001  ");
    }
    private int status(Fixture f, SettlementDtos.Request request, RestClient http) {
        return http.post().uri(route(f)).body(request).exchange((sent, response) -> response.getStatusCode().value());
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
