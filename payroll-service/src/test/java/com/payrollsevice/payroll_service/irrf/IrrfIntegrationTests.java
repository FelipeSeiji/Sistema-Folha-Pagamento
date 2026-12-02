package com.payrollsevice.payroll_service.irrf;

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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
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
import com.payrollsevice.payroll_service.payslip.repository.PayslipRepository;
import com.payrollsevice.payroll_service.payslip.service.PayslipPdfService;
import com.payrollsevice.payroll_service.personnel.PersonnelClient;
import com.payrollsevice.payroll_service.processing.dto.PayrollDtos.CalculationRequest;
import com.payrollsevice.payroll_service.processing.model.Payroll;
import com.payrollsevice.payroll_service.processing.model.PayrollStatus;
import com.payrollsevice.payroll_service.processing.model.PayrollType;
import com.payrollsevice.payroll_service.processing.repository.PayrollRepository;
import com.payrollsevice.payroll_service.processing.service.PayrollService;
import com.payrollsevice.payroll_service.processing.service.RegularPayrollCalculator;
import com.payrollsevice.payroll_service.rubric.model.Rubric;
import com.payrollsevice.payroll_service.rubric.model.RubricType;
import com.payrollsevice.payroll_service.rubric.repository.RubricRepository;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class IrrfIntegrationTests {
    @LocalServerPort private int port;
    @MockitoBean private PersonnelClient personnelClient;
    @MockitoBean private JwtDecoder jwtDecoder;
    @MockitoBean private RabbitTemplate rabbit;
    @Autowired private RegularPayrollCalculator calculator;
    @Autowired private IrrfCalculator irrf;
    @Autowired private PayrollService payrollService;
    @Autowired private PayrollRepository payrolls;
    @Autowired private PayslipRepository payslips;
    @Autowired private AttendanceSummaryRepository attendance;
    @Autowired private RubricRepository rubrics;
    @Autowired private PayslipPdfService pdf;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void authorizedHttpPreviewAndCalculationPersistTheSameEvidenceAndNetPay() throws Exception {
        var fixture = fixture("6000.00");
        var http = client(fixture.principal());
        var preview = http.post().uri("/payroll/{id}/calculation-preview", fixture.id()).body(fixture.request())
            .retrieve().body(PayslipDtos.Preview[].class)[0];
        assertThat(payslips.findByPayrollId(fixture.id())).isEmpty();
        assertThat(payrolls.findById(fixture.id()).orElseThrow().getStatus()).isEqualTo(PayrollStatus.DRAFT);
        assertThat(preview.inssCalculation().amount()).isEqualByComparingTo("641.50");
        assertThat(preview.irrfCalculation().calculationBase()).isEqualByComparingTo("5358.50");
        assertThat(preview.irrfCalculation().amount()).isEqualByComparingTo("385.11");
        assertThat(preview.totalDeductions()).isEqualByComparingTo("1026.61");
        assertThat(preview.netPay()).isEqualByComparingTo("4973.39");
        var result = http.post().uri("/payroll/{id}/calculate", fixture.id()).body(fixture.request())
            .retrieve().body(PayslipDtos.Response[].class)[0];
        var persisted = http.get().uri("/payslip/{id}", result.id()).retrieve().body(PayslipDtos.Response.class);
        assertThat(persisted.irrfCalculation()).isEqualTo(preview.irrfCalculation());
        assertThat(persisted.irrfCalculation().brackets()).hasSize(5);
        assertThat(persisted.irrfCalculation().parameters().reductionFactor()).isEqualByComparingTo("0.133145");
        assertThat(persisted.items().getLast().rubricId()).isEqualTo(fixture.request().irrfRubricId());
        assertThat(persisted.items().getLast().amount()).isEqualByComparingTo("385.11");
        assertThat(persisted.netPay()).isEqualByComparingTo(preview.netPay());
        // Changes to mutable rubrics do not alter the saved tax parameters or values.
        jdbc.update("UPDATE tb_rubric SET subject_to_irrf = false WHERE id = ?", fixture.request().salaryRubricId());
        assertThat(payslips.findById(result.id()).orElseThrow().getIrrfCalculation()).isEqualTo(preview.irrfCalculation());
        payrollService.close(fixture.id(), fixture.principal());
        assertThat(payrollService.findFinanceReport(fixture.id(), fixture.principal()).totalNetPay())
            .isEqualByComparingTo("4973.39");
        try (var document = Loader.loadPDF(pdf.generate(result.id()))) {
            assertThat(new PDFTextStripper().getText(document)).contains("IRRF", "385,11", "4.973,39");
        }
    }

    @Test
    void appliesIrrfIncidenceIndependentlyFromInssAndIncludesAbsences() {
        var fixture = fixture("6000.00");
        jdbc.update("UPDATE tb_attendance_summary SET overtime_minutes = 120, absence_minutes = 60 WHERE contract_id = ?",
            fixture.contractId());
        jdbc.update("UPDATE tb_rubric SET subject_to_irrf = false WHERE id = ?", fixture.request().overtimeRubricId());
        var preview = calculator.preview(fixture.id(), fixture.request(), fixture.principal()).getFirst();
        assertThat(preview.totalEarnings()).isEqualByComparingTo("6090.00");
        assertThat(preview.inssCalculation().remunerationBase()).isEqualByComparingTo("6060.00");
        assertThat(preview.irrfCalculation().taxableIncome()).isEqualByComparingTo("5970.00");
        assertThat(preview.irrfCalculation().amount()).isEqualByComparingTo("370.56");
    }

    @Test
    void usesSimplifiedDeductionAndFullReductionForExemptIncome() {
        var fixture = fixture("5000.00");
        var result = calculator.calculate(fixture.id(), fixture.request(), fixture.principal()).getFirst();
        assertThat(result.irrfCalculation().deductionMethod()).isEqualTo(IrrfCalculation.DeductionMethod.SIMPLIFIED);
        assertThat(result.irrfCalculation().amount()).isEqualByComparingTo("0.00");
        assertThat(result.items().getLast().amount()).isEqualByComparingTo("0.00");
        assertThat(result.irrfCalculation().taxBeforeReduction()).isEqualByComparingTo("312.89");
        assertThat(result.irrfCalculation().reduction()).isEqualByComparingTo("312.89");
    }

    @Test
    void choosesTheTableByPaymentDateInsteadOfPayrollCompetence() {
        var fixture = fixture("6000.00");
        var december = withPaymentDate(fixture.request(), LocalDate.of(2026, 12, 5));
        assertThat(calculator.preview(fixture.id(), december, fixture.principal()).getFirst().irrfCalculation().paymentDate())
            .isEqualTo(LocalDate.of(2026, 12, 5));
        var january = withPaymentDate(fixture.request(), LocalDate.of(2027, 1, 5));
        assertThatThrownBy(() -> calculator.calculate(fixture.id(), january, fixture.principal()))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("IRRF table");
        assertDraftWithoutPayslips(fixture);
        assertThatThrownBy(() -> calculator.preview(fixture.id(),
            withPaymentDate(fixture.request(), LocalDate.of(2026, 10, 31)), fixture.principal()))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("precede");
        assertThat(irrf.requireTable(LocalDate.of(2026, 1, 1)).getVersion()).isEqualTo("RFB_2026_LAWS_15191_15270");
        assertThat(irrf.requireTable(LocalDate.of(2026, 12, 31)).getVersion()).isEqualTo("RFB_2026_LAWS_15191_15270");
        assertThatThrownBy(() -> irrf.requireTable(LocalDate.of(2025, 12, 31)))
            .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void rejectsSecondPayrollInTheSamePaymentMonthWithoutPartialWrites() {
        UUID company = UUID.randomUUID();
        UUID employee = UUID.randomUUID();
        var first = fixture("6000.00", company, employee, YearMonth.of(2026, 10));
        var second = fixture("6000.00", company, employee, YearMonth.of(2026, 11));
        calculator.calculate(first.id(), first.request(), first.principal());
        assertThatThrownBy(() -> calculator.preview(second.id(), second.request(), second.principal()))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("accumulated IRRF");
        assertThatThrownBy(() -> calculator.calculate(second.id(), second.request(), second.principal()))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("accumulated IRRF");
        assertDraftWithoutPayslips(second);
    }

    @Test
    void rejectsInvalidTaxRubricAndMissingRequestParameters() {
        var fixture = fixture("6000.00");
        for (var route : List.of("calculation-preview", "calculate")) {
            var missingDate = withPaymentDate(fixture.request(), null);
            assertThat(client(fixture.principal()).post().uri("/payroll/{id}/" + route, fixture.id()).body(missingDate)
                .<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(400);
        }
        jdbc.update("UPDATE tb_rubric SET subject_to_inss = true WHERE id = ?", fixture.request().irrfRubricId());
        assertThatThrownBy(() -> calculator.calculate(fixture.id(), fixture.request(), fixture.principal()))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("IRRF deduction rubric");
        assertDraftWithoutPayslips(fixture);
    }

    @Test
    void deniedRequestsPreservePayrollAndPayslips() {
        var fixture = fixture("6000.00");
        var hr = principal(fixture.companyId(), "HR");
        var outside = principal(UUID.randomUUID(), "FINANCE");
        for (var route : List.of("calculation-preview", "calculate")) {
            assertThat(RestClient.create("http://127.0.0.1:" + port).post()
                .uri("/payroll/{id}/" + route, fixture.id()).body(fixture.request())
                .<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(401);
            for (var forbidden : List.of(hr, outside)) {
                assertThat(client(forbidden).post().uri("/payroll/{id}/" + route, fixture.id()).body(fixture.request())
                    .<Integer>exchange((sent, response) -> response.getStatusCode().value())).isEqualTo(403);
            }
        }
        assertDraftWithoutPayslips(fixture);
    }

    @Test
    @EnabledIfSystemProperty(named = "payroll.test.require-postgres", matches = "true")
    void postgresPersistsNativeJsonbEvidence() {
        var fixture = fixture("6000.00");
        var result = calculator.calculate(fixture.id(), fixture.request(), fixture.principal()).getFirst();
        assertThat(jdbc.queryForObject("SELECT pg_typeof(irrf_calculation)::text FROM tb_payslip WHERE id = ?",
            String.class, result.id())).isEqualTo("jsonb");
        assertThat(jdbc.queryForObject("SELECT irrf_calculation ->> 'tableVersion' FROM tb_payslip WHERE id = ?",
            String.class, result.id())).isEqualTo("RFB_2026_LAWS_15191_15270");
        assertThat(jdbc.queryForObject("SELECT irrf_calculation ->> 'amount' FROM tb_payslip WHERE id = ?",
            String.class, result.id())).isEqualTo("385.11");
    }

    @Test
    @EnabledIfSystemProperty(named = "payroll.test.require-postgres", matches = "true")
    void concurrentPayrollsCannotWithholdSeparatelyForTheSameEmployeeMonth() throws Exception {
        UUID company = UUID.randomUUID();
        UUID employee = UUID.randomUUID();
        var fixtures = List.of(fixture("6000.00", company, employee, YearMonth.of(2026, 10)),
            fixture("6000.00", company, employee, YearMonth.of(2026, 11)));
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        // Decode test tokens before the worker threads start using the mock.
        var clients = fixtures.stream().map(value -> client(value.principal())).toList();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var tasks = java.util.stream.IntStream.range(0, 2).mapToObj(index -> executor.submit(() -> {
                ready.countDown();
                if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Test barrier timed out.");
                return clients.get(index).post().uri("/payroll/{id}/calculate", fixtures.get(index).id())
                    .body(fixtures.get(index).request())
                    .<Integer>exchange((sent, response) -> response.getStatusCode().value());
            })).toList();
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            var statuses = List.of(tasks.get(0).get(30, TimeUnit.SECONDS), tasks.get(1).get(30, TimeUnit.SECONDS));
            assertThat(statuses.stream().filter(status -> status == 200).count()).isEqualTo(1);
            assertThat(statuses).allMatch(status -> status == 200 || status == 409 || status == 422);
        }
        assertThat(fixtures.stream().mapToLong(value -> payslips.findByPayrollId(value.id()).size()).sum()).isEqualTo(1);
        assertThat(fixtures.stream().map(value -> payrolls.findById(value.id()).orElseThrow().getStatus()).toList())
            .containsExactlyInAnyOrder(PayrollStatus.CALCULATED, PayrollStatus.DRAFT);
    }

    private void assertDraftWithoutPayslips(Fixture fixture) {
        assertThat(payslips.findByPayrollId(fixture.id())).isEmpty();
        assertThat(payrolls.findById(fixture.id()).orElseThrow().getStatus()).isEqualTo(PayrollStatus.DRAFT);
    }

    private Fixture fixture(String salary) {
        return fixture(salary, UUID.randomUUID(), UUID.randomUUID(), YearMonth.of(2026, 11));
    }

    private Fixture fixture(String salary, UUID company, UUID employee, YearMonth period) {
        UUID contract = UUID.randomUUID();
        var payroll = new Payroll();
        payroll.setCompanyId(company);
        payroll.setPeriod(period.atDay(1));
        payroll.setType(PayrollType.REGULAR);
        payroll.setSnapshotCapturedAt(Instant.now());
        payroll.setSnapshotPayload(new Payroll.Snapshot(List.of(new Payroll.Snapshot.Contract(contract, employee,
            "Test Employee", "001", period.atDay(1), null, period.atDay(1), period.atEndOfMonth(), 200,
            List.of(new Payroll.Snapshot.SalaryPeriod(period.atDay(1), period.atEndOfMonth(), new BigDecimal(salary)))))));
        payrolls.saveAndFlush(payroll);
        var summary = new AttendanceSummary();
        summary.setCompanyId(company);
        summary.setContractId(contract);
        summary.setPeriod(period.atDay(1));
        attendance.saveAndFlush(summary);
        String prefix = UUID.randomUUID().toString().substring(0, 8);
        var request = new CalculationRequest(rubric(company, prefix + "SALARY", RubricType.EARNING, true),
            rubric(company, prefix + "OVERTIME", RubricType.EARNING, true),
            rubric(company, prefix + "ABSENCE", RubricType.DEDUCTION, true),
            rubric(company, prefix + "INSS", RubricType.DEDUCTION, false),
            rubric(company, prefix + "IRRF", RubricType.DEDUCTION, false), LocalDate.of(2026, 11, 30), new BigDecimal("1.50"));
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

    private static CalculationRequest withPaymentDate(CalculationRequest request, LocalDate date) {
        return new CalculationRequest(request.salaryRubricId(), request.overtimeRubricId(), request.absenceRubricId(),
            request.inssRubricId(), request.irrfRubricId(), date, request.overtimeMultiplier());
    }

    private record Fixture(UUID id, UUID companyId, UUID contractId, CalculationRequest request, Jwt principal) {}
}
