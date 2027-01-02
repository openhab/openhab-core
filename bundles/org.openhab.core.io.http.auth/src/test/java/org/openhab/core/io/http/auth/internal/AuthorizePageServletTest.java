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
package org.openhab.core.io.http.auth.internal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.openhab.core.auth.Authentication;
import org.openhab.core.auth.AuthenticationException;
import org.openhab.core.auth.AuthenticationProvider;
import org.openhab.core.auth.LoginLimiter;
import org.openhab.core.auth.ManagedUser;
import org.openhab.core.auth.PendingToken;
import org.openhab.core.auth.Role;
import org.openhab.core.auth.User;
import org.openhab.core.auth.UserRegistry;
import org.openhab.core.auth.UserSession;
import org.openhab.core.i18n.LocaleProvider;
import org.openhab.core.io.rest.auth.AuthFilter;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Tests the validation of the OAuth2 authorization request performed by the {@link AuthorizePageServlet}, which
 * decides where an authorization code may be delivered to.
 *
 * @author Holger Friedrich - Initial contribution
 * @author Dan Cunningham - Confirmation of redirect URIs on other origins
 * @author Dan Cunningham - Length limits and first administrator sign-up
 * @author Dan Cunningham - Tests for limiting failed logins
 * @author Dan Cunningham - Confirmation of host names that are not trusted yet
 */
@NonNullByDefault
public class AuthorizePageServletTest {

    private static final String CHALLENGE = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";

    /**
     * Builds a request as it would be served by openHAB reachable under the given origin.
     */
    private static HttpServletRequest request(String scheme, String serverName, int serverPort) {
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getScheme()).thenReturn(scheme);
        when(req.getServerName()).thenReturn(serverName);
        when(req.getServerPort()).thenReturn(serverPort);
        return req;
    }

    /**
     * The Main UI sends its own {@code window.location.origin} as redirect_uri, so the origin the request was served
     * on must be accepted - whatever host name, address or scheme openHAB happens to be reached under. A loopback
     * origin is nothing special here: it is accepted because it is the origin, not because it is loopback.
     */
    @ParameterizedTest
    @CsvSource({ //
            "http,  openhab.local, 8080, http://openhab.local:8080", //
            "http,  openhab,       8080, http://openhab:8080", //
            "http,  192.168.1.50,  8080, http://192.168.1.50:8080", //
            "https, openhab.local, 8443, https://openhab.local:8443", //
            "https, 192.168.1.50,  8443, https://192.168.1.50:8443", //
            // reaching openHAB on the machine it runs on, over either scheme
            "http,  localhost,     8080, http://localhost:8080", //
            "https, localhost,     8443, https://localhost:8443", //
            "http,  127.0.0.1,     8080, http://127.0.0.1:8080", //
            // URI.getHost() returns IPv6 literals enclosed in brackets, and so must the comparison cope with them
            "http,  [::1],         8080, http://[::1]:8080", //
            // an origin on a default port carries no port at all, but has to match the port of the request
            "http,  openhab.local, 80,   http://openhab.local", //
            "https, openhab.local, 443,  https://openhab.local", //
            // neither the scheme nor the host of an origin is case sensitive
            "http,  openhab.local, 8080, http://OPENHAB.LOCAL:8080", //
            "http,  localhost,     8080, HTTP://LOCALHOST:8080" })
    public void redirectUriOfServingOriginIsAccepted(String scheme, String serverName, int serverPort,
            String redirectUri) {
        assertTrue(AuthorizePageServlet.isSafeRedirectUri(request(scheme, serverName, serverPort), redirectUri));
    }

    /**
     * Anything which is not the serving origin is refused: this is what stops an authorization code from being
     * handed to a third party. Note that PKCE cannot prevent this, as an attacker luring the user into the
     * authorization request supplies the code challenge and knows the matching verifier.
     */
    @ParameterizedTest
    @CsvSource({ //
            // the attack described in GHSA-3523-gpwr-558p
            "http,  openhab.local, 8080, https://attacker.com", //
            "http,  openhab.local, 8080, http://attacker.com", //
            // a different port, host or scheme is a different origin
            "http,  openhab.local, 8080, http://openhab.local:8081", //
            "http,  openhab.local, 8080, https://openhab.local:8080", //
            "http,  openhab.local, 8080, http://evil.openhab.local:8080", //
            "https, openhab.local, 8443, http://openhab.local:8443", //
            // a default port must not match an origin served elsewhere
            "http,  openhab.local, 8080, http://openhab.local", //
            // credentials in the authority can disguise the real host, so they are refused outright
            "http,  openhab.local, 8080, http://openhab.local:8080@attacker.com", //
            "http,  openhab.local, 8080, http://user@openhab.local:8080" })
    public void foreignRedirectUriIsRejected(String scheme, String serverName, int serverPort, String redirectUri) {
        assertFalse(AuthorizePageServlet.isSafeRedirectUri(request(scheme, serverName, serverPort), redirectUri));
    }

    /**
     * Builds a request reaching openHAB on {@code http://localhost:8080} through a reverse proxy.
     */
    private static HttpServletRequest proxiedRequest(@Nullable String hostHeader, @Nullable String forwardedProto,
            @Nullable String forwardedHost) {
        HttpServletRequest req = request("http", "localhost", 8080);
        when(req.getHeader("Host")).thenReturn(hostHeader);
        when(req.getHeader("X-Forwarded-Proto")).thenReturn(forwardedProto);
        when(req.getHeader("X-Forwarded-Host")).thenReturn(forwardedHost);
        return req;
    }

    @ParameterizedTest
    @CsvSource(nullValues = "null", value = { //
            // browser's Host plus X-Forwarded-Proto, as the openHAB Cloud connector sends
            "myopenhab.org,        https, null,              https://myopenhab.org", //
            "connect.myopenhab.org:443, https, null,          https://connect.myopenhab.org", //
            "openhab.example.com:8443,  https, null,          https://openhab.example.com:8443", //
            // Host rewritten to the upstream, browser host in X-Forwarded-Host
            "localhost:8080,        https, openhab.example.com, https://openhab.example.com", //
            "localhost:8080,        null,  openhab.example.com, http://openhab.example.com", //
            // only the first value counts
            "localhost:8080,        'https, http', 'openhab.example.com, localhost:8080', https://openhab.example.com" })
    public void redirectUriOfForwardedOriginIsAccepted(@Nullable String hostHeader, @Nullable String forwardedProto,
            @Nullable String forwardedHost, String redirectUri) {
        assertTrue(AuthorizePageServlet.isSafeRedirectUri(proxiedRequest(hostHeader, forwardedProto, forwardedHost),
                redirectUri));
    }

    @ParameterizedTest
    @CsvSource(nullValues = "null", value = { //
            "myopenhab.org,         https, null,              https://attacker.com", //
            "myopenhab.org,         https, null,              http://myopenhab.org", //
            "myopenhab.org,         https, null,              https://myopenhab.org:8443", //
            "localhost:8080,        https, openhab.example.com, https://localhost:8080", //
            "localhost:8080,        https, openhab.example.com, https://attacker.com", //
            "null,                 https, null,              https://myopenhab.org", //
            "myopenhab.org,        'ht tps', null,           https://myopenhab.org" })
    public void foreignRedirectUriBehindProxyIsRejected(@Nullable String hostHeader, @Nullable String forwardedProto,
            @Nullable String forwardedHost, String redirectUri) {
        assertFalse(AuthorizePageServlet.isSafeRedirectUri(proxiedRequest(hostHeader, forwardedProto, forwardedHost),
                redirectUri));
    }

    /**
     * A loopback target is not accepted just for being loopback. No openHAB client asks for one: they either use the
     * origin they were served on, or do not use this flow at all. Accepting it regardless of the serving origin would
     * let a crafted request deliver an authorization code to any port on the machine running the browser, so the
     * earlier loopback allowlist is deliberately not reinstated.
     */
    @ParameterizedTest
    @ValueSource(strings = { "http://localhost", "http://localhost:8080", "https://localhost:8443",
            "http://127.0.0.1:8080", "http://127.0.0.1:9000", "http://127.0.1.1:8080", "http://[::1]:8080",
            "http://[0:0:0:0:0:0:0:1]:8080" })
    public void loopbackRedirectUriFromAnotherOriginIsRejected(String redirectUri) {
        HttpServletRequest req = request("http", "openhab.local", 8080);
        assertFalse(AuthorizePageServlet.isSafeRedirectUri(req, redirectUri));
    }

    /**
     * A fragment would be carried over into the redirect, where it could hide the query openHAB appends. The origin
     * matches here, so the fragment is the only reason for the rejection.
     */
    @Test
    public void redirectUriWithFragmentIsRejected() {
        assertFalse(AuthorizePageServlet.isSafeRedirectUri(request("http", "openhab.local", 8080),
                "http://openhab.local:8080#fragment"));
        assertFalse(AuthorizePageServlet.isSafeRedirectUri(request("http", "localhost", 8080),
                "http://localhost:8080#fragment"));
    }

    /**
     * Anything which is not an absolute URI with a host cannot be checked and is therefore refused.
     */
    @ParameterizedTest
    @ValueSource(strings = { "", " ", "/auth", "openhab.local:8080", "javascript:alert(1)", "http://",
            "http://openhab.local:8080 evil", "ht tp://openhab.local" })
    public void malformedRedirectUriIsRejected(String redirectUri) {
        HttpServletRequest req = request("http", "openhab.local", 8080);
        assertFalse(AuthorizePageServlet.isSafeRedirectUri(req, redirectUri));
    }

    @Test
    public void validAuthorizationRequestIsAccepted() {
        HttpServletRequest req = request("http", "openhab.local", 8080);
        String redirectUri = "http://openhab.local:8080";
        Map<String, String[]> params = params(redirectUri, redirectUri, "code", CHALLENGE, "S256");
        assertDoesNotThrow(() -> AuthorizePageServlet.validateAuthorizationRequest(params));
        assertTrue(AuthorizePageServlet.isSafeRedirectUri(req, redirectUri));
    }

    /**
     * PKCE with S256 is mandatory, so a pending token can never be created without a code challenge to verify.
     */
    @ParameterizedTest
    @CsvSource(nullValues = "null", value = { //
            "null,      S256", // no challenge at all
            "challenge, null", // no method, so nothing would ever be verified
            "challenge, plain", // a downgrade to the plain transformation
            "challenge, s256", // the method is case sensitive
            "challenge, S512" })
    public void authorizationRequestWithoutPkceIsRejected(@Nullable String codeChallenge,
            @Nullable String codeChallengeMethod) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> AuthorizePageServlet.validateAuthorizationRequest(params("http://openhab.local:8080",
                        "http://openhab.local:8080", "code", codeChallenge, codeChallengeMethod)));
        assertEquals("invalid_request", e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = { "token", "id_token", "CODE", "" })
    public void authorizationRequestWithUnsupportedResponseTypeIsRejected(String responseType) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> AuthorizePageServlet.validateAuthorizationRequest(params("http://openhab.local:8080",
                        "http://openhab.local:8080", responseType, CHALLENGE, "S256")));
        assertEquals("unsupported_response_type", e.getMessage());
    }

    @Test
    public void authorizationRequestWithMismatchingClientIdIsRejected() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> AuthorizePageServlet.validateAuthorizationRequest(
                        params("http://openhab.local:8080", "http://other.local:8080", "code", CHALLENGE, "S256")));
        assertEquals("unauthorized_client", e.getMessage());
    }

    /**
     * The attack of GHSA-3523-gpwr-558p. It passes every other check - an attacker can set client_id to their own
     * redirect_uri and supply a code challenge of their own - so the user has to confirm the external host by typing
     * it before any code is issued.
     */
    @Test
    public void authorizationRequestRedirectingToAThirdPartyNeedsConfirmation() {
        HttpServletRequest req = request("http", "openhab.local", 8080);
        String redirectUri = "https://attacker.com";
        Map<String, String[]> params = params(redirectUri, redirectUri, "code", CHALLENGE, "S256");
        assertDoesNotThrow(() -> AuthorizePageServlet.validateAuthorizationRequest(params));

        assertEquals("attacker.com", servlet(true).externalHost(req, redirectUri));
    }

    @Test
    public void sameOriginRedirectNeedsNoConfirmation() {
        HttpServletRequest req = request("http", "openhab.local", 8080);
        assertNull(servlet(true).externalHost(req, "http://openhab.local:8080"));
    }

    @ParameterizedTest
    @ValueSource(strings = { "http://attacker.com/cb", "ftp://example.com", "https://user@claude.ai/cb",
            "https://claude.ai/cb#frag", "javascript:alert(1)", "/relative", "", "ht tp://x",
            // non-ASCII hosts could hide look-alike characters
            "https://cläude.ai/cb", "https://сlaude.ai/cb" })
    public void unusableExternalRedirectIsRejected(String redirectUri) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> servlet(true).externalHost(request("http", "openhab.local", 8080), redirectUri));
        assertEquals("unauthorized_client", e.getMessage());
    }

    @Test
    public void overlongExternalRedirectIsRejected() {
        String redirectUri = "https://claude.ai/" + "a".repeat(UserSession.MAX_REDIRECT_URI_LENGTH);
        assertNull(AuthorizePageServlet.allowedExternalHost(redirectUri));
    }

    @ParameterizedTest
    @CsvSource({ "http://localhost:33418/callback, localhost", "http://127.0.0.1:6274/oauth/callback, 127.0.0.1",
            "http://[::1]:8080/cb, [::1]", "https://Claude.AI/api/mcp/auth_callback, claude.ai" })
    public void externalHostIsLowerCasedAndAllowsPlainHttpOnLoopbackOnly(String redirectUri, String host) {
        assertEquals(host, AuthorizePageServlet.allowedExternalHost(redirectUri));
    }

    @Test
    public void externalSitesCanBeDisabled() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> servlet(false).externalHost(request("https", "myopenhab.org", 443), CLAUDE));
        assertEquals("unauthorized_client", e.getMessage());
    }

    @Test
    public void externalSitesAreAllowedWhenNotConfigured() {
        AuthorizePageServlet servlet = servlet(true);
        servlet.modified(null);
        assertEquals("claude.ai", servlet.externalHost(request("https", "myopenhab.org", 443), CLAUDE));
    }

    @Test
    public void externalRedirectPageShowsTheHostAndAnEmptyConfirmationField() throws Exception {
        HttpServletRequest req = request("https", "myopenhab.org", 443);
        Map<String, String[]> params = params(CLAUDE, CLAUDE, "code", CHALLENGE, "S256");
        // a crafted link can't prefill the confirmation
        params.put(AuthorizePageServlet.CONFIRM_HOST_PARAM, new String[] { "claude.ai" });
        when(req.getParameterMap()).thenReturn(params);
        StringWriter body = new StringWriter();
        HttpServletResponse resp = response(body);

        servlet(true).doGet(req, resp);

        String page = body.toString();
        assertTrue(page.contains("<div class=\"site\">claude.ai</div>"));
        assertTrue(page.contains(CLAUDE));
        assertTrue(page.contains("name=\"confirm_host\""));
        assertFalse(page.contains("value=\"claude.ai\""));
        verify(resp).setHeader("X-Frame-Options", "DENY");
        verify(resp).setHeader("Content-Security-Policy", "frame-ancestors 'none'");
    }

    @Test
    public void sameOriginPageHasNoConfirmationFieldEvenIfRequested() throws Exception {
        HttpServletRequest req = request("http", "openhab.local", 8080);
        Map<String, String[]> params = params("http://openhab.local:8080", "http://openhab.local:8080", "code",
                CHALLENGE, "S256");
        params.put("external_host", new String[] { "evil" });
        params.put("server_host", new String[] { "evil" });
        when(req.getParameterMap()).thenReturn(params);
        StringWriter body = new StringWriter();

        servlet(true).doGet(req, response(body));

        assertFalse(body.toString().contains("confirm_host"));
        assertFalse(body.toString().contains("confirm_server_host"));
        assertFalse(body.toString().contains("evil"));
        assertTrue(body.toString().contains("Sign in to grant"));
    }

    @ParameterizedTest
    @ValueSource(strings = { "claude.ai", " Claude.AI " })
    public void typingTheHostIssuesACode(String typedHost) throws Exception {
        givenUser("bob", Role.USER);
        HttpServletRequest req = loginRequest("bob", typedHost);
        req.getParameterMap().put("state", new String[] { "xyz" });
        StringWriter body = new StringWriter();
        HttpServletResponse resp = response(body);

        AuthorizePageServlet servlet = servlet(true);
        servlet.pageTemplate = "<head></head>{message}|{form_fields}";

        servlet.doPost(req, resp);

        // sent on from a page: a redirect after the form post would be blocked by the page's form-action
        verify(resp, never()).addHeader(eq("Location"), any());
        verify(resp).setHeader("Cache-Control", "no-store");
        String page = body.toString();
        assertTrue(page.contains("<meta http-equiv=\"refresh\" content=\"0;url=" + CLAUDE + "?code="));
        assertTrue(page.contains("<a href=\"" + CLAUDE + "?code="));
        assertTrue(page.contains("&amp;state=xyz"));
    }

    /**
     * The registry stores the code only while the password hash read before the login is still the stored one.
     */
    @Test
    public void codeRefusedByTheRegistryIsNotIssued() throws Exception {
        givenUser("bob", Role.USER);
        AuthorizePageServlet servlet = servlet(true);
        when(userRegistry.setPendingToken(any(), any(), any())).thenReturn(false);
        StringWriter body = new StringWriter();

        servlet.doPost(loginRequest("bob", "claude.ai"), response(body));

        assertFalse(body.toString().contains("?code="));
        assertTrue(body.toString().contains("Please try again."));
    }

    /**
     * The first account did not exist before its password was set, so its code is stored with its new password hash.
     */
    @Test
    public void firstAccountGetsItsCodeWithItsNewPassword() throws Exception {
        AuthorizePageServlet servlet = servlet(true);
        when(userRegistry.isFirstUserSignupAllowed()).thenReturn(true);
        ManagedUser admin = new ManagedUser("admin", "salt", "new hash");
        when(userRegistry.register(any(), any(), any())).thenReturn(admin);
        doReturn(null, admin).when(userRegistry).get("admin");
        HttpServletResponse resp = response(new StringWriter());

        servlet.doPost(signupRequest("admin", csrfTokens.create()), resp);

        verify(userRegistry).setPendingToken(same(admin), any(), eq("new hash"));
        verify(resp).addHeader(eq("Location"), startsWith(SAME_ORIGIN + "?code="));
    }

    @Test
    public void issuedCodeIsStoredThroughTheRegistry() throws Exception {
        givenUser("bob", Role.USER);
        User bob = Objects.requireNonNull(userRegistry.get("bob"));
        StringWriter body = new StringWriter();

        servlet(true).doPost(loginRequest("bob", "claude.ai"), response(body));

        ArgumentCaptor<PendingToken> pendingToken = ArgumentCaptor.forClass(PendingToken.class);
        verify(userRegistry).setPendingToken(same(bob), pendingToken.capture(), eq("hash"));
        verify(userRegistry, never()).update(any());
        assertTrue(body.toString().contains(CLAUDE + "?code=" + pendingToken.getValue().getAuthorizationCode()));
        assertFalse(pendingToken.getValue().isExpired(Instant.now()));
    }

    @Test
    public void wrongHostUsesUpTheCsrfToken() throws Exception {
        HttpServletRequest req = loginRequest("bob", "claude-ai.com");
        String csrfToken = req.getParameterMap().get("csrf_token")[0];
        assertTrue(csrfTokens.isValid(csrfToken));

        servlet(true).doPost(req, response(new StringWriter()));

        assertFalse(csrfTokens.isValid(csrfToken));
    }

    @Test
    public void missingCsrfTokenIsAFailedLoginThatStillAsksForTheSite() throws Exception {
        HttpServletRequest req = loginRequest("bob", "claude-ai.com");
        req.getParameterMap().remove("csrf_token");
        StringWriter body = new StringWriter();

        servlet(true).doPost(req, response(body));

        assertTrue(body.toString().contains("Please try again."));
        assertFalse(body.toString().contains("doesn't match"));
        assertTrue(body.toString().contains("<div class=\"site\">claude.ai</div>"));
        assertTrue(body.toString().contains("name=\"confirm_host\""));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = { "", "claude", "claude-ai.com", "claude.ai.example.com", "api.claude.ai" })
    public void wrongOrMissingHostIssuesNoCodeAndSkipsTheLogin(@Nullable String typedHost) throws Exception {
        givenUser("bob", Role.USER);
        StringWriter body = new StringWriter();
        HttpServletResponse resp = response(body);

        servlet(true).doPost(loginRequest("bob", typedHost), resp);

        verify(authProvider, never()).authenticate(any());
        verify(resp, never()).addHeader(eq("Location"), any());
        assertTrue(body.toString().contains("doesn't match"));
        assertTrue(body.toString().contains("name=\"confirm_host\""));
    }

    @Test
    public void injectedExternalHostDoesNotReplaceTheRealOne() throws Exception {
        givenUser("bob", Role.USER);
        HttpServletRequest req = loginRequest("bob", "evil.com");
        req.getParameterMap().put("external_host", new String[] { "evil.com" });
        HttpServletResponse resp = response(new StringWriter());

        servlet(true).doPost(req, resp);

        verify(resp, never()).addHeader(eq("Location"), any());
    }

    @Test
    public void disabledExternalSitesIssueNoCode() throws Exception {
        givenUser("bob", Role.USER);
        StringWriter body = new StringWriter();
        HttpServletResponse resp = response(body);

        servlet(false).doPost(loginRequest("bob", "claude.ai"), resp);

        verify(authProvider, never()).authenticate(any());
        verify(resp, never()).addHeader(eq("Location"), any());
        assertEquals("unauthorized_client", body.toString());
    }

    @Test
    public void externalSiteCannotOfferToCreateTheFirstAccount() throws Exception {
        AuthorizePageServlet servlet = servlet(true);
        when(userRegistry.isFirstUserSignupAllowed()).thenReturn(true);
        HttpServletRequest req = request("https", "myopenhab.org", 443);
        when(req.getParameterMap()).thenReturn(params(CLAUDE, CLAUDE, "code", CHALLENGE, "S256"));
        StringWriter body = new StringWriter();

        servlet.doGet(req, response(body));

        assertTrue(body.toString().contains("no user account yet"));
        assertFalse(body.toString().contains("confirm_host"));
    }

    @Test
    public void externalSiteCannotCreateTheFirstAccount() throws Exception {
        AuthorizePageServlet servlet = servlet(true);
        when(userRegistry.isFirstUserSignupAllowed()).thenReturn(true);
        HttpServletRequest req = loginRequest("admin", "claude.ai");
        req.getParameterMap().put("password_repeat", new String[] { "secret" });
        StringWriter body = new StringWriter();
        HttpServletResponse resp = response(body);

        servlet.doPost(req, resp);

        verify(userRegistry, never()).register(any(), any(), any());
        verify(resp, never()).addHeader(eq("Location"), any());
        assertEquals("access_denied", body.toString());
    }

    @Test
    public void failedLoginStillShowsTheExternalSite() throws Exception {
        when(authProvider.authenticate(any())).thenThrow(new AuthenticationException("wrong password"));
        StringWriter body = new StringWriter();

        servlet(true).doPost(loginRequest("bob", "claude.ai"), response(body));

        assertTrue(body.toString().contains("Please try again."));
        assertTrue(body.toString().contains("<div class=\"site\">claude.ai</div>"));
    }

    @Test
    public void reflectedValuesCannotInjectPagePlaceholders() throws Exception {
        HttpServletRequest req = request("https", "myopenhab.org", 443);
        Map<String, String[]> params = params(CLAUDE, CLAUDE, "code", CHALLENGE, "S256");
        params.put("state", new String[] { "{message}" });
        when(req.getParameterMap()).thenReturn(params);
        StringWriter body = new StringWriter();

        servlet(true).doGet(req, response(body));

        assertTrue(body.toString().contains("name=\"state\" value=\"&#123;message&#125;\""));
    }

    private static final String CLAUDE = "https://claude.ai/api/mcp/auth_callback";

    private final LoginLimiter loginLimiter = LoginLimiterStub.passingChecks();
    private final CsrfTokens csrfTokens = new CsrfTokens();
    private final UserRegistry userRegistry = mock(UserRegistry.class);
    private final AuthenticationProvider authProvider = mock(AuthenticationProvider.class);
    private final AuthFilter authFilter = mock(AuthFilter.class);

    private AuthorizePageServlet servlet(boolean allowExternalSites) {
        BundleContext bundleContext = mock(BundleContext.class);
        when(bundleContext.getBundle()).thenReturn(mock(Bundle.class));
        LocaleProvider localeProvider = mock(LocaleProvider.class);
        when(localeProvider.getLocale()).thenReturn(Locale.ENGLISH);
        when(userRegistry.setPendingToken(any(), any(), any())).thenReturn(true);
        when(userRegistry.isFirstUserSignupAllowed()).thenReturn(false);
        AuthorizePageServlet servlet = new AuthorizePageServlet(bundleContext, userRegistry, authProvider,
                localeProvider, loginLimiter, authFilter,
                Map.<String, Object> of(AuthorizePageServlet.CONFIG_ALLOW_EXTERNAL_SITES, allowExternalSites));
        servlet.csrfTokens = csrfTokens;
        // the real template isn't loaded in tests, so render just the message and the form fields
        servlet.pageTemplate = "{message}|{form_fields}";
        return servlet;
    }

    private User givenUser(String name, String role) throws Exception {
        ManagedUser user = new ManagedUser(name, "salt", "hash");
        user.setRoles(Set.of(role));
        when(userRegistry.get(name)).thenReturn(user);
        when(authProvider.authenticate(any())).thenReturn(new Authentication(name, role));
        return user;
    }

    private HttpServletRequest loginRequest(String username, @Nullable String typedHost) {
        HttpServletRequest req = request("https", "myopenhab.org", 443);
        Map<String, String[]> params = params(CLAUDE, CLAUDE, "code", CHALLENGE, "S256");
        params.put("username", new String[] { username });
        params.put("password", new String[] { "secret" });
        params.put("csrf_token", new String[] { csrfTokens.create() });
        if (typedHost != null) {
            params.put(AuthorizePageServlet.CONFIRM_HOST_PARAM, new String[] { typedHost });
        }
        when(req.getParameterMap()).thenReturn(params);
        when(req.getRemoteAddr()).thenReturn("192.0.2.1");
        return req;
    }

    private static HttpServletResponse response(StringWriter body) throws Exception {
        HttpServletResponse resp = mock(HttpServletResponse.class);
        when(resp.getWriter()).thenReturn(new PrintWriter(body));
        return resp;
    }

    @ParameterizedTest
    @CsvSource({ "redirect_uri, invalid_request", "response_type, unsupported_response_type",
            "client_id, unauthorized_client", "scope, invalid_scope" })
    public void authorizationRequestWithMissingParameterIsRejected(String missingParam, String expectedMessage) {
        Map<String, String[]> params = params("http://openhab.local:8080", "http://openhab.local:8080", "code",
                CHALLENGE, "S256");
        params.remove(missingParam);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> AuthorizePageServlet.validateAuthorizationRequest(params));
        assertEquals(expectedMessage, e.getMessage());
    }

    /**
     * The scope and the redirect URI are stored with every session in the user's record, and the code challenge with
     * the pending token, so their length is limited.
     */
    @Test
    public void authorizationRequestWithOverlongParameterIsRejected() {
        Map<String, String[]> params = params(SAME_ORIGIN, SAME_ORIGIN, "code", CHALLENGE, "S256");
        params.put("scope", new String[] { "s".repeat(256) });
        assertDoesNotThrow(() -> AuthorizePageServlet.validateAuthorizationRequest(params));
        params.put("scope", new String[] { "s".repeat(257) });
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> AuthorizePageServlet.validateAuthorizationRequest(params));
        assertEquals("invalid_scope", e.getMessage());

        assertDoesNotThrow(() -> AuthorizePageServlet
                .validateAuthorizationRequest(params(SAME_ORIGIN, SAME_ORIGIN, "code", "c".repeat(128), "S256")));
        e = assertThrows(IllegalArgumentException.class, () -> AuthorizePageServlet
                .validateAuthorizationRequest(params(SAME_ORIGIN, SAME_ORIGIN, "code", "c".repeat(129), "S256")));
        assertEquals("invalid_request", e.getMessage());

        // an overlong redirect_uri is not used at all, not even to report an error to it
        HttpServletRequest req = request("http", "openhab.local", 8080);
        String longest = SAME_ORIGIN + "/" + "p".repeat(2048 - SAME_ORIGIN.length() - 1);
        assertTrue(AuthorizePageServlet.isSafeRedirectUri(req, longest));
        assertFalse(AuthorizePageServlet.isSafeRedirectUri(req, longest + "p"));
        e = assertThrows(IllegalArgumentException.class, () -> servlet(true).externalHost(req, longest + "p"));
        assertEquals("unauthorized_client", e.getMessage());
    }

    @Test
    public void overlongScopeIssuesNoCode() throws Exception {
        givenUser("bob", Role.USER);
        HttpServletRequest req = loginRequest("bob", "claude.ai");
        req.getParameterMap().put("scope", new String[] { "s".repeat(257) });
        StringWriter body = new StringWriter();
        HttpServletResponse resp = response(body);

        servlet(true).doPost(req, resp);

        verify(authProvider, never()).authenticate(any());
        verify(userRegistry, never()).update(any());
        verify(resp, never()).addHeader(eq("Location"), any());
        assertEquals("invalid_scope", body.toString());
    }

    /**
     * Only checks of a user name and password count as login attempts. A request that fails before, for example
     * because it has no CSRF token, must not delay anybody's login.
     */
    @ParameterizedTest
    @ValueSource(strings = { "csrf_token", "username", "password" })
    public void requestWithoutCredentialsDoesNotReachTheLoginLimiter(String missingParam) throws Exception {
        givenUser("bob", Role.USER);
        HttpServletRequest req = sameOriginLoginRequest("bob");
        req.getParameterMap().remove(missingParam);
        StringWriter body = new StringWriter();
        HttpServletResponse resp = response(body);

        servlet(true).doPost(req, resp);

        verifyNoInteractions(loginLimiter, authProvider);
        verify(resp, never()).addHeader(eq("Location"), any());
        assertTrue(body.toString().contains("Please try again."));
    }

    @Test
    public void csrfTokenOfARenderedPageCanBeUsedOnce() throws Exception {
        givenUser("bob", Role.USER);
        AuthorizePageServlet servlet = servlet(true);
        StringWriter page = new StringWriter();
        servlet.doGet(sameOriginRequest(), response(page));
        Matcher matcher = Pattern.compile("name=\"csrf_token\" value=\"([^\"]+)\"").matcher(page.toString());
        assertTrue(matcher.find());
        HttpServletRequest req = sameOriginLoginRequest("bob");
        req.getParameterMap().put("csrf_token", new String[] { matcher.group(1) });
        HttpServletResponse firstResponse = response(new StringWriter());
        HttpServletResponse secondResponse = response(new StringWriter());

        servlet.doPost(req, firstResponse);
        servlet.doPost(req, secondResponse);

        verify(authProvider).authenticate(any());
        verify(firstResponse).addHeader(eq("Location"), startsWith(SAME_ORIGIN + "?code="));
        verify(secondResponse, never()).addHeader(eq("Location"), any());
    }

    @Test
    public void loginIsCheckedThroughTheLoginLimiter() throws Exception {
        givenUser("bob", Role.USER);
        HttpServletResponse resp = response(new StringWriter());

        servlet(true).doPost(sameOriginLoginRequest("bob"), resp);

        verify(loginLimiter).check(eq("192.0.2.1"), eq("bob"), eq("secret"), any());
        verify(authProvider).authenticate(any());
        verify(resp).addHeader(eq("Location"), startsWith(SAME_ORIGIN + "?code="));
    }

    @Test
    public void loginRefusedByTheLoginLimiterIssuesNoCode() throws Exception {
        givenUser("bob", Role.USER);
        LoginLimiterStub.refuseChecks(loginLimiter);
        StringWriter body = new StringWriter();
        HttpServletResponse resp = response(body);

        servlet(true).doPost(sameOriginLoginRequest("bob"), resp);

        verify(authProvider, never()).authenticate(any());
        verify(resp, never()).addHeader(eq("Location"), any());
        assertTrue(body.toString().contains("Please try again."));
    }

    private HttpServletRequest sameOriginLoginRequest(String username) {
        HttpServletRequest req = request("http", "openhab.local", 8080);
        Map<String, String[]> params = params(SAME_ORIGIN, SAME_ORIGIN, "code", CHALLENGE, "S256");
        params.put("username", new String[] { username });
        params.put("password", new String[] { "secret" });
        params.put("csrf_token", new String[] { csrfTokens.create() });
        when(req.getParameterMap()).thenReturn(params);
        when(req.getRemoteAddr()).thenReturn("192.0.2.1");
        return req;
    }

    @Test
    public void newInstallationOffersTheFirstAdministratorAccount() throws Exception {
        AuthorizePageServlet servlet = servlet(true);
        when(userRegistry.isFirstUserSignupAllowed()).thenReturn(true);
        when(userRegistry.register(any(), any(), any()))
                .thenAnswer(invocation -> new ManagedUser(invocation.getArgument(0), "salt", "hash"));
        StringWriter page = new StringWriter();

        servlet.doGet(sameOriginRequest(), response(page));
        assertTrue(page.toString().contains("Create a first administrator account"));

        HttpServletResponse resp = response(new StringWriter());
        servlet.doPost(signupRequest("admin", csrfTokens.create()), resp);

        verify(userRegistry).register("admin", "secret", Set.of(Role.ADMIN));
        verify(resp).addHeader(eq("Location"), startsWith(SAME_ORIGIN + "?code="));
    }

    /**
     * Once accounts have existed, an empty user registry must not offer to create a new administrator.
     */
    @Test
    public void emptiedUserRegistryDoesNotOfferSignup() throws Exception {
        AuthorizePageServlet servlet = servlet(true);
        when(userRegistry.getAll()).thenReturn(List.of());
        when(authProvider.authenticate(any())).thenThrow(new AuthenticationException("User not found: intruder"));
        StringWriter page = new StringWriter();

        servlet.doGet(sameOriginRequest(), response(page));
        assertTrue(page.toString().contains("Sign in to grant"));
        assertFalse(page.toString().contains("Create a first administrator account"));

        StringWriter body = new StringWriter();
        HttpServletResponse resp = response(body);
        servlet.doPost(signupRequest("intruder", csrfTokens.create()), resp);

        verify(userRegistry, never()).register(any(), any(), any());
        verify(resp, never()).addHeader(eq("Location"), any());
        assertTrue(body.toString().contains("Please try again."));
    }

    /**
     * The second sign-up passes the first check while the first one is still being registered, and must then be
     * refused instead of creating a second administrator.
     */
    @Test
    public void concurrentFirstSignupsCreateOneAdministrator() throws Exception {
        AuthorizePageServlet servlet = servlet(true);
        AtomicBoolean accountCreated = new AtomicBoolean();
        CountDownLatch firstRegistrationStarted = new CountDownLatch(1);
        CountDownLatch secondSignupChecked = new CountDownLatch(1);
        CountDownLatch finishFirstRegistration = new CountDownLatch(1);
        when(userRegistry.isFirstUserSignupAllowed()).thenAnswer(invocation -> {
            // read before signalling, so the second sign-up's first check always sees no account yet
            boolean allowed = !accountCreated.get();
            if ("second-signup".equals(Thread.currentThread().getName())) {
                secondSignupChecked.countDown();
            }
            return allowed;
        });
        // both requests are sign-ups, so if one is handled as a login it fails like a wrong password
        when(authProvider.authenticate(any())).thenThrow(new AuthenticationException("no login expected"));
        when(userRegistry.register(any(), any(), any())).thenAnswer(invocation -> {
            firstRegistrationStarted.countDown();
            assertTrue(finishFirstRegistration.await(10, TimeUnit.SECONDS));
            accountCreated.set(true);
            return new ManagedUser(invocation.getArgument(0), "salt", "hash");
        });
        HttpServletResponse firstResponse = response(new StringWriter());
        StringWriter secondBody = new StringWriter();
        HttpServletResponse secondResponse = response(secondBody);

        FutureTask<@Nullable Void> first = startThread("first-signup",
                () -> servlet.doPost(signupRequest("first", csrfTokens.create()), firstResponse));
        assertTrue(firstRegistrationStarted.await(10, TimeUnit.SECONDS));
        FutureTask<@Nullable Void> second = startThread("second-signup",
                () -> servlet.doPost(signupRequest("second", csrfTokens.create()), secondResponse));
        assertTrue(secondSignupChecked.await(10, TimeUnit.SECONDS));
        finishFirstRegistration.countDown();
        first.get(10, TimeUnit.SECONDS);
        second.get(10, TimeUnit.SECONDS);

        verify(userRegistry).register("first", "secret", Set.of(Role.ADMIN));
        verify(userRegistry, never()).register(eq("second"), any(), any());
        verify(firstResponse).addHeader(eq("Location"), startsWith(SAME_ORIGIN + "?code="));
        verify(secondResponse, never()).addHeader(eq("Location"), any());
        assertTrue(secondBody.toString().contains("Please try again."));
    }

    private static final String SAME_ORIGIN = "http://openhab.local:8080";

    // --- Host names that the REST API does not trust yet (DNS rebinding) ---

    private static final String UNKNOWN_ORIGIN = "http://oh.example.org:8080";

    private void givenUntrustedHostName() {
        when(authFilter.getUntrustedHostName(any())).thenReturn("oh.example.org");
    }

    private HttpServletRequest unknownNameLoginRequest(String username, @Nullable String typedName) {
        HttpServletRequest req = request("http", "oh.example.org", 8080);
        Map<String, String[]> params = params(UNKNOWN_ORIGIN, UNKNOWN_ORIGIN, "code", CHALLENGE, "S256");
        params.put("username", new String[] { username });
        params.put("password", new String[] { "secret" });
        params.put("csrf_token", new String[] { csrfTokens.create() });
        if (typedName != null) {
            params.put(AuthorizePageServlet.CONFIRM_SERVER_HOST_PARAM, new String[] { typedName });
        }
        when(req.getParameterMap()).thenReturn(params);
        when(req.getRemoteAddr()).thenReturn("192.0.2.1");
        return req;
    }

    @Test
    public void pageUnderUntrustedNameAsksForIt() throws Exception {
        givenUntrustedHostName();
        HttpServletRequest req = request("http", "oh.example.org", 8080);
        Map<String, String[]> params = params(UNKNOWN_ORIGIN, UNKNOWN_ORIGIN, "code", CHALLENGE, "S256");
        // a crafted link can't prefill the confirmation
        params.put(AuthorizePageServlet.CONFIRM_SERVER_HOST_PARAM, new String[] { "oh.example.org" });
        when(req.getParameterMap()).thenReturn(params);
        StringWriter body = new StringWriter();

        servlet(true).doGet(req, response(body));

        String page = body.toString();
        assertTrue(page.contains("<div class=\"site\">oh.example.org</div>"));
        assertTrue(page.contains("does not know the name"));
        assertTrue(page.contains("name=\"confirm_server_host\""));
        assertTrue(page.contains("placeholder=\"Please type oh.example.org\""));
        assertFalse(page.contains("value=\"oh.example.org\""));
        assertFalse(page.contains("Sign in to grant"));
    }

    @Test
    public void externalSiteUnderUntrustedNameAsksForBothNames() throws Exception {
        givenUntrustedHostName();
        HttpServletRequest req = request("https", "oh.example.org", 443);
        when(req.getParameterMap()).thenReturn(params(CLAUDE, CLAUDE, "code", CHALLENGE, "S256"));
        StringWriter body = new StringWriter();

        servlet(true).doGet(req, response(body));

        String page = body.toString();
        assertTrue(page.contains("<div class=\"site\">claude.ai</div>"));
        assertTrue(page.contains("<div class=\"site\">oh.example.org</div>"));
        assertTrue(page.contains("name=\"confirm_host\""));
        assertTrue(page.contains("name=\"confirm_server_host\""));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = { "", "oh.example", "oh.example.org.attacker.example", "other.example.org",
            "oh.example.org:8080" })
    public void wrongOrMissingNameIsRefusedBeforeTheCredentialsAreChecked(@Nullable String typedName) throws Exception {
        givenUntrustedHostName();
        givenUser("admin", Role.ADMIN);
        StringWriter body = new StringWriter();
        HttpServletResponse resp = response(body);
        HttpServletRequest req = unknownNameLoginRequest("admin", typedName);

        servlet(true).doPost(req, resp);

        verify(authProvider, never()).authenticate(any());
        verify(authFilter, never()).learnHostName(any(), any());
        verify(resp, never()).addHeader(eq("Location"), any());
        assertFalse(csrfTokens.isValid(req.getParameterMap().get("csrf_token")[0]));
        assertTrue(body.toString().contains("doesn't match"));
        assertTrue(body.toString().contains("<div class=\"site\">oh.example.org</div>"));
        assertTrue(body.toString().contains("name=\"confirm_server_host\""));
    }

    @ParameterizedTest
    @ValueSource(strings = { "oh.example.org", " OH.Example.org " })
    public void confirmedNameIsLearnedFromTheSignIn(String typedName) throws Exception {
        givenUntrustedHostName();
        User admin = givenUser("admin", Role.ADMIN);
        HttpServletResponse resp = response(new StringWriter());

        servlet(true).doPost(unknownNameLoginRequest("admin", typedName), resp);

        verify(authFilter).learnHostName("oh.example.org", admin);
        verify(resp).addHeader(eq("Location"), startsWith(UNKNOWN_ORIGIN + "?code="));
    }

    /**
     * Any user may sign in after confirming the name, but only an administrator's confirmation makes it trusted,
     * which {@link AuthFilter#learnHostName} decides.
     */
    @Test
    public void userWithoutAdministratorRoleSignsInAfterConfirmingTheName() throws Exception {
        givenUntrustedHostName();
        User bob = givenUser("bob", Role.USER);
        HttpServletResponse resp = response(new StringWriter());

        servlet(true).doPost(unknownNameLoginRequest("bob", "oh.example.org"), resp);

        verify(resp).addHeader(eq("Location"), startsWith(UNKNOWN_ORIGIN + "?code="));
        verify(authFilter).learnHostName("oh.example.org", bob);
    }

    private HttpServletRequest externalLoginUnderUnknownName(@Nullable String typedName) {
        HttpServletRequest req = request("https", "oh.example.org", 443);
        Map<String, String[]> params = params(CLAUDE, CLAUDE, "code", CHALLENGE, "S256");
        params.put("username", new String[] { "admin" });
        params.put("password", new String[] { "secret" });
        params.put("csrf_token", new String[] { csrfTokens.create() });
        params.put(AuthorizePageServlet.CONFIRM_HOST_PARAM, new String[] { "claude.ai" });
        if (typedName != null) {
            params.put(AuthorizePageServlet.CONFIRM_SERVER_HOST_PARAM, new String[] { typedName });
        }
        when(req.getParameterMap()).thenReturn(params);
        when(req.getRemoteAddr()).thenReturn("192.0.2.1");
        return req;
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = { "", "other.example.org" })
    public void externalSiteDoesNotSkipTheName(@Nullable String typedName) throws Exception {
        givenUntrustedHostName();
        givenUser("admin", Role.ADMIN);
        StringWriter body = new StringWriter();
        HttpServletResponse resp = response(body);

        servlet(true).doPost(externalLoginUnderUnknownName(typedName), resp);

        verify(authProvider, never()).authenticate(any());
        verify(authFilter, never()).learnHostName(any(), any());
        String page = body.toString();
        assertTrue(page.contains("The name you typed doesn't match"));
        assertTrue(page.contains("<div class=\"site\">claude.ai</div>"));
        assertTrue(page.contains("<div class=\"site\">oh.example.org</div>"));
        assertFalse(page.contains("code="));
    }

    @Test
    public void externalSiteGetsACodeOnceBothNamesAreTyped() throws Exception {
        givenUntrustedHostName();
        User admin = givenUser("admin", Role.ADMIN);
        StringWriter body = new StringWriter();
        AuthorizePageServlet servlet = servlet(true);
        servlet.pageTemplate = "<head></head>{message}|{form_fields}";

        servlet.doPost(externalLoginUnderUnknownName("oh.example.org"), response(body));

        verify(authFilter).learnHostName("oh.example.org", admin);
        assertTrue(body.toString().contains("<meta http-equiv=\"refresh\" content=\"0;url=" + CLAUDE + "?code="));
    }

    @Test
    public void failedSignInStillAsksForTheName() throws Exception {
        givenUntrustedHostName();
        when(authProvider.authenticate(any())).thenThrow(new AuthenticationException("wrong password"));
        StringWriter body = new StringWriter();

        servlet(true).doPost(unknownNameLoginRequest("admin", "oh.example.org"), response(body));

        verify(authFilter, never()).learnHostName(any(), any());
        assertTrue(body.toString().contains("Please try again."));
        assertTrue(body.toString().contains("<div class=\"site\">oh.example.org</div>"));
        assertTrue(body.toString().contains("name=\"confirm_server_host\""));
    }

    @Test
    public void trustedNameNeedsNoConfirmation() throws Exception {
        givenUser("admin", Role.ADMIN);
        HttpServletResponse resp = response(new StringWriter());

        servlet(true).doPost(unknownNameLoginRequest("admin", null), resp);

        verify(resp).addHeader(eq("Location"), startsWith(UNKNOWN_ORIGIN + "?code="));
        verify(authFilter, atLeastOnce()).getUntrustedHostName(any());
        verify(authFilter, never()).learnHostName(any(), any());
    }

    @Test
    public void firstAccountIsCreatedWithoutConfirmingTheName() throws Exception {
        givenUntrustedHostName();
        AuthorizePageServlet servlet = servlet(true);
        when(userRegistry.isFirstUserSignupAllowed()).thenReturn(true);
        when(userRegistry.register(any(), any(), any()))
                .thenAnswer(invocation -> new ManagedUser(invocation.getArgument(0), "salt", "hash"));
        HttpServletRequest page = request("http", "oh.example.org", 8080);
        when(page.getParameterMap()).thenReturn(params(UNKNOWN_ORIGIN, UNKNOWN_ORIGIN, "code", CHALLENGE, "S256"));
        StringWriter body = new StringWriter();

        servlet.doGet(page, response(body));
        assertTrue(body.toString().contains("Create a first administrator account"));
        assertFalse(body.toString().contains("confirm_server_host"));

        HttpServletRequest signup = unknownNameLoginRequest("admin", null);
        signup.getParameterMap().put("password_repeat", new String[] { "secret" });
        HttpServletResponse resp = response(new StringWriter());
        servlet.doPost(signup, resp);

        verify(userRegistry).register("admin", "secret", Set.of(Role.ADMIN));
        verify(resp).addHeader(eq("Location"), startsWith(UNKNOWN_ORIGIN + "?code="));
        verify(authFilter, never()).learnHostName(any(), any());
    }

    private static HttpServletRequest sameOriginRequest() {
        HttpServletRequest req = request("http", "openhab.local", 8080);
        when(req.getParameterMap()).thenReturn(params(SAME_ORIGIN, SAME_ORIGIN, "code", CHALLENGE, "S256"));
        return req;
    }

    private static HttpServletRequest signupRequest(String username, String csrfToken) {
        HttpServletRequest req = request("http", "openhab.local", 8080);
        Map<String, String[]> params = params(SAME_ORIGIN, SAME_ORIGIN, "code", CHALLENGE, "S256");
        params.put("username", new String[] { username });
        params.put("password", new String[] { "secret" });
        params.put("password_repeat", new String[] { "secret" });
        params.put("csrf_token", new String[] { csrfToken });
        when(req.getParameterMap()).thenReturn(params);
        when(req.getRemoteAddr()).thenReturn("192.0.2.1");
        return req;
    }

    private interface Post {
        void run() throws Exception;
    }

    private static FutureTask<@Nullable Void> startThread(String name, Post post) {
        FutureTask<@Nullable Void> task = new FutureTask<>(() -> {
            post.run();
            return null;
        });
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        thread.start();
        return task;
    }

    private static Map<String, String[]> params(String redirectUri, String clientId, String responseType,
            @Nullable String codeChallenge, @Nullable String codeChallengeMethod) {
        Map<String, String[]> params = new HashMap<>();
        params.put("redirect_uri", new String[] { redirectUri });
        params.put("client_id", new String[] { clientId });
        params.put("response_type", new String[] { responseType });
        params.put("scope", new String[] { "admin" });
        if (codeChallenge != null) {
            params.put("code_challenge", new String[] { codeChallenge });
        }
        if (codeChallengeMethod != null) {
            params.put("code_challenge_method", new String[] { codeChallengeMethod });
        }
        return params;
    }
}
