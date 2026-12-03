package com.payrollsevice.payroll_service.security;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import jakarta.servlet.DispatcherType;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;

@Configuration(proxyBeanMethods = false)
public class PayrollSecurityConfig {
    @Bean
    OAuth2TokenValidator<Jwt> requireJwtExpiration() {
        return new JwtClaimValidator<Instant>(JwtClaimNames.EXP, Objects::nonNull);
    }

    @Bean
    SecurityFilterChain financeSecurity(HttpSecurity http) {
        var paths = PathPatternRequestMatcher.withDefaults();
        var financeRoutes = new OrRequestMatcher(
                paths.matcher("/attendance-summary"), paths.matcher("/attendance-summary/{id}"),
                paths.matcher("/rubric"), paths.matcher("/rubric/{id}"),
                paths.matcher("/payroll/*/finance-report"), paths.matcher("/payroll/*/finance-report.csv"),
                paths.matcher("/payroll/*/calculate"), paths.matcher("/payroll/*/close"),
                paths.matcher(HttpMethod.POST, "/payroll/{id}/calculation-preview"),
                paths.matcher(HttpMethod.POST, "/payroll/{payrollId}/adjustments"),
                paths.matcher(HttpMethod.POST, "/payroll/{payrollId}/adjustments/preview"),
                paths.matcher(HttpMethod.GET, "/payroll/{payrollId}/adjustments"),
                paths.matcher(HttpMethod.HEAD, "/payroll/{payrollId}/adjustments"),
                paths.matcher(HttpMethod.GET, "/payroll/{payrollId}/adjustments/{sequence}"),
                paths.matcher(HttpMethod.HEAD, "/payroll/{payrollId}/adjustments/{sequence}"),
                paths.matcher(HttpMethod.POST, "/payroll/{payrollId}/adjustments/{sequence}/settlements"),
                paths.matcher(HttpMethod.GET, "/payroll/{payrollId}/adjustments/{sequence}/settlements"),
                paths.matcher(HttpMethod.HEAD, "/payroll/{payrollId}/adjustments/{sequence}/settlements"),
                paths.matcher(HttpMethod.GET, "/payroll/{payrollId}/adjustments/{sequence}/settlements/{id}"),
                paths.matcher(HttpMethod.HEAD, "/payroll/{payrollId}/adjustments/{sequence}/settlements/{id}"),
                paths.matcher(HttpMethod.POST, "/payroll/{id}/calculation-corrections"),
                paths.matcher(HttpMethod.GET, "/payroll/{id}/calculation-revisions"),
                paths.matcher(HttpMethod.HEAD, "/payroll/{id}/calculation-revisions"),
                paths.matcher(HttpMethod.GET, "/payroll/{id}/calculation-revisions/{revision}"),
                paths.matcher(HttpMethod.HEAD, "/payroll/{id}/calculation-revisions/{revision}"),
                paths.matcher(HttpMethod.GET, "/payroll/{id}/calculation-revisions/{revision}/replay"),
                paths.matcher(HttpMethod.HEAD, "/payroll/{id}/calculation-revisions/{revision}/replay"),
                paths.matcher(HttpMethod.GET, "/payroll/{id}/calculation-snapshot"),
                paths.matcher(HttpMethod.HEAD, "/payroll/{id}/calculation-snapshot"),
                paths.matcher(HttpMethod.GET, "/payroll/{id}/calculation-replay"),
                paths.matcher(HttpMethod.HEAD, "/payroll/{id}/calculation-replay"),
                paths.matcher(HttpMethod.GET, "/payroll"), paths.matcher(HttpMethod.HEAD, "/payroll"),
                paths.matcher(HttpMethod.GET, "/payroll/{id}"), paths.matcher(HttpMethod.HEAD, "/payroll/{id}"),
                paths.matcher(HttpMethod.GET, "/payroll/{id}/summary"),
                paths.matcher(HttpMethod.HEAD, "/payroll/{id}/summary"),
                paths.matcher(HttpMethod.POST, "/payroll"), paths.matcher(HttpMethod.DELETE, "/payroll/{id}"),
                paths.matcher(HttpMethod.POST, "/payroll/{id}/payslip-documents"),
                paths.matcher(HttpMethod.POST, "/payslip"), paths.matcher(HttpMethod.PUT, "/payslip/{id}"),
                paths.matcher(HttpMethod.DELETE, "/payslip/{id}"),
                paths.matcher(HttpMethod.GET, "/payslip"), paths.matcher(HttpMethod.GET, "/payslip/{id}"),
                paths.matcher(HttpMethod.HEAD, "/payslip"), paths.matcher(HttpMethod.HEAD, "/payslip/{id}"),
                paths.matcher(HttpMethod.GET, "/payslip/{id}/document"),
                paths.matcher(HttpMethod.HEAD, "/payslip/{id}/document"));
        return http
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .csrf(AbstractHttpConfigurer::disable)
            .authorizeHttpRequests(requests -> requests
                .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                .requestMatchers(financeRoutes).hasRole("FINANCE")
                .anyRequest().denyAll())
            .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> jwt.jwtAuthenticationConverter(financeRoleConverter())))
            .build();
    }

    private static JwtAuthenticationConverter financeRoleConverter() {
        var converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            if (jwt.getClaims().get("realm_access") instanceof Map<?, ?> realmAccess
                    && realmAccess.get("roles") instanceof Collection<?> roles
                    && roles.contains("FINANCE")) {
                return List.of(new SimpleGrantedAuthority("ROLE_FINANCE"));
            }
            return List.of();
        });
        return converter;
    }
}
