/*
 * Copyright (c) 2010-2026 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.core.io.rest.auth.internal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.jose4j.base64url.Base64Url;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.auth.ManagedUser;
import org.openhab.core.auth.PendingToken;
import org.openhab.core.auth.Role;
import org.openhab.core.auth.UserRegistry;
import org.openhab.core.auth.UserSession;
import org.openhab.core.io.json.InstantTypeAdapter;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;

import jakarta.ws.rs.core.Cookie;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;

/**
 * Tests for {@link TokenResource}.
 *
 * @author Gabor Bicskei - Initial contribution
 * @author Dan Cunningham - Tests for adding sessions through the registry and for expired sessions
 * @author Dan Cunningham - Tests for refreshing sessions and exchanging authorization codes through the registry
 */
@NonNullByDefault
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
public class TokenResourceTest {

    /** PKCE code verifier and its S256 code challenge, taken from RFC 7636 Appendix B. */
    private static final String CODE_VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
    private static final String CODE_CHALLENGE = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";

    private static final String MAIN_UI = "http://openhab.local:8080";

    private @NonNullByDefault({}) TokenResource tokenResource;

    private @Mock @NonNullByDefault({}) UserRegistry userRegistryMock;
    private @Mock @NonNullByDefault({}) JwtHelper jwtHelperMock;
    private @Mock @NonNullByDefault({}) SecurityContext securityContextMock;

    @BeforeEach
    public void setup() {
        tokenResource = new TokenResource(userRegistryMock, jwtHelperMock);
        when(jwtHelperMock.getJwtAccessToken(any(), any(), any(), eq(TokenResource.TOKEN_LIFETIME)))
                .thenReturn("mock.jwt.token");
        when(userRegistryMock.refreshUserSession(any(), any())).thenReturn(true);
        when(userRegistryMock.exchangePendingToken(any(), any(), any())).thenReturn(true);
    }

    // --- Helper methods ---

    /**
     * Calls TokenResource.getToken with proper null handling for parameters that are nullable at runtime
     * but declared as @NonNull due to class-level @NonNullByDefault on TokenResource.
     */
    @NonNullByDefault({})
    private Response callGetToken(String grantType, String code, String redirectUri, String clientId,
            String refreshToken, String codeVerifier, boolean useCookie, Cookie sessionCookie) {
        return tokenResource.getToken(grantType, code, redirectUri, clientId, refreshToken, codeVerifier, useCookie,
                sessionCookie);
    }

    /**
     * Calls TokenResource.deleteSession with proper null handling.
     */
    @NonNullByDefault({})
    private Response callDeleteSession(String refreshToken, String id, Cookie sessionCookie,
            SecurityContext securityContext) {
        return tokenResource.deleteSession(refreshToken, id, sessionCookie, securityContext);
    }

    /**
     * Asserts that the response is a token endpoint error response (HTTP 400) carrying a
     * {@link TokenResponseErrorDTO} with the expected RFC 6749 error code.
     */
    private void assertTokenError(Response response, String expectedError) {
        assertEquals(400, response.getStatus());
        TokenResponseErrorDTO error = assertInstanceOf(TokenResponseErrorDTO.class, response.getEntity());
        assertEquals(expectedError, error.error);
    }

    /**
     * Creates a user with a pending token carrying the S256 {@link #CODE_CHALLENGE}, as issued by the
     * authorization endpoint (PKCE is mandatory).
     */
    private ManagedUser createUserWithPendingToken(String username, String authCode, String clientId,
            String redirectUri, String scope) {
        return createUserWithPendingToken(username, authCode, clientId, redirectUri, scope, CODE_CHALLENGE, "S256");
    }

    @NonNullByDefault({})
    private ManagedUser createUserWithPendingToken(String username, String authCode, String clientId,
            String redirectUri, String scope, String codeChallenge, String codeChallengeMethod) {
        ManagedUser user = new ManagedUser(username, "salt", "hash");
        user.setRoles(new HashSet<>(Set.of(Role.ADMIN)));
        PendingToken pendingToken = new PendingToken(authCode, clientId, redirectUri, scope, codeChallenge,
                codeChallengeMethod);
        user.setPendingToken(pendingToken);
        return user;
    }

    private ManagedUser createUserWithSession(String username, String refreshToken, String sessionId, String clientId,
            String redirectUri, String scope) {
        ManagedUser user = new ManagedUser(username, "salt", "hash");
        user.setRoles(new HashSet<>(Set.of(Role.ADMIN)));
        UserSession session = new UserSession(sessionId, refreshToken, clientId, redirectUri, scope);
        user.setSessions(new ArrayList<>(List.of(session)));
        return user;
    }

    // --- Authorization Code Grant ---

    @Test
    public void authorizationCodeGrantHappyPath() {
        String authCode = UUID.randomUUID().toString();
        ManagedUser user = createUserWithPendingToken("testuser", authCode, "test-client", "http://localhost/callback",
                "admin");
        when(userRegistryMock.getAll()).thenReturn(List.of(user));

        Response response = callGetToken("authorization_code", authCode, "http://localhost/callback", "test-client",
                null, CODE_VERIFIER, false, null);

        assertEquals(200, response.getStatus());
        assertNotNull(response.getEntity());
        assertInstanceOf(TokenResponseDTO.class, response.getEntity());
        TokenResponseDTO dto = (TokenResponseDTO) response.getEntity();
        assertEquals("mock.jwt.token", dto.access_token);
        assertEquals("bearer", dto.token_type);
        assertEquals(TokenResource.TOKEN_LIFETIME * 60, dto.expires_in);
        assertNotNull(dto.refresh_token);
        assertEquals("admin", dto.scope);

        // The code is exchanged for the session through the registry, which accepts it once and enforces the limit
        verify(userRegistryMock).exchangePendingToken(eq(user), eq(authCode),
                argThat(session -> session.getRefreshToken().equals(dto.refresh_token)));
        verify(userRegistryMock, never()).addUserSession(any(), any());
    }

    @Test
    public void expiredAuthorizationCodeIsRefused() {
        String authCode = UUID.randomUUID().toString();
        ManagedUser user = createUserWithPendingToken("testuser", authCode, "test-client", "http://localhost/callback",
                "admin");
        user.setPendingToken(createdAt(Objects.requireNonNull(user.getPendingToken()),
                Instant.now().minus(PendingToken.LIFETIME).minusSeconds(1)));
        when(userRegistryMock.getAll()).thenReturn(List.of(user));

        Response response = callGetToken("authorization_code", authCode, "http://localhost/callback", "test-client",
                null, CODE_VERIFIER, false, null);

        assertTokenError(response, "invalid_grant");
        verify(userRegistryMock, never()).exchangePendingToken(any(), any(), any());
    }

    /**
     * The code can be used by a request sent at the same time, or be cancelled, after it was read.
     */
    @Test
    public void authorizationCodeNoLongerPendingIsRefused() {
        String authCode = UUID.randomUUID().toString();
        ManagedUser user = createUserWithPendingToken("testuser", authCode, "test-client", "http://localhost/callback",
                "admin");
        when(userRegistryMock.getAll()).thenReturn(List.of(user));
        when(userRegistryMock.exchangePendingToken(any(), any(), any())).thenReturn(false);

        Response response = callGetToken("authorization_code", authCode, "http://localhost/callback", "test-client",
                null, CODE_VERIFIER, false, null);

        assertTokenError(response, "invalid_grant");
    }

    private static PendingToken createdAt(PendingToken pendingToken, Instant createdTime) {
        Gson gson = new GsonBuilder().registerTypeAdapter(Instant.class, new InstantTypeAdapter()).create();
        JsonObject json = gson.toJsonTree(pendingToken).getAsJsonObject();
        json.addProperty("createdTime", createdTime.toString());
        return Objects.requireNonNull(gson.fromJson(json, PendingToken.class));
    }

    @Test
    public void authorizationCodeGrantWrongClientId() {
        String authCode = UUID.randomUUID().toString();
        ManagedUser user = createUserWithPendingToken("testuser", authCode, "correct-client",
                "http://localhost/callback", "admin");
        when(userRegistryMock.getAll()).thenReturn(List.of(user));

        Response response = callGetToken("authorization_code", authCode, "http://localhost/callback", "wrong-client",
                null, CODE_VERIFIER, false, null);

        assertTokenError(response, "invalid_grant");
    }

    @Test
    public void authorizationCodeGrantWrongRedirectUri() {
        String authCode = UUID.randomUUID().toString();
        ManagedUser user = createUserWithPendingToken("testuser", authCode, "test-client", "http://localhost/callback",
                "admin");
        when(userRegistryMock.getAll()).thenReturn(List.of(user));

        Response response = callGetToken("authorization_code", authCode, "http://localhost/wrong", "test-client", null,
                CODE_VERIFIER, false, null);

        assertTokenError(response, "invalid_grant");
    }

    @Test
    public void authorizationCodeGrantInvalidCode() {
        when(userRegistryMock.getAll()).thenReturn(List.of());

        Response response = callGetToken("authorization_code", "invalid-code", "http://localhost/callback",
                "test-client", null, null, false, null);

        assertTokenError(response, "invalid_grant");
    }

    // --- PKCE Validation ---

    @Test
    public void pkceS256ValidationSucceeds() throws Exception {
        String codeVerifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        String codeChallenge = Base64Url.encode(sha256.digest(codeVerifier.getBytes()));

        String authCode = UUID.randomUUID().toString();
        ManagedUser user = createUserWithPendingToken("testuser", authCode, "test-client", "http://localhost/callback",
                "admin", codeChallenge, "S256");
        when(userRegistryMock.getAll()).thenReturn(List.of(user));

        Response response = callGetToken("authorization_code", authCode, "http://localhost/callback", "test-client",
                null, codeVerifier, false, null);

        assertEquals(200, response.getStatus());
    }

    @Test
    public void pkceS256ValidationFailsWithWrongVerifier() throws Exception {
        String correctVerifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        String codeChallenge = Base64Url.encode(sha256.digest(correctVerifier.getBytes()));

        String authCode = UUID.randomUUID().toString();
        ManagedUser user = createUserWithPendingToken("testuser", authCode, "test-client", "http://localhost/callback",
                "admin", codeChallenge, "S256");
        when(userRegistryMock.getAll()).thenReturn(List.of(user));

        Response response = callGetToken("authorization_code", authCode, "http://localhost/callback", "test-client",
                null, "wrong-verifier", false, null);

        assertTokenError(response, "invalid_grant");
    }

    @Test
    public void pkcePlainMethodIsRejected() {
        // The 'plain' transformation is no longer supported, even when the verifier matches the challenge
        String codeVerifier = "plain-code-challenge";

        String authCode = UUID.randomUUID().toString();
        ManagedUser user = createUserWithPendingToken("testuser", authCode, "test-client", "http://localhost/callback",
                "admin", codeVerifier, "plain");
        when(userRegistryMock.getAll()).thenReturn(List.of(user));

        Response response = callGetToken("authorization_code", authCode, "http://localhost/callback", "test-client",
                null, codeVerifier, false, null);

        assertTokenError(response, "invalid_request");
        assertNotNull(user.getPendingToken());
        verify(userRegistryMock, never()).addUserSession(any(), any());
    }

    @Test
    public void pkceMissingVerifierWhenChallengePresent() {
        String authCode = UUID.randomUUID().toString();
        ManagedUser user = createUserWithPendingToken("testuser", authCode, "test-client", "http://localhost/callback",
                "admin", "some-challenge", "S256");
        when(userRegistryMock.getAll()).thenReturn(List.of(user));

        // codeVerifier is null
        Response response = callGetToken("authorization_code", authCode, "http://localhost/callback", "test-client",
                null, null, false, null);

        assertTokenError(response, "invalid_grant");
    }

    @Test
    public void pendingTokenWithoutPkceIsRejected() {
        // A pending token without a code challenge (e.g. persisted before PKCE was enforced) must not be
        // exchangeable, even if the client sends a verifier
        String authCode = UUID.randomUUID().toString();
        ManagedUser user = createUserWithPendingToken("testuser", authCode, "test-client", "http://localhost/callback",
                "admin", null, null);
        when(userRegistryMock.getAll()).thenReturn(List.of(user));

        Response response = callGetToken("authorization_code", authCode, "http://localhost/callback", "test-client",
                null, CODE_VERIFIER, false, null);

        assertTokenError(response, "invalid_grant");
        assertNotNull(user.getPendingToken());
        verify(userRegistryMock, never()).addUserSession(any(), any());
    }

    // --- Refresh Token Grant ---

    @Test
    public void refreshTokenGrantHappyPath() {
        String refreshToken = UUID.randomUUID().toString().replace("-", "");
        String sessionId = UUID.randomUUID().toString();
        ManagedUser user = createUserWithSession("testuser", refreshToken, sessionId, "test-client",
                "http://localhost/callback", "admin");
        when(userRegistryMock.getAll()).thenReturn(List.of(user));

        Response response = callGetToken("refresh_token", null, null, "test-client", refreshToken, null, false, null);

        assertEquals(200, response.getStatus());
        assertInstanceOf(TokenResponseDTO.class, response.getEntity());
        TokenResponseDTO dto = (TokenResponseDTO) response.getEntity();
        assertEquals("mock.jwt.token", dto.access_token);
        assertEquals(refreshToken, dto.refresh_token);
    }

    @Test
    public void refreshTokenGrantJustBeforeExpiryIsAccepted() {
        String refreshToken = UUID.randomUUID().toString().replace("-", "");
        ManagedUser user = createUserWithSession("testuser", refreshToken, UUID.randomUUID().toString(), "test-client",
                "http://localhost/callback", "admin");
        UserSession session = user.getSessions().getFirst();
        session.setLastRefreshTime(Date.from(Instant.now().minus(UserSession.MAX_IDLE_TIME).plus(Duration.ofHours(1))));
        when(userRegistryMock.getAll()).thenReturn(List.of(user));

        Response response = callGetToken("refresh_token", null, null, "test-client", refreshToken, null, false, null);

        assertEquals(200, response.getStatus());
        verify(userRegistryMock, never()).removeUserSession(any(), any());
    }

    @Test
    public void refreshTokenGrantForExpiredSessionIsRefusedAndRemovesTheSession() {
        String refreshToken = UUID.randomUUID().toString().replace("-", "");
        ManagedUser user = createUserWithSession("testuser", refreshToken, UUID.randomUUID().toString(), "test-client",
                "http://localhost/callback", "admin");
        UserSession session = user.getSessions().getFirst();
        session.setLastRefreshTime(
                Date.from(Instant.now().minus(UserSession.MAX_IDLE_TIME).minus(Duration.ofHours(1))));
        when(userRegistryMock.getAll()).thenReturn(List.of(user));

        Response response = callGetToken("refresh_token", null, null, "test-client", refreshToken, null, false, null);

        // the same answer as for an unknown refresh token
        assertTokenError(response, "invalid_grant");
        verify(userRegistryMock).removeUserSession(user, session);
        verify(jwtHelperMock, never()).getJwtAccessToken(any(), any(), any(), anyInt());
    }

    @Test
    public void refreshTokenGrantIsRecordedThroughTheRegistry() {
        String refreshToken = UUID.randomUUID().toString().replace("-", "");
        ManagedUser user = createUserWithSession("testuser", refreshToken, UUID.randomUUID().toString(), "test-client",
                "http://localhost/callback", "admin");
        when(userRegistryMock.getAll()).thenReturn(List.of(user));

        Response response = callGetToken("refresh_token", null, null, "test-client", refreshToken, null, false, null);

        assertEquals(200, response.getStatus());
        verify(userRegistryMock).refreshUserSession(user, user.getSessions().getFirst());
        verify(userRegistryMock, never()).update(any());
    }

    /**
     * The session can be removed between reading it and refreshing it, by signing out or by removing the user.
     */
    @Test
    public void refreshTokenGrantForSessionRemovedMeanwhileIsRefused() {
        String refreshToken = UUID.randomUUID().toString().replace("-", "");
        ManagedUser user = createUserWithSession("testuser", refreshToken, UUID.randomUUID().toString(), "test-client",
                "http://localhost/callback", "admin");
        when(userRegistryMock.getAll()).thenReturn(List.of(user));
        when(userRegistryMock.refreshUserSession(any(), any())).thenReturn(false);

        Response response = callGetToken("refresh_token", null, null, "test-client", refreshToken, null, false, null);

        assertTokenError(response, "invalid_grant");
        verify(jwtHelperMock, never()).getJwtAccessToken(any(), any(), any(), anyInt());
    }

    @Test
    public void refreshTokenGrantMissingRefreshToken() {
        Response response = callGetToken("refresh_token", null, null, "test-client", null, null, false, null);

        assertTokenError(response, "invalid_request");
    }

    @Test
    public void refreshTokenGrantInvalidRefreshToken() {
        when(userRegistryMock.getAll()).thenReturn(List.of());

        Response response = callGetToken("refresh_token", null, null, "test-client", "invalid-refresh-token", null,
                false, null);

        assertTokenError(response, "invalid_grant");
    }

    @Test
    public void refreshTokenGrantWithSessionCookieValidation() {
        String refreshToken = UUID.randomUUID().toString().replace("-", "");
        String sessionId = UUID.randomUUID().toString();
        ManagedUser user = createUserWithSession("testuser", refreshToken, sessionId, "test-client",
                "http://localhost/callback", "admin");
        // Mark session as requiring cookie
        user.getSessions().get(0).setSessionCookie(true);
        when(userRegistryMock.getAll()).thenReturn(List.of(user));

        // Provide matching cookie
        Cookie sessionCookie = new Cookie.Builder(TokenResource.SESSIONID_COOKIE_NAME).value(sessionId).build();

        Response response = callGetToken("refresh_token", null, null, "test-client", refreshToken, null, false,
                sessionCookie);

        assertEquals(200, response.getStatus());
        verify(jwtHelperMock).getJwtAccessToken(user, "test-client", "admin", TokenResource.TOKEN_LIFETIME);
    }

    @Test
    public void refreshTokenGrantWithMissingSessionCookieFails() {
        String refreshToken = UUID.randomUUID().toString().replace("-", "");
        String sessionId = UUID.randomUUID().toString();
        ManagedUser user = createUserWithSession("testuser", refreshToken, sessionId, "test-client",
                "http://localhost/callback", "admin");
        // Mark session as requiring cookie
        user.getSessions().get(0).setSessionCookie(true);
        when(userRegistryMock.getAll()).thenReturn(List.of(user));

        // No cookie provided
        Response response = callGetToken("refresh_token", null, null, "test-client", refreshToken, null, false, null);

        assertTokenError(response, "invalid_grant");
    }

    @Test
    public void refreshTokenGrantWithWrongSessionCookieFails() {
        String refreshToken = UUID.randomUUID().toString().replace("-", "");
        String sessionId = UUID.randomUUID().toString();
        ManagedUser user = createUserWithSession("testuser", refreshToken, sessionId, "test-client",
                "http://localhost/callback", "admin");
        user.getSessions().get(0).setSessionCookie(true);
        when(userRegistryMock.getAll()).thenReturn(List.of(user));

        // Wrong cookie value
        Cookie wrongCookie = new Cookie.Builder(TokenResource.SESSIONID_COOKIE_NAME).value("wrong-session-id").build();

        Response response = callGetToken("refresh_token", null, null, "test-client", refreshToken, null, false,
                wrongCookie);

        assertTokenError(response, "invalid_grant");
    }

    /**
     * RFC 6749 lets a public client leave out client_id when refreshing. The new token is still issued for the client
     * the session belongs to.
     */
    @Test
    public void refreshTokenGrantWithoutClientIdUsesTheSessionsClient() {
        String refreshToken = UUID.randomUUID().toString().replace("-", "");
        String sessionId = UUID.randomUUID().toString();
        ManagedUser user = createUserWithSession("testuser", refreshToken, sessionId, MAIN_UI, MAIN_UI, "admin");
        when(userRegistryMock.getAll()).thenReturn(List.of(user));

        Response response = callGetToken("refresh_token", null, null, null, refreshToken, null, false, null);

        assertEquals(200, response.getStatus());
        verify(jwtHelperMock).getJwtAccessToken(user, MAIN_UI, "admin", TokenResource.TOKEN_LIFETIME);
    }

    /**
     * A refresh token only works for the client it was issued to, even with the right session cookie.
     */
    @ParameterizedTest
    @ValueSource(strings = { "", "https://attacker.example", MAIN_UI + "/" })
    public void refreshTokenGrantForAnotherClientFails(String clientId) {
        String refreshToken = UUID.randomUUID().toString().replace("-", "");
        String sessionId = UUID.randomUUID().toString();
        ManagedUser user = createUserWithSession("testuser", refreshToken, sessionId, MAIN_UI, MAIN_UI, "admin");
        user.getSessions().get(0).setSessionCookie(true);
        when(userRegistryMock.getAll()).thenReturn(List.of(user));
        Cookie sessionCookie = new Cookie.Builder(TokenResource.SESSIONID_COOKIE_NAME).value(sessionId).build();

        Response response = callGetToken("refresh_token", null, MAIN_UI, clientId, refreshToken, null, false,
                sessionCookie);

        assertTokenError(response, "invalid_grant");
        verify(jwtHelperMock, never()).getJwtAccessToken(any(), any(), any(), anyInt());
    }

    // --- Unsupported Grant Type ---

    @Test
    public void unsupportedGrantTypeReturns400() {
        Response response = callGetToken("client_credentials", null, null, "test-client", null, null, false, null);

        assertTokenError(response, "unsupported_grant_type");
    }

    // --- Sessions Endpoint ---

    @Test
    public void getSessionsUnauthenticatedReturns401() {
        when(securityContextMock.getUserPrincipal()).thenReturn(null);

        Response response = tokenResource.getSessions(securityContextMock);

        assertEquals(401, response.getStatus());
    }

    @Test
    public void getSessionsUserNotFoundReturns404() {
        Principal principal = mock(Principal.class);
        when(principal.getName()).thenReturn("nonexistent");
        when(securityContextMock.getUserPrincipal()).thenReturn(principal);
        when(userRegistryMock.get("nonexistent")).thenReturn(null);

        Response response = tokenResource.getSessions(securityContextMock);

        assertEquals(404, response.getStatus());
    }

    @Test
    public void getSessionsForAuthenticatedUserReturns200() {
        Principal principal = mock(Principal.class);
        when(principal.getName()).thenReturn("testuser");
        when(securityContextMock.getUserPrincipal()).thenReturn(principal);
        ManagedUser user = new ManagedUser("testuser", "salt", "hash");
        user.setRoles(new HashSet<>(Set.of(Role.ADMIN)));
        UserSession session = new UserSession(UUID.randomUUID().toString(), "rt", "cid", "http://localhost/callback",
                "admin");
        user.setSessions(new ArrayList<>(List.of(session)));
        when(userRegistryMock.get("testuser")).thenReturn(user);

        Response response = tokenResource.getSessions(securityContextMock);

        assertEquals(200, response.getStatus());
    }

    @Test
    public void expiredSessionsAreNotListed() throws Exception {
        Principal principal = mock(Principal.class);
        when(principal.getName()).thenReturn("testuser");
        when(securityContextMock.getUserPrincipal()).thenReturn(principal);
        ManagedUser user = new ManagedUser("testuser", "salt", "hash");
        UserSession active = new UserSession(UUID.randomUUID().toString(), "rt1", "active-client",
                "http://localhost/callback", "admin");
        UserSession expired = new UserSession(UUID.randomUUID().toString(), "rt2", "expired-client",
                "http://localhost/callback", "admin");
        expired.setLastRefreshTime(Date.from(Instant.now().minus(UserSession.MAX_IDLE_TIME).minus(Duration.ofDays(1))));
        user.setSessions(new ArrayList<>(List.of(active, expired)));
        when(userRegistryMock.get("testuser")).thenReturn(user);

        Response response = tokenResource.getSessions(securityContextMock);

        String sessions = new String(((InputStream) response.getEntity()).readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(sessions.contains("active-client"));
        assertFalse(sessions.contains("expired-client"));
    }

    // --- API Tokens Endpoint ---

    @Test
    public void getApiTokensUnauthenticatedReturns401() {
        when(securityContextMock.getUserPrincipal()).thenReturn(null);

        Response response = tokenResource.getApiTokens(securityContextMock);

        assertEquals(401, response.getStatus());
    }

    @Test
    public void getApiTokensUserNotFoundReturns404() {
        Principal principal = mock(Principal.class);
        when(principal.getName()).thenReturn("nonexistent");
        when(securityContextMock.getUserPrincipal()).thenReturn(principal);
        when(userRegistryMock.get("nonexistent")).thenReturn(null);

        Response response = tokenResource.getApiTokens(securityContextMock);

        assertEquals(404, response.getStatus());
    }

    // --- Remove API Token Endpoint ---

    @Test
    public void removeApiTokenUnauthenticatedReturns401() {
        when(securityContextMock.getUserPrincipal()).thenReturn(null);

        Response response = tokenResource.removeApiToken(securityContextMock, "tokenname");

        assertEquals(401, response.getStatus());
    }

    @Test
    public void removeApiTokenNotFoundReturns404() {
        Principal principal = mock(Principal.class);
        when(principal.getName()).thenReturn("testuser");
        when(securityContextMock.getUserPrincipal()).thenReturn(principal);
        ManagedUser user = new ManagedUser("testuser", "salt", "hash");
        user.setRoles(new HashSet<>(Set.of(Role.ADMIN)));
        when(userRegistryMock.get("testuser")).thenReturn(user);

        Response response = tokenResource.removeApiToken(securityContextMock, "nonexistent");

        assertEquals(404, response.getStatus());
    }

    // --- Logout Endpoint ---

    @Test
    public void logoutByRefreshTokenSucceeds() {
        String refreshToken = UUID.randomUUID().toString().replace("-", "");
        String sessionId = UUID.randomUUID().toString();
        Principal principal = mock(Principal.class);
        when(principal.getName()).thenReturn("testuser");
        when(securityContextMock.getUserPrincipal()).thenReturn(principal);
        ManagedUser user = createUserWithSession("testuser", refreshToken, sessionId, "test-client",
                "http://localhost/callback", "admin");
        when(userRegistryMock.get("testuser")).thenReturn(user);

        Response response = callDeleteSession(refreshToken, null, null, securityContextMock);

        assertEquals(200, response.getStatus());
        verify(userRegistryMock).removeUserSession(eq(user), any(UserSession.class));
    }

    @Test
    public void logoutBySessionIdSucceeds() {
        String refreshToken = UUID.randomUUID().toString().replace("-", "");
        String sessionId = UUID.randomUUID().toString();
        Principal principal = mock(Principal.class);
        when(principal.getName()).thenReturn("testuser");
        when(securityContextMock.getUserPrincipal()).thenReturn(principal);
        ManagedUser user = createUserWithSession("testuser", refreshToken, sessionId, "test-client",
                "http://localhost/callback", "admin");
        when(userRegistryMock.get("testuser")).thenReturn(user);

        // The id parameter matches the prefix of the session ID (before first '-')
        String sessionPrefix = sessionId.split("-")[0];
        Response response = callDeleteSession(null, sessionPrefix, null, securityContextMock);

        assertEquals(200, response.getStatus());
        verify(userRegistryMock).removeUserSession(eq(user), any(UserSession.class));
    }

    @Test
    public void logoutUnauthenticatedReturns401() {
        when(securityContextMock.getUserPrincipal()).thenReturn(null);

        Response response = callDeleteSession("some-token", null, null, securityContextMock);

        assertEquals(401, response.getStatus());
    }

    @Test
    public void logoutSessionNotFoundReturns404() {
        Principal principal = mock(Principal.class);
        when(principal.getName()).thenReturn("testuser");
        when(securityContextMock.getUserPrincipal()).thenReturn(principal);
        ManagedUser user = new ManagedUser("testuser", "salt", "hash");
        user.setRoles(new HashSet<>(Set.of(Role.ADMIN)));
        when(userRegistryMock.get("testuser")).thenReturn(user);

        Response response = callDeleteSession("nonexistent-token", null, null, securityContextMock);

        assertEquals(404, response.getStatus());
    }

    @Test
    public void logoutWithMatchingSessionCookieReplacesIt() {
        String refreshToken = UUID.randomUUID().toString().replace("-", "");
        String sessionId = UUID.randomUUID().toString();
        Principal principal = mock(Principal.class);
        when(principal.getName()).thenReturn("testuser");
        when(securityContextMock.getUserPrincipal()).thenReturn(principal);
        ManagedUser user = createUserWithSession("testuser", refreshToken, sessionId, "test-client",
                "http://localhost/callback", "admin");
        when(userRegistryMock.get("testuser")).thenReturn(user);

        Cookie sessionCookie = new Cookie.Builder(TokenResource.SESSIONID_COOKIE_NAME).value(sessionId).build();

        Response response = callDeleteSession(refreshToken, null, sessionCookie, securityContextMock);

        assertEquals(200, response.getStatus());
        // The cookie should be replaced with a new random value
        assertNotNull(response.getHeaders().get("Set-Cookie"));
    }

    // --- Session Cookie for Root Redirect URIs ---

    @Test
    public void authCodeGrantWithCookieForRootUri() {
        String authCode = UUID.randomUUID().toString();
        ManagedUser user = createUserWithPendingToken("testuser", authCode, "test-client", "http://localhost/",
                "admin");
        when(userRegistryMock.getAll()).thenReturn(List.of(user));

        Response response = callGetToken("authorization_code", authCode, "http://localhost/", "test-client", null,
                CODE_VERIFIER, true, null);

        assertEquals(200, response.getStatus());
        // Should have Set-Cookie header for root URI
        assertNotNull(response.getHeaders().get("Set-Cookie"));
        // Session should be marked with cookie flag
        verify(userRegistryMock).exchangePendingToken(eq(user), eq(authCode), argThat(UserSession::hasSessionCookie));
    }

    @Test
    public void authCodeGrantWithCookieForNonRootUriReturns400() {
        String authCode = UUID.randomUUID().toString();
        ManagedUser user = createUserWithPendingToken("testuser", authCode, "test-client", "http://localhost/some/path",
                "admin");
        when(userRegistryMock.getAll()).thenReturn(List.of(user));

        Response response = callGetToken("authorization_code", authCode, "http://localhost/some/path", "test-client",
                null, CODE_VERIFIER, true, null);

        // Non-root redirect URI with useCookie should fail
        assertTokenError(response, "unauthorized_client");
    }
}
