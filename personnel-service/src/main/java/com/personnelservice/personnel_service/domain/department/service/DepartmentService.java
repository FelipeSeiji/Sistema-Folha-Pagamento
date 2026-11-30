package com.personnelservice.personnel_service.domain.department.service;

import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.personnelservice.personnel_service.domain.company.model.Company;
import com.personnelservice.personnel_service.domain.company.repository.CompanyRepository;
import com.personnelservice.personnel_service.domain.department.dto.DepartmentDtos;
import com.personnelservice.personnel_service.domain.department.model.Department;
import com.personnelservice.personnel_service.domain.department.repository.DepartmentRepository;

import com.personnelservice.personnel_service.security.PersonnelCompanyAccess;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class DepartmentService {
    private final DepartmentRepository departmentRepository;
    private final CompanyRepository companyRepository;

    @Transactional
    public DepartmentDtos.Response create(Jwt principal, DepartmentDtos.Request request) {
        PersonnelCompanyAccess.require(principal, request.companyId());
        Company company = companyRepository.findLockedById(request.companyId())
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Company not found."));
        if (!company.isActive()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Company is inactive.");
        }
        Department department = departmentRepository.save(new Department(null, request.name(), company, true));
        return DepartmentDtos.Response.from(department);
    }

    @Transactional(readOnly = true)
    public Page<DepartmentDtos.Response> list(Jwt principal, UUID companyId, Pageable pageable) {
        if (companyId != null) {
            PersonnelCompanyAccess.require(principal, companyId);
        }
        var departments = companyId == null
            ? departmentRepository.findByCompanyIdInAndActiveTrue(PersonnelCompanyAccess.companyIds(principal), pageable)
            : departmentRepository.findByCompanyIdAndActiveTrue(companyId, pageable);
        return departments.map(DepartmentDtos.Response::from);
    }

    @Transactional
    public DepartmentDtos.Response update(Jwt principal, UUID id, DepartmentDtos.UpdateRequest request) {
        Department department = lockDepartment(id);
        PersonnelCompanyAccess.require(principal, department.getCompany().getId());
        if (!department.isActive()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Inactive records cannot be updated.");
        }
        department.setName(request.name());
        return DepartmentDtos.Response.from(department);
    }

    @Transactional
    public void deactivate(Jwt principal, UUID id) {
        Department department = lockDepartment(id);
        PersonnelCompanyAccess.require(principal, department.getCompany().getId());
        department.setActive(false);
    }

    private Department lockDepartment(UUID id) {
        return departmentRepository.findLockedById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Record not found."));
    }

    @Transactional(readOnly = true)
    public DepartmentDtos.Response findById(Jwt principal, UUID id) {
        Department department = requireDepartment(id);
        PersonnelCompanyAccess.require(principal, department.getCompany().getId());
        return DepartmentDtos.Response.from(department);
    }

    private Department requireDepartment(UUID id) {
        return departmentRepository.findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Department not found."));
    }
}
