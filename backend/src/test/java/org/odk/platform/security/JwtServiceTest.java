package org.odk.platform.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Base64;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.security.oauth2.jwt.JwtException;

import static org.junit.jupiter.api.Assertions.*;

class JwtServiceTest {

    private JwtService jwtService;

    @BeforeEach
    void setUp() {
        jwtService = new JwtService();
        ReflectionTestUtils.setField(jwtService, "secretKey",
                "dGVzdC1qd3Qtc2VjcmV0LWtleS10aGF0LWlzLWF0LWxlYXN0LTMyLWJ5dGVzLWxvbmc=");
        ReflectionTestUtils.setField(jwtService, "jwtExpiration", 3_600_000L);
        ReflectionTestUtils.setField(jwtService, "refreshExpiration", 86_400_000L);
    }

    @Test
    void generateToken_WithValidUserDetails_ReturnsToken() {
        // Arrange
        UserDetails userDetails = User.builder()
                .username("testuser")
                .password("password")
                .authorities(List.of(new SimpleGrantedAuthority("ROLE_USER")))
                .build();

        // Act
        String token = jwtService.generateToken(userDetails);

        // Assert
        assertNotNull(token);
        assertFalse(token.isEmpty());
        assertTrue(token.contains(".")); // JWT has 3 parts separated by dots
    }

    @Test
    void generateRefreshToken_WithValidUserDetails_ReturnsToken() {
        // Arrange
        UserDetails userDetails = User.builder()
                .username("testuser")
                .password("password")
                .authorities(List.of(new SimpleGrantedAuthority("ROLE_USER")))
                .build();

        // Act
        String refreshToken = jwtService.generateRefreshToken(userDetails);

        // Assert
        assertNotNull(refreshToken);
        assertFalse(refreshToken.isEmpty());
        assertTrue(refreshToken.contains("."));
    }

    @Test
    void extractUsername_WithValidToken_ReturnsUsername() {
        // Arrange
        UserDetails userDetails = User.builder()
                .username("testuser")
                .password("password")
                .authorities(List.of(new SimpleGrantedAuthority("ROLE_USER")))
                .build();
        String token = jwtService.generateToken(userDetails);

        // Act
        String username = jwtService.extractUsername(token);

        // Assert
        assertEquals("testuser", username);
    }

    @Test
    void isTokenValid_WithValidTokenAndMatchingUser_ReturnsTrue() {
        // Arrange
        UserDetails userDetails = User.builder()
                .username("testuser")
                .password("password")
                .authorities(List.of(new SimpleGrantedAuthority("ROLE_USER")))
                .build();
        String token = jwtService.generateToken(userDetails);

        // Act
        boolean isValid = jwtService.isTokenValid(token, userDetails);

        // Assert
        assertTrue(isValid);
    }

    @Test
    void isTokenValid_WithValidTokenButDifferentUser_ReturnsFalse() {
        // Arrange
        UserDetails userDetails1 = User.builder()
                .username("testuser1")
                .password("password")
                .authorities(List.of(new SimpleGrantedAuthority("ROLE_USER")))
                .build();
        UserDetails userDetails2 = User.builder()
                .username("testuser2")
                .password("password")
                .authorities(List.of(new SimpleGrantedAuthority("ROLE_USER")))
                .build();
        String token = jwtService.generateToken(userDetails1);

        // Act
        boolean isValid = jwtService.isTokenValid(token, userDetails2);

        // Assert
        assertFalse(isValid);
    }

    @Test
    void getJwtExpiration_ReturnsPositiveValue() {
        // Act
        long expiration = jwtService.getJwtExpiration();

        // Assert
        assertTrue(expiration > 0);
    }

    @Test
    void getRefreshExpiration_ReturnsPositiveValue() {
        // Act
        long expiration = jwtService.getRefreshExpiration();

        // Assert
        assertTrue(expiration > 0);
        assertTrue(expiration > jwtService.getJwtExpiration()); // Refresh token should last longer
    }

    // The legacy token is formed independently of the new JOSE provider. It uses
    // the existing Base64 key, three-part HS256 wire format and numeric dates.
    private String legacyToken(String header, String payload) throws Exception {
        Base64.Encoder url = Base64.getUrlEncoder().withoutPadding();
        String input = url.encodeToString(header.getBytes(StandardCharsets.UTF_8))
                + "." + url.encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(Base64.getDecoder().decode(
                "dGVzdC1qd3Qtc2VjcmV0LWtleS10aGF0LWlzLWF0LWxlYXN0LTMyLWJ5dGVzLWxvbmc="), "HmacSHA256"));
        return input + "." + url.encodeToString(mac.doFinal(input.getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    void acceptsLegacyHs256TokenButRejectsTamperingAndInvalidClaims() throws Exception {
        long now = Instant.now().getEpochSecond();
        String hs256 = "{\"alg\":\"HS256\"}";
        String payload = "{\"sub\":\"testuser\",\"iat\":" + now + ",\"exp\":" + (now + 3600) + "}";
        String legacy = legacyToken(hs256, payload);
        assertEquals("testuser", jwtService.extractUsername(legacy));
        String[] segments = legacy.split("\\.");
        String changed = legacy.substring(0, legacy.lastIndexOf('.') + 1)
                + (segments[2].charAt(0) == 'A' ? "B" : "A") + segments[2].substring(1);
        assertThrows(JwtException.class, () -> jwtService.extractUsername(changed));
        assertThrows(JwtException.class, () -> jwtService.extractUsername(
                legacyToken("{\"alg\":\"HS384\"}", payload)));
        assertThrows(JwtException.class, () -> jwtService.extractUsername(
                legacyToken(hs256, "{\"sub\":\"testuser\"}")));
        assertThrows(JwtException.class, () -> jwtService.extractUsername(
                legacyToken(hs256, "{\"sub\":\"testuser\",\"exp\":" + (now - 1) + "}")));
        assertThrows(JwtException.class, () -> jwtService.extractUsername(
                legacyToken(hs256, "{\"sub\":\"testuser\",\"nbf\":" + (now + 60)
                    + ",\"exp\":" + (now + 3600) + "}")));
        assertThrows(JwtException.class, () -> jwtService.extractUsername("malformed"));
    }
}
