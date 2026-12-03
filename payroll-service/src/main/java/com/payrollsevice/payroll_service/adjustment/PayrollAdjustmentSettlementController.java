package com.payrollsevice.payroll_service.adjustment;

import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/payroll/{payrollId}/adjustments/{sequence}/settlements")
@RequiredArgsConstructor
public class PayrollAdjustmentSettlementController {
    private final PayrollAdjustmentSettlementService service;

    @PostMapping
    public ResponseEntity<SettlementDtos.Entry> create(@PathVariable UUID payrollId, @PathVariable int sequence,
            @Valid @RequestBody SettlementDtos.Request request, @AuthenticationPrincipal Jwt principal) {
        var result = service.create(payrollId, sequence, request, principal);
        var location = ServletUriComponentsBuilder.fromCurrentRequestUri().path("/{id}").buildAndExpand(result.id()).toUri();
        return ResponseEntity.created(location).cacheControl(CacheControl.noStore()).body(result);
    }

    @GetMapping
    public ResponseEntity<SettlementDtos.Overview> overview(@PathVariable UUID payrollId, @PathVariable int sequence,
            @AuthenticationPrincipal Jwt principal) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.overview(payrollId, sequence, principal));
    }

    @GetMapping("/{id}")
    public ResponseEntity<SettlementDtos.Entry> find(@PathVariable UUID payrollId, @PathVariable int sequence, @PathVariable UUID id,
            @AuthenticationPrincipal Jwt principal) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.find(payrollId, sequence, id, principal));
    }
}
