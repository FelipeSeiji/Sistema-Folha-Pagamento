package com.payrollsevice.payroll_service.adjustment;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import com.payrollsevice.payroll_service.processing.model.PayrollStatus;
import com.payrollsevice.payroll_service.processing.repository.PayrollRepository;
import com.payrollsevice.payroll_service.security.PayrollCompanyAccess;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class PayrollAdjustmentSettlementService {
    private final PayrollRepository payrolls;
    private final PayrollAdjustmentRepository adjustments;
    private final PayrollAdjustmentSettlementRepository settlements;

    @Transactional
    public SettlementDtos.Entry create(UUID payrollId, int sequence, SettlementDtos.Request request, Jwt principal) {
        // All financial writes share the payroll lock without modifying the closed source.
        var adjustment = requireAdjustment(payrollId, sequence, principal, true);
        if (principal.getSubject() == null || principal.getSubject().isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "A JWT subject is required to record a settlement.");
        }
        var history = settlements.findByAdjustmentIdOrderByRecordedAtAscIdAsc(adjustment.getId());
        var existing = history.stream().filter(entry -> entry.getRequestId().equals(request.requestId())).findFirst();
        if (existing.isPresent()) {
            var entry = existing.get();
            if (!entry.getContractId().equals(request.contractId()) || entry.getAmount().compareTo(request.amount()) != 0
                    || !entry.getSettledOn().equals(request.settledOn()) || !entry.getReference().equals(request.reference())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "The request ID was already used with different settlement data.");
            }
            return SettlementDtos.Entry.from(entry);
        }
        var overview = SettlementBalances.calculate(adjustment.getSnapshot(), history.stream().map(SettlementDtos.Entry::from).toList());
        var balance = overview.balances().stream().filter(line -> line.contractId().equals(request.contractId())).findFirst()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Contract is absent from this adjustment."));
        var direction = balance.payable().signum() > 0 ? SettlementDtos.Direction.PAYABLE : SettlementDtos.Direction.RECOVERABLE;
        var remaining = direction == SettlementDtos.Direction.PAYABLE ? balance.payableRemaining() : balance.recoverableRemaining();
        if (request.amount().signum() <= 0 || request.amount().compareTo(remaining) > 0) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "The settlement must be positive and cannot exceed the remaining balance.");
        }
        var entry = new PayrollAdjustmentSettlement(adjustment.getId(), request, direction, principal.getSubject(),
            Instant.now().truncatedTo(ChronoUnit.MICROS));
        return SettlementDtos.Entry.from(settlements.saveAndFlush(entry));
    }

    @Transactional(readOnly = true)
    public SettlementDtos.Overview overview(UUID payrollId, int sequence, Jwt principal) {
        var adjustment = requireAdjustment(payrollId, sequence, principal, false);
        var history = settlements.findByAdjustmentIdOrderByRecordedAtAscIdAsc(adjustment.getId()).stream()
            .map(SettlementDtos.Entry::from).toList();
        return SettlementBalances.calculate(adjustment.getSnapshot(), history);
    }

    @Transactional(readOnly = true)
    public SettlementDtos.Entry find(UUID payrollId, int sequence, UUID id, Jwt principal) {
        var adjustment = requireAdjustment(payrollId, sequence, principal, false);
        return settlements.findByAdjustmentIdAndId(adjustment.getId(), id).map(SettlementDtos.Entry::from)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Settlement not found."));
    }

    private PayrollAdjustment requireAdjustment(UUID payrollId, int sequence, Jwt principal, boolean lock) {
        var payroll = (lock ? payrolls.findForUpdateById(payrollId) : payrolls.findById(payrollId))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Payroll not found."));
        PayrollCompanyAccess.require(principal, payroll.getCompanyId());
        if (payroll.getStatus() != PayrollStatus.CLOSED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Settlements require a closed payroll.");
        }
        return adjustments.findByPayrollIdAndSequence(payrollId, sequence)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Payroll adjustment not found."));
    }
}
