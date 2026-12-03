package com.payrollsevice.payroll_service.adjustment;

import java.net.URI;
import java.util.List;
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
@RequestMapping("/payroll/{payrollId}/adjustments")
@RequiredArgsConstructor
public class PayrollAdjustmentController {
    private final PayrollAdjustmentService service;

    @PostMapping("/preview")
    public ResponseEntity<AdjustmentDtos.Preview> preview(@PathVariable UUID payrollId,
            @Valid @RequestBody AdjustmentDtos.Request request, @AuthenticationPrincipal Jwt principal) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.preview(payrollId, request, principal));
    }

    @PostMapping
    public ResponseEntity<AdjustmentDtos.Response> create(@PathVariable UUID payrollId,
            @Valid @RequestBody AdjustmentDtos.Request request, @AuthenticationPrincipal Jwt principal) {
        var result = service.create(payrollId, request, principal);
        URI location = ServletUriComponentsBuilder.fromCurrentRequestUri().path("/{sequence}")
            .buildAndExpand(result.metadata().sequence()).toUri();
        return ResponseEntity.created(location).cacheControl(CacheControl.noStore()).body(result);
    }

    @GetMapping
    public ResponseEntity<List<AdjustmentDtos.Summary>> list(@PathVariable UUID payrollId, @AuthenticationPrincipal Jwt principal) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.list(payrollId, principal));
    }

    @GetMapping("/{sequence}")
    public ResponseEntity<AdjustmentDtos.Response> find(@PathVariable UUID payrollId, @PathVariable int sequence,
            @AuthenticationPrincipal Jwt principal) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.find(payrollId, sequence, principal));
    }
}
