package org.odk.platform.security;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class CorsOriginConfigurationTest {
    @Test
    void configuredOriginsReplaceLocalDefaults() {
        var config = new SecurityConfig(mock(JwtAuthenticationFilter.class));
        ReflectionTestUtils.setField(config, "allowedOrigins",
                " https://collector.example.org, https://admin.example.org:8443 ");
        var request = new MockHttpServletRequest("GET", "/api/projects");
        var cors = config.corsConfigurationSource().getCorsConfiguration(request);
        assertNotNull(cors);
        assertEquals(List.of("https://collector.example.org", "https://admin.example.org:8443"),
                cors.getAllowedOrigins());
        assertEquals("https://collector.example.org", cors.checkOrigin("https://collector.example.org"));
        assertNull(cors.checkOrigin("https://untrusted.example.org"));
        assertNull(cors.checkOrigin("http://localhost:5173"));
        assertEquals(Boolean.TRUE, cors.getAllowCredentials());
    }

    @Test
    void explicitEmptyDisablesCorsAndDuplicatesAreRemoved() {
        assertEquals(List.of(), SecurityConfig.parseAllowedOrigins(" "));
        assertEquals(List.of("http://localhost:5173"),
                SecurityConfig.parseAllowedOrigins("http://localhost:5173, http://localhost:5173"));
    }

    @Test
    void invalidOrWildcardOriginsFailClosed() {
        for (String origin : List.of("*", "https://*.example.org", "null",
                "https://example.org/path", "https://user@example.org", "https://example.org?x=1",
                "https://example.org#fragment", "ftp://example.org", "https://example.org:0",
                "https://example.org:65536", "https://example.org,", "https://example.org:")) {
            assertThrows(IllegalArgumentException.class, () -> SecurityConfig.parseAllowedOrigins(origin), origin);
        }
    }
}
