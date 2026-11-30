package com.personnelservice.personnel_service.domain.company.controller;

import java.net.URI;
import java.util.UUID;

import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import com.personnelservice.personnel_service.domain.company.dto.CompanyDtos;
import com.personnelservice.personnel_service.domain.company.service.CompanyService;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/company")
@RequiredArgsConstructor
public class CompanyController {
    private final CompanyService companyService;

    @PostMapping
    public ResponseEntity<CompanyDtos.Response> create(@Valid @RequestBody CompanyDtos.Request request) {
        CompanyDtos.Response company = companyService.create(request);
        URI location = ServletUriComponentsBuilder.fromCurrentRequestUri()
            .path("/{id}")
            .buildAndExpand(company.id())
            .toUri();

        return ResponseEntity.created(location).body(company);
    }

    @GetMapping
    public PagedModel<CompanyDtos.Response> list(
        @AuthenticationPrincipal Jwt principal,
        @PageableDefault(size = 20, sort = "id") Pageable pageable
    ) {
        return new PagedModel<>(companyService.list(principal, pageable));
    }

    @PutMapping("/{id}")
    public CompanyDtos.Response update(
        @AuthenticationPrincipal Jwt principal,
        @PathVariable("id") UUID id,
        @Valid @RequestBody CompanyDtos.UpdateRequest request
    ) {
        return companyService.update(principal, id, request);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deactivate(@AuthenticationPrincipal Jwt principal, @PathVariable("id") UUID id) {
        companyService.deactivate(principal, id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}")
    public CompanyDtos.Response findById(@AuthenticationPrincipal Jwt principal, @PathVariable("id") UUID id) {
        return companyService.findById(principal, id);
    }
}
