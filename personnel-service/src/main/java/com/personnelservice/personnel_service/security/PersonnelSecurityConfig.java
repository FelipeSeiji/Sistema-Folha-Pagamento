package com.personnelservice.personnel_service.security;

import static org.springframework.security.authorization.AuthorityAuthorizationManager.hasRole;
import static org.springframework.security.authorization.AuthorizationManagers.allOf;

import java.time.Instant;
import java.util.Collection;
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
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
public class PersonnelSecurityConfig {
    @Bean
    OAuth2TokenValidator<Jwt> requireJwtExpiration() {
        return new JwtClaimValidator<Instant>(JwtClaimNames.EXP, Objects::nonNull);
    }

    @Bean
    SecurityFilterChain personnelSecurity(HttpSecurity http) {
        return http
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .csrf(AbstractHttpConfigurer::disable)
            .authorizeHttpRequests(requests -> requests
                .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                .requestMatchers("/internal/payroll-input", "/internal/employment-contract/{id}/company")
                .hasAuthority("SCOPE_personnel.payroll.read")
                .requestMatchers(HttpMethod.POST, "/company", "/company/")
                .access(allOf(hasRole("HR"), hasRole("COMPANY_ADMIN")))
                .requestMatchers("/company", "/company/**").hasRole("HR")
                .requestMatchers("/employment-contract", "/employment-contract/**", "/salary-history", "/salary-history/**",
                    "/department", "/department/**", "/job-position", "/job-position/**",
                    "/employee", "/employee/**")
                .hasRole("HR")
                .anyRequest().denyAll())
            .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> jwt.jwtAuthenticationConverter(personnelAuthorities())))
            .build();
    }

    private static JwtAuthenticationConverter personnelAuthorities() {
        var scopes = new JwtGrantedAuthoritiesConverter();
        var converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            var authorities = scopes.convert(jwt);
            if (jwt.getClaims().get("realm_access") instanceof Map<?, ?> realmAccess
                    && realmAccess.get("roles") instanceof Collection<?> roles) {
                for (String role : new String[] {"HR", "COMPANY_ADMIN"}) {
                    if (roles.contains(role)) {
                        authorities.add(new SimpleGrantedAuthority("ROLE_" + role));
                    }
                }
            }
            return authorities;
        });
        return converter;
    }
}
