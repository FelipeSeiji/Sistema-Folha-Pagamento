package com.payrollsevice.payroll_service.processing.service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.payrollsevice.payroll_service.attendanceSummary.model.AttendanceSummary;
import com.payrollsevice.payroll_service.attendanceSummary.repository.AttendanceSummaryRepository;
import com.payrollsevice.payroll_service.fgts.FgtsCalculator;
import com.payrollsevice.payroll_service.fgts.FgtsRule;
import com.payrollsevice.payroll_service.inss.InssCalculator;
import com.payrollsevice.payroll_service.inss.InssTable;
import com.payrollsevice.payroll_service.irrf.IrrfCalculator;
import com.payrollsevice.payroll_service.irrf.IrrfTable;
import com.payrollsevice.payroll_service.payslip.dto.PayslipDtos;
import com.payrollsevice.payroll_service.payslip.model.Payslip;
import com.payrollsevice.payroll_service.payslip.model.PayslipItem;
import com.payrollsevice.payroll_service.payslip.repository.PayslipRepository;
import com.payrollsevice.payroll_service.processing.dto.PayrollDtos.CalculationRequest;
import com.payrollsevice.payroll_service.processing.dto.PayrollDtos;
import com.payrollsevice.payroll_service.processing.model.CalculationSnapshot;
import com.payrollsevice.payroll_service.processing.model.Payroll;
import com.payrollsevice.payroll_service.processing.model.Payroll.Snapshot.Contract;
import com.payrollsevice.payroll_service.processing.model.PayrollCalculation;
import com.payrollsevice.payroll_service.processing.model.PayrollStatus;
import com.payrollsevice.payroll_service.processing.repository.PayrollCalculationRepository;
import com.payrollsevice.payroll_service.processing.repository.PayrollRepository;
import com.payrollsevice.payroll_service.rubric.model.Rubric;
import com.payrollsevice.payroll_service.rubric.model.RubricType;
import com.payrollsevice.payroll_service.rubric.repository.RubricRepository;
import com.payrollsevice.payroll_service.security.PayrollCompanyAccess;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class RegularPayrollCalculator {
    private final FgtsCalculator fgtsCalculator;
    private final InssCalculator inssCalculator;
    private final IrrfCalculator irrfCalculator;
    private final PayrollRepository payrollRepository;
    private final PayrollCalculationRepository calculationRepository;
    private final PayslipRepository payslipRepository;
    private final AttendanceSummaryRepository attendanceRepository;
    private final RubricRepository rubricRepository;

    @Transactional(readOnly = true)
    public List<PayslipDtos.Preview> preview(UUID payrollId, CalculationRequest request, Jwt principal) {
        Payroll payroll = requirePayroll(payrollId, principal);
        return RegularPayrollCalculationV1.calculate(capture(payroll, request));
    }

    @Transactional
    public List<PayslipDtos.Response> calculate(UUID payrollId, CalculationRequest request, Jwt principal) {
        Payroll payroll = payrollRepository.findForUpdateById(payrollId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Payroll not found."));
        PayrollCompanyAccess.require(principal, payroll.getCompanyId());
        if (payroll.getStatus() != PayrollStatus.DRAFT || calculationRepository.existsByPayrollId(payrollId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only draft payrolls without a calculation snapshot can be calculated.");
        }
        return persistRevision(payroll, request, 1, null, principal.getSubject());
    }

    @Transactional
    public List<PayslipDtos.Response> correct(UUID payrollId, PayrollDtos.CorrectionRequest request, Jwt principal) {
        var payroll = payrollRepository.findForUpdateById(payrollId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Payroll not found."));
        PayrollCompanyAccess.require(principal, payroll.getCompanyId());
        if (payroll.getStatus() != PayrollStatus.CALCULATED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only calculated payrolls can be corrected before closing.");
        }
        if (request.expectedRevision() == null || request.expectedRevision() != payroll.getCalculationRevision()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The calculation revision has changed. Review the current payroll first.");
        }
        if (request.reason() == null || request.reason().isBlank()) throw invalid("A correction reason is required.");
        if (calculationRepository.findByPayrollIdAndRevision(payrollId, payroll.getCalculationRevision()).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Historical inputs are required before this payroll can be corrected.");
        }
        return persistRevision(payroll, request.calculation(), payroll.getCalculationRevision() + 1,
            request.reason(), principal.getSubject());
    }

    private List<PayslipDtos.Response> persistRevision(Payroll payroll, CalculationRequest request,
            int revision, String reason, String actor) {
        var snapshot = capture(payroll, request);
        var results = RegularPayrollCalculationV1.calculate(snapshot);
        var contracts = snapshot.personnel().contracts().stream()
            .collect(Collectors.toMap(Contract::contractId, Function.identity()));
        var payslips = results.stream().map(result -> toPayslip(payroll, contracts.get(result.contractId()),
            result, request, revision)).toList();
        if (revision > 1) {
            payslipRepository.findByPayrollId(payroll.getId()).forEach(previous -> previous.setCurrent(null));
            payslipRepository.flush();
        }
        calculationRepository.saveAndFlush(new PayrollCalculation(payroll.getId(), revision, reason, actor, snapshot));
        payroll.setCalculationRevision(revision);
        payroll.setStatus(PayrollStatus.CALCULATED);
        return payslipRepository.saveAllAndFlush(payslips).stream().map(PayslipDtos.Response::from).toList();
    }

    @Transactional(readOnly = true)
    public CalculationSnapshot snapshot(UUID payrollId, Jwt principal) {
        var payroll = requirePayroll(payrollId, principal);
        return calculationRepository.findByPayrollIdAndRevision(payrollId, payroll.getCalculationRevision()).map(PayrollCalculation::getSnapshot)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                "No historical calculation inputs are available for this payroll."));
    }

    @Transactional(readOnly = true)
    public List<PayslipDtos.Preview> replay(UUID payrollId, Jwt principal) {
        return RegularPayrollCalculationV1.calculate(snapshot(payrollId, principal));
    }

    @Transactional(readOnly = true)
    public List<PayrollDtos.RevisionSummary> revisions(UUID payrollId, Jwt principal) {
        requirePayroll(payrollId, principal);
        return calculationRepository.findByPayrollIdOrderByRevisionAsc(payrollId).stream()
            .map(PayrollDtos.RevisionSummary::from).toList();
    }

    @Transactional(readOnly = true)
    public PayrollDtos.RevisionResponse revision(UUID payrollId, int revision, Jwt principal) {
        requirePayroll(payrollId, principal);
        var calculation = calculationRepository.findByPayrollIdAndRevision(payrollId, revision)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Calculation revision not found."));
        return new PayrollDtos.RevisionResponse(PayrollDtos.RevisionSummary.from(calculation), calculation.getSnapshot(),
            payslipRepository.findByPayrollIdAndRevision(payrollId, revision).stream().map(PayslipDtos.Response::from).toList());
    }

    @Transactional(readOnly = true)
    public List<PayslipDtos.Preview> replayRevision(UUID payrollId, int revision, Jwt principal) {
        requirePayroll(payrollId, principal);
        var snapshot = calculationRepository.findByPayrollIdAndRevision(payrollId, revision).map(PayrollCalculation::getSnapshot)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Calculation revision not found."));
        return RegularPayrollCalculationV1.calculate(snapshot);
    }

    private Payroll requirePayroll(UUID payrollId, Jwt principal) {
        var payroll = payrollRepository.findById(payrollId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Payroll not found."));
        PayrollCompanyAccess.require(principal, payroll.getCompanyId());
        return payroll;
    }

    private CalculationSnapshot capture(Payroll payroll, CalculationRequest request) {
        var contracts = payroll.getSnapshotPayload().contracts();
        if (contracts.isEmpty()) {
            return new CalculationSnapshot(RegularPayrollCalculationV1.VERSION, Instant.now(), payroll.getCompanyId(),
                payroll.getPeriod(), payroll.getType(), payroll.getSnapshotPayload(), request, List.of(), List.of(), null, null, null);
        }

        var rubricIds = List.of(request.salaryRubricId(), request.overtimeRubricId(), request.absenceRubricId(),
            request.inssRubricId(), request.irrfRubricId());
        if (rubricIds.stream().distinct().count() != rubricIds.size()) {
            throw invalid("Calculation requires five distinct rubrics.");
        }
        var rubrics = rubricRepository.findAllById(rubricIds).stream()
            .collect(Collectors.toMap(Rubric::getId, Function.identity()));
        Rubric salary = requireRubric(rubrics, request.salaryRubricId(), payroll.getCompanyId(), RubricType.EARNING);
        Rubric overtime = requireRubric(rubrics, request.overtimeRubricId(), payroll.getCompanyId(), RubricType.EARNING);
        Rubric absence = requireRubric(rubrics, request.absenceRubricId(), payroll.getCompanyId(), RubricType.DEDUCTION);
        Rubric inss = requireRubric(rubrics, request.inssRubricId(), payroll.getCompanyId(), RubricType.DEDUCTION);
        if (inss.isSubjectToInss() || inss.isSubjectToIrrf() || inss.isSubjectToFgts()) {
            throw invalid("The INSS deduction rubric must not generate tax bases.");
        }
        Rubric irrf = requireRubric(rubrics, request.irrfRubricId(), payroll.getCompanyId(), RubricType.DEDUCTION);
        if (irrf.isSubjectToInss() || irrf.isSubjectToIrrf() || irrf.isSubjectToFgts()) {
            throw invalid("The IRRF deduction rubric must not generate tax bases.");
        }
        if (request.paymentDate().isBefore(payroll.getPeriod())) {
            throw invalid("Payment date cannot precede the payroll competence.");
        }
        var irrfTable = irrfCalculator.requireTable(request.paymentDate());
        if (contracts.stream().map(Contract::employeeId).distinct().count() != contracts.size()) {
            throw invalid("Multiple contracts for the same employee require consolidated INSS calculation.");
        }
        var table = inssCalculator.requireTable(payroll.getPeriod());
        var fgtsRule = fgtsCalculator.requireRule(payroll.getPeriod());
        var contractIds = contracts.stream().map(Contract::contractId).toList();
        var attendance = attendanceRepository.findByPeriodAndContractIdIn(payroll.getPeriod(), contractIds).stream()
            .collect(Collectors.toMap(AttendanceSummary::getContractId, Function.identity()));

        var capturedAttendance = contracts.stream().map(contract -> {
            if (payslipRepository.existsByIrrfCompanyIdAndIrrfEmployeeIdAndIrrfPaymentMonthAndPayrollIdNotAndCurrentTrue(
                    payroll.getCompanyId(), contract.employeeId(), request.paymentDate().withDayOfMonth(1), payroll.getId())) {
                throw invalid("Another payroll exists for this employee and payment month; accumulated IRRF is not supported.");
            }
            var summary = attendance.get(contract.contractId());
            if (summary == null) throw invalid("Attendance summary is missing for contract " + contract.contractId() + ".");
            return new CalculationSnapshot.Attendance(summary.getId(), summary.getCompanyId(), summary.getContractId(),
                summary.getPeriod(), summary.getWorkedMinutes(), summary.getOvertimeMinutes(), summary.getAbsenceMinutes());
        }).toList();
        var capturedRubrics = rubricIds.stream().map(rubrics::get).map(rubric -> new CalculationSnapshot.Rubric(
            rubric.getId(), rubric.getCompanyId(), rubric.getCode(), rubric.getDescription(), rubric.getType(),
            rubric.isSubjectToInss(), rubric.isSubjectToIrrf(), rubric.isSubjectToFgts())).toList();
        return new CalculationSnapshot(RegularPayrollCalculationV1.VERSION, Instant.now(), payroll.getCompanyId(),
            payroll.getPeriod(), payroll.getType(), payroll.getSnapshotPayload(), request, capturedAttendance, capturedRubrics,
            InssTable.Definition.from(table), IrrfTable.Definition.from(irrfTable), FgtsRule.Definition.from(fgtsRule));
    }

    private Payslip toPayslip(Payroll payroll, Contract contract, PayslipDtos.Preview result, CalculationRequest request, int revision) {
        var payslip = new Payslip();
        payslip.setPayroll(payroll);
        payslip.setRevision(revision);
        payslip.setContractId(result.contractId());
        payslip.setAppliedBaseSalary(result.appliedBaseSalary());
        payslip.setTotalEarnings(result.totalEarnings());
        payslip.setTotalDeductions(result.totalDeductions());
        payslip.setNetPay(result.netPay());
        payslip.setInssCalculation(result.inssCalculation());
        payslip.setIrrfCalculation(result.irrfCalculation());
        payslip.setFgtsCalculation(result.fgtsCalculation());
        payslip.setIrrfCompanyId(payroll.getCompanyId());
        payslip.setIrrfEmployeeId(contract.employeeId());
        payslip.setIrrfPaymentMonth(request.paymentDate().withDayOfMonth(1));
        for (var calculated : result.items()) {
            var item = new PayslipItem();
            item.setRubric(rubricRepository.getReferenceById(calculated.rubricId()));
            item.setAppliedCode(calculated.appliedCode());
            item.setAppliedDescription(calculated.appliedDescription());
            item.setAppliedType(calculated.appliedType());
            item.setReference(calculated.reference());
            item.setAmount(calculated.amount());
            payslip.getItems().add(item);
        }
        return payslip;
    }

    private static Rubric requireRubric(Map<UUID, Rubric> rubrics, UUID id, UUID companyId, RubricType type) {
        Rubric rubric = rubrics.get(id);
        if (rubric == null || !companyId.equals(rubric.getCompanyId()) || rubric.getType() != type) {
            throw invalid("Rubric " + id + " must belong to the payroll company and have type " + type + ".");
        }
        return rubric;
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, message);
    }
}
