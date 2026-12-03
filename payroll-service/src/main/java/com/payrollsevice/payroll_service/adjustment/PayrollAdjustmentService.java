package com.payrollsevice.payroll_service.adjustment;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.payrollsevice.payroll_service.adjustment.AdjustmentSnapshot.Amounts;
import com.payrollsevice.payroll_service.payslip.repository.PayslipRepository;
import com.payrollsevice.payroll_service.processing.model.Payroll;
import com.payrollsevice.payroll_service.processing.model.PayrollStatus;
import com.payrollsevice.payroll_service.processing.repository.PayrollRepository;
import com.payrollsevice.payroll_service.security.PayrollCompanyAccess;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class PayrollAdjustmentService {
    private final PayrollRepository payrolls;
    private final PayslipRepository payslips;
    private final PayrollAdjustmentRepository adjustments;

    @Transactional(readOnly = true)
    public AdjustmentDtos.Preview preview(UUID payrollId, AdjustmentDtos.Request request, Jwt principal) {
        return prepare(requireClosed(payrollId, principal, false), request);
    }

    @Transactional
    public AdjustmentDtos.Response create(UUID payrollId, AdjustmentDtos.Request request, Jwt principal) {
        var payroll = requireClosed(payrollId, principal, true);
        if (principal.getSubject() == null || principal.getSubject().isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "A JWT subject is required to record an adjustment.");
        }
        if (request.reason() == null || request.reason().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "An adjustment reason is required.");
        }
        var preview = prepare(payroll, request);
        var adjustment = new PayrollAdjustment(payrollId, preview.baseSequence() + 1, request.reason(), principal.getSubject(),
            Instant.now().truncatedTo(ChronoUnit.MICROS), preview.snapshot());
        return AdjustmentDtos.Response.from(adjustments.saveAndFlush(adjustment));
    }

    @Transactional(readOnly = true)
    public List<AdjustmentDtos.Summary> list(UUID payrollId, Jwt principal) {
        requireClosed(payrollId, principal, false);
        return adjustments.findByPayrollIdOrderBySequenceAsc(payrollId).stream().map(AdjustmentDtos.Summary::from).toList();
    }

    @Transactional(readOnly = true)
    public AdjustmentDtos.Response find(UUID payrollId, int sequence, Jwt principal) {
        requireClosed(payrollId, principal, false);
        return adjustments.findByPayrollIdAndSequence(payrollId, sequence).map(AdjustmentDtos.Response::from)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Payroll adjustment not found."));
    }

    private Payroll requireClosed(UUID id, Jwt principal, boolean lock) {
        var payroll = (lock ? payrolls.findForUpdateById(id) : payrolls.findById(id))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Payroll not found."));
        PayrollCompanyAccess.require(principal, payroll.getCompanyId());
        if (payroll.getStatus() != PayrollStatus.CLOSED || payroll.getCalculationRevision() < 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Adjustments require a closed payroll with an identified revision.");
        }
        return payroll;
    }

    private AdjustmentDtos.Preview prepare(Payroll payroll, AdjustmentDtos.Request request) {
        var history = adjustments.findByPayrollIdOrderBySequenceAsc(payroll.getId());
        int sequence = history.isEmpty() ? 0 : history.getLast().getSequence();
        if (request.expectedSequence() == null || request.expectedSequence() != sequence) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The adjustment sequence has changed. Review existing adjustments first.");
        }
        var previous = new HashMap<UUID, Amounts>();
        history.forEach(adjustment -> adjustment.getSnapshot().lines().forEach(line -> previous.put(line.contractId(), line.after())));
        var contracts = payroll.getSnapshotPayload().contracts().stream()
            .collect(Collectors.toMap(Payroll.Snapshot.Contract::contractId, Function.identity()));
        var baselines = new HashMap<UUID, AdjustmentCalculator.Baseline>();
        for (var payslip : payslips.findByPayrollId(payroll.getId())) {
            var contract = contracts.get(payslip.getContractId());
            if (contract == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "A closed payslip has no personnel snapshot.");
            }
            var original = new Amounts(payslip.getTotalEarnings(), payslip.getTotalDeductions(), payslip.getNetPay());
            baselines.put(payslip.getContractId(), new AdjustmentCalculator.Baseline(contract.employeeId(), contract.employeeName(),
                contract.registrationNumber(), payslip.getId(), original, previous.getOrDefault(payslip.getContractId(), original)));
        }
        var result = AdjustmentCalculator.calculate(baselines, request.lines());
        return new AdjustmentDtos.Preview(sequence, new AdjustmentSnapshot(payroll.getCompanyId(), payroll.getPeriod(),
            payroll.getCalculationRevision(), result.lines(), result.totals()));
    }
}
