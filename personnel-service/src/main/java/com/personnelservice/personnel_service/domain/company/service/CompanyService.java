package com.personnelservice.personnel_service.domain.company.service;

import java.util.UUID;

import org.postgresql.util.PSQLException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.server.ResponseStatusException;

import com.personnelservice.personnel_service.domain.company.dto.CompanyDtos;
import com.personnelservice.personnel_service.domain.company.model.Company;
import com.personnelservice.personnel_service.domain.company.repository.CompanyRepository;

import com.personnelservice.personnel_service.security.PersonnelCompanyAccess;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;

@Service
@Validated
@RequiredArgsConstructor
public class CompanyService {
    private static final String CNPJ_UNIQUE_CONSTRAINT = "uk_company_cnpj";

    private final CompanyRepository companyRepository;

    @Transactional
    public CompanyDtos.Response create(@NotNull @Valid CompanyDtos.Request request) {
        Company company = new Company(null, request.cnpj(), request.legalName(), true);
        try {
            return CompanyDtos.Response.from(companyRepository.saveAndFlush(company));
        } catch (DataIntegrityViolationException exception) {
            if (exception.getMostSpecificCause() instanceof PSQLException violation
                    && "23505".equals(violation.getSQLState())
                    && violation.getServerErrorMessage() != null
                    && CNPJ_UNIQUE_CONSTRAINT.equals(violation.getServerErrorMessage().getConstraint())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "CNPJ is already registered.", exception);
            }
            throw exception;
        }
    }

    @Transactional(readOnly = true)
    public Page<CompanyDtos.Response> list(Jwt principal, Pageable pageable) {
        return companyRepository.findByIdInAndActiveTrue(PersonnelCompanyAccess.companyIds(principal), pageable).map(CompanyDtos.Response::from);
    }

    @Transactional
    public CompanyDtos.Response update(Jwt principal, UUID id, @NotNull @Valid CompanyDtos.UpdateRequest request) {
        PersonnelCompanyAccess.require(principal, id);
        Company company = lockCompany(id);
        if (!company.isActive()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Inactive records cannot be updated.");
        }
        company.setLegalName(request.legalName());
        return CompanyDtos.Response.from(company);
    }

    @Transactional
    public void deactivate(Jwt principal, UUID id) {
        PersonnelCompanyAccess.require(principal, id);
        lockCompany(id).setActive(false);
    }

    private Company lockCompany(UUID id) {
        return companyRepository.findLockedById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Record not found."));
    }

    @Transactional(readOnly = true)
    public CompanyDtos.Response findById(Jwt principal, UUID id) {
        PersonnelCompanyAccess.require(principal, id);
        return CompanyDtos.Response.from(requireCompany(id));
    }

    private Company requireCompany(UUID id) {
        return companyRepository.findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Company not found."));
    }
}
