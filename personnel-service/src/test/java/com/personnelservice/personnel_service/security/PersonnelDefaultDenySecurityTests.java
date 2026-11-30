package com.personnelservice.personnel_service.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PersonnelDefaultDenySecurityTests.TestRoutes.class)
class PersonnelDefaultDenySecurityTests {
    @LocalServerPort
    private int port;

    @MockitoBean
    private JwtDecoder decoder;

    @Autowired
    private TestRoutes routes;

    @BeforeEach
    void configureTokens() {
        when(decoder.decode("hr-admin")).thenReturn(Jwt.withTokenValue("hr-admin")
            .header("alg", "RS256").subject("test-user")
            .claim("realm_access", Map.of("roles", List.of("HR", "COMPANY_ADMIN")))
            .claim("scope", "personnel.payroll.read").build());
        when(decoder.decode("bad")).thenThrow(new BadJwtException("Invalid token"));
        routes.unlistedCalls.set(0);
    }

    @Test
    void blocksAnActualControllerWithoutAnExplicitRule() {
        for (String path : List.of("/security-test/unlisted", "/error")) {
            assertThat(status(path, null)).isEqualTo(401);
            assertThat(status(path, "bad")).isEqualTo(401);
            assertThat(status(path, "hr-admin")).isEqualTo(403);
        }
        assertThat(routes.unlistedCalls.get()).isZero();
    }

    @Test
    void preservesClientAndServerErrorsThroughInternalErrorDispatch() {
        assertThat(status("/employee/security-test/client-error", "hr-admin")).isEqualTo(400);
        assertThat(status("/employee/security-test/server-error", "hr-admin")).isEqualTo(500);
        assertThat(status("/employee/security-test/client-error", null)).isEqualTo(401);
        assertThat(status("/employee/security-test/server-error", null)).isEqualTo(401);
    }

    private int status(String path, String token) {
        var request = RestClient.create("http://127.0.0.1:" + port).get().uri(path);
        if (token != null) {
            request.headers(headers -> headers.setBearerAuth(token));
        }
        return request.exchange((sent, response) -> response.getStatusCode().value());
    }

    @RestController
    static class TestRoutes {
        final AtomicInteger unlistedCalls = new AtomicInteger();

        @GetMapping("/security-test/unlisted")
        String unlisted() {
            unlistedCalls.incrementAndGet();
            return "This route must never execute.";
        }

        @GetMapping("/employee/security-test/client-error")
        String clientError() {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Test client error");
        }

        @GetMapping("/employee/security-test/server-error")
        String serverError() {
            throw new IllegalStateException("Test server error");
        }
    }
}
