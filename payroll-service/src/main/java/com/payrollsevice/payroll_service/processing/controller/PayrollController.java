package com.payrollsevice.payroll_service.processing.controller;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import com.payrollsevice.payroll_service.payslip.document.PayslipDocumentDispatcher;
import com.payrollsevice.payroll_service.payslip.dto.PayslipDtos;
import com.payrollsevice.payroll_service.processing.dto.PayrollDtos;
import com.payrollsevice.payroll_service.processing.model.CalculationSnapshot;
import com.payrollsevice.payroll_service.processing.service.PayrollService;
import com.payrollsevice.payroll_service.processing.service.RegularPayrollCalculator;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/payroll")
@RequiredArgsConstructor
public class PayrollController {
    private final PayrollService payrollService;
    private final RegularPayrollCalculator calculator;
    private final PayslipDocumentDispatcher documents;

    @PostMapping
    public ResponseEntity<PayrollDtos.Response> create(
        @Valid @RequestBody PayrollDtos.CreateRequest request, @AuthenticationPrincipal Jwt principal
    ) {
        PayrollDtos.Response payroll = payrollService.create(request, principal);
        URI location = ServletUriComponentsBuilder.fromCurrentRequestUri()
            .path("/{id}")
            .buildAndExpand(payroll.id())
            .toUri();

        return ResponseEntity.created(location).body(payroll);
    }

    @GetMapping
    public PagedModel<PayrollDtos.Response> list(
        @PageableDefault(size = 20, sort = "id") Pageable pageable, @AuthenticationPrincipal Jwt principal
    ) {
        return new PagedModel<>(payrollService.list(pageable, principal));
    }

    @PostMapping("/{id}/calculation-preview")
    public List<PayslipDtos.Preview> preview(
        @PathVariable("id") UUID id, @AuthenticationPrincipal Jwt principal,
        @Valid @RequestBody PayrollDtos.CalculationRequest request
    ) {
        return calculator.preview(id, request, principal);
    }

    @GetMapping("/{id}/calculation-snapshot")
    public ResponseEntity<CalculationSnapshot> calculationSnapshot(
        @PathVariable("id") UUID id, @AuthenticationPrincipal Jwt principal
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(calculator.snapshot(id, principal));
    }

    @GetMapping("/{id}/calculation-replay")
    public ResponseEntity<List<PayslipDtos.Preview>> replayCalculation(
        @PathVariable("id") UUID id, @AuthenticationPrincipal Jwt principal
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(calculator.replay(id, principal));
    }

    @PostMapping("/{id}/calculate")
    public List<PayslipDtos.Response> calculate(
        @PathVariable("id") UUID id, @AuthenticationPrincipal Jwt principal,
        @Valid @RequestBody PayrollDtos.CalculationRequest request
    ) {
        return calculator.calculate(id, request, principal);
    }

    @PostMapping("/{id}/calculation-corrections")
    public List<PayslipDtos.Response> correctCalculation(
        @PathVariable("id") UUID id, @AuthenticationPrincipal Jwt principal,
        @Valid @RequestBody PayrollDtos.CorrectionRequest request
    ) {
        return calculator.correct(id, request, principal);
    }

    @GetMapping("/{id}/calculation-revisions")
    public ResponseEntity<List<PayrollDtos.RevisionSummary>> calculationRevisions(
        @PathVariable("id") UUID id, @AuthenticationPrincipal Jwt principal
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(calculator.revisions(id, principal));
    }

    @GetMapping("/{id}/calculation-revisions/{revision}")
    public ResponseEntity<PayrollDtos.RevisionResponse> calculationRevision(
        @PathVariable("id") UUID id, @PathVariable("revision") int revision, @AuthenticationPrincipal Jwt principal
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(calculator.revision(id, revision, principal));
    }

    @GetMapping("/{id}/calculation-revisions/{revision}/replay")
    public ResponseEntity<List<PayslipDtos.Preview>> replayRevision(
        @PathVariable("id") UUID id, @PathVariable("revision") int revision, @AuthenticationPrincipal Jwt principal
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(calculator.replayRevision(id, revision, principal));
    }

    @PostMapping("/{id}/close")
    public PayrollDtos.Response close(@PathVariable("id") UUID id, @AuthenticationPrincipal Jwt principal) {
        return payrollService.close(id, principal);
    }

    @PostMapping("/{id}/payslip-documents")
    public ResponseEntity<Void> enqueuePayslipDocuments(
        @PathVariable("id") UUID id, @AuthenticationPrincipal Jwt principal
    ) {
        documents.enqueue(id, principal);
        return ResponseEntity.accepted().build();
    }

    @GetMapping("/{id}/finance-report")
    public ResponseEntity<PayrollDtos.FinanceReport> findFinanceReport(
        @PathVariable("id") UUID id, @AuthenticationPrincipal Jwt principal
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(payrollService.findFinanceReport(id, principal));
    }

    @GetMapping(value = "/{id}/finance-report.csv", produces = "text/csv")
    public ResponseEntity<byte[]> downloadFinanceReport(
        @PathVariable("id") UUID id, @AuthenticationPrincipal Jwt principal
    ) {
        byte[] csv = FinanceReportCsv.encode(payrollService.findFinanceReport(id, principal));
        var attachment = ContentDisposition.attachment().filename("finance-report-" + id + ".csv").build();
        return ResponseEntity.ok()
            .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
            .header(HttpHeaders.CONTENT_DISPOSITION, attachment.toString())
            .cacheControl(CacheControl.noStore())
            .body(csv);
    }

    @GetMapping("/{id}/summary")
    public ResponseEntity<PayrollDtos.SummaryResponse> findSummary(
        @PathVariable("id") UUID id, @AuthenticationPrincipal Jwt principal
    ) {
        return payrollService.findSummary(id, principal)
            .map(ResponseEntity::ok)
            .orElseGet(() -> ResponseEntity.accepted()
                .header(HttpHeaders.RETRY_AFTER, "5")
                .cacheControl(CacheControl.noStore())
                .build());
    }

    @GetMapping("/{id}")
    public PayrollDtos.Response findById(@PathVariable("id") UUID id, @AuthenticationPrincipal Jwt principal) {
        return payrollService.findById(id, principal);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable("id") UUID id, @AuthenticationPrincipal Jwt principal) {
        payrollService.delete(id, principal);
        return ResponseEntity.noContent().build();
    }
}
