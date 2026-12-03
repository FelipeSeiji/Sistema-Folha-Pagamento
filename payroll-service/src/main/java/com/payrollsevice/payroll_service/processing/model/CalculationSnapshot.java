package com.payrollsevice.payroll_service.processing.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import com.payrollsevice.payroll_service.fgts.FgtsRule;
import com.payrollsevice.payroll_service.inss.InssTable;
import com.payrollsevice.payroll_service.irrf.IrrfTable;
import com.payrollsevice.payroll_service.processing.dto.PayrollDtos.CalculationRequest;
import com.payrollsevice.payroll_service.rubric.model.RubricType;

public record CalculationSnapshot(String algorithmVersion, Instant capturedAt, UUID companyId,
                                  LocalDate period, PayrollType type, Payroll.Snapshot personnel,
                                  CalculationRequest parameters, List<Attendance> attendance,
                                  List<Rubric> rubrics, InssTable.Definition inssTable,
                                  IrrfTable.Definition irrfTable, FgtsRule.Definition fgtsRule) {
    public CalculationSnapshot {
        attendance = List.copyOf(attendance);
        rubrics = List.copyOf(rubrics);
    }

    public record Attendance(UUID id, UUID companyId, UUID contractId, LocalDate period,
                             long workedMinutes, long overtimeMinutes, long absenceMinutes) {}

    public record Rubric(UUID id, UUID companyId, String code, String description, RubricType type,
                         boolean subjectToInss, boolean subjectToIrrf, boolean subjectToFgts) {}
}
