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
package org.openhab.core.io.rest.auth;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.hamcrest.Matchers.contains;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.auth.Authentication;
import org.openhab.core.auth.AuthenticationException;
import org.openhab.core.auth.Credentials;
import org.openhab.core.auth.GenericUser;
import org.openhab.core.auth.LoginLimiter;
import org.openhab.core.auth.LoginLimiter.PasswordCheck;
import org.openhab.core.auth.ManagedUser;
import org.openhab.core.auth.Role;
import org.openhab.core.auth.User;
import org.openhab.core.auth.UserRegistry;
import org.openhab.core.io.rest.auth.internal.AuthenticationSecurityContext;
import org.openhab.core.io.rest.auth.internal.JwtHelper;
import org.openhab.core.io.rest.auth.internal.JwtSecurityContext;
import org.openhab.core.io.rest.auth.internal.UserSecurityContext;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;

/**
 * The {@link AuthFilterTest} is a
 *
 * @author Jan N. Klug - Initial contribution
 * @author Gabor Bicskei - Added regression tests for auth behavior
 * @author Holger Friedrich - Add tests for forwarded header handling
 * @author Dan Cunningham - Tests for access tokens of removed or changed users
 * @author Dan Cunningham - Tests for limiting failed Basic authentication logins
 */
@NonNullByDefault
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
public class AuthFilterTest {

    @InjectMocks
    private @NonNullByDefault({}) AuthFilter authFilter;

    // These mocks are inject into authFilter during setup
    public @Mock @NonNullByDefault({}) JwtHelper jwtHelperMock;
    public @Mock @NonNullByDefault({}) UserRegistry userRegistryMock;
    public @Mock @NonNullByDefault({}) LoginLimiter loginLimiterMock;

    private @Mock @NonNullByDefault({}) ContainerRequestContext containerRequestContext;
    private @Mock @NonNullByDefault({}) HttpServletRequest servletRequest;

    @BeforeEach
    public void setup() throws Exception {
        MockitoAnnotations.openMocks(this);
        when(loginLimiterMock.check(any(), any(), any(), any()))
                .thenAnswer(invocation -> invocation.<PasswordCheck<?>> getArgument(3).run());
        when(servletRequest.getRemoteAddr()).thenReturn("192.168.0.100");
        // access tokens are only accepted for users that still exist
        ManagedUser testUser = new ManagedUser("testuser", "salt", "hash");
        testUser.setRoles(Set.of(Role.ADMIN, Role.USER));
        when(userRegistryMock.get("testuser")).thenReturn(testUser);
    }

    @Test
    public void implicitUserRoleAllowsAccess() throws IOException {
        authFilter.activate(Map.of()); // implicit user role is true by default
        authFilter.filter(containerRequestContext);

        verify(containerRequestContext).setSecurityContext(any());
    }

    @Test
    public void noImplicitUserRoleDeniesAccess() throws IOException {
        authFilter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false));
        authFilter.filter(containerRequestContext);

        verify(containerRequestContext, never()).setSecurityContext(any());
    }

    @Test
    public void trustedNetworkDeniesAccessIfForwardedHeaderMatchesButRemoteAddressDoesNot() throws IOException {
        authFilter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false, AuthFilter.CONFIG_TRUSTED_NETWORKS,
                "192.168.1.0/24"));
        when(servletRequest.getHeader("x-forwarded-for")).thenReturn("192.168.1.100");
        authFilter.filter(containerRequestContext);

        verify(containerRequestContext, never()).setSecurityContext(any());
    }

    @Test
    public void trustedNetworkDeniesAccessIfForwardedHeaderDoesNotMatch() throws IOException {
        authFilter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false, AuthFilter.CONFIG_TRUSTED_NETWORKS,
                "192.168.1.0/24"));
        when(servletRequest.getHeader("x-forwarded-for")).thenReturn("192.168.2.100");
        authFilter.filter(containerRequestContext);

        verify(containerRequestContext, never()).setSecurityContext(any());
    }

    @Test
    public void trustedNetworkAllowsAccessIfRemoteAddressMatches() throws IOException {
        authFilter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false, AuthFilter.CONFIG_TRUSTED_NETWORKS,
                "192.168.0.0/24"));
        authFilter.filter(containerRequestContext);

        verify(containerRequestContext).setSecurityContext(any());
    }

    @Test
    public void trustedNetworkDeniesAccessIfRemoteAddressDoesNotMatch() throws IOException {
        authFilter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false, AuthFilter.CONFIG_TRUSTED_NETWORKS,
                "192.168.1.0/24"));
        authFilter.filter(containerRequestContext);

        verify(containerRequestContext, never()).setSecurityContext(any());
    }

    // --- New regression tests below use a manually constructed AuthFilter to avoid mock reference issues ---

    private AuthFilter createAuthFilter() {
        AuthFilter filter = new AuthFilter(jwtHelperMock, userRegistryMock, loginLimiterMock);
        return filter;
    }

    // --- JWT Bearer Token Auth ---

    @Test
    public void jwtBearerTokenSetsJwtSecurityContext() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false));
        Authentication auth = new Authentication("testuser", Role.ADMIN);
        when(jwtHelperMock.verifyAndParseJwtAccessToken("valid.jwt.token")).thenReturn(auth);
        when(servletRequest.getHeader("X-OPENHAB-TOKEN")).thenReturn(null);
        when(servletRequest.getHeader("Authorization")).thenReturn("Bearer valid.jwt.token");

        SecurityContext sc = filter.getSecurityContext(servletRequest, false);

        assertNotNull(sc);
        assertInstanceOf(JwtSecurityContext.class, sc);
    }

    @Test
    public void invalidJwtBearerTokenThrowsAuthenticationException() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false));
        when(jwtHelperMock.verifyAndParseJwtAccessToken("bad.jwt.token"))
                .thenThrow(new AuthenticationException("Invalid token"));
        when(servletRequest.getHeader("X-OPENHAB-TOKEN")).thenReturn(null);
        when(servletRequest.getHeader("Authorization")).thenReturn("Bearer bad.jwt.token");

        assertThrows(AuthenticationException.class, () -> filter.getSecurityContext(servletRequest, false));
    }

    /**
     * The WebSocket servlet and add-ons pass the token in directly, so both getSecurityContext methods are checked.
     */
    @Test
    public void jwtOfRemovedUserIsRefused() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, true));
        when(jwtHelperMock.verifyAndParseJwtAccessToken("removed.user.token"))
                .thenReturn(new Authentication("removed", Role.ADMIN));
        when(userRegistryMock.get("removed")).thenReturn(null);
        when(servletRequest.getHeader("Authorization")).thenReturn("Bearer removed.user.token");

        assertThrows(AuthenticationException.class, () -> filter.getSecurityContext(servletRequest, false));
        assertThrows(AuthenticationException.class, () -> filter.getSecurityContext("removed.user.token"));
    }

    /**
     * Anonymous requests get the user role here, and a removed user's token must not fall back to that.
     */
    @Test
    public void filterAnswersTokenOfRemovedUserWith401() throws Exception {
        AuthFilter filter = createAuthFilter();
        // filled by the JAX-RS runtime in openHAB
        Field requestField = AuthFilter.class.getDeclaredField("servletRequest");
        requestField.setAccessible(true);
        requestField.set(filter, servletRequest);
        filter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, true));
        when(jwtHelperMock.verifyAndParseJwtAccessToken("removed.user.token"))
                .thenReturn(new Authentication("removed", Role.ADMIN));
        when(userRegistryMock.get("removed")).thenReturn(null);
        when(servletRequest.getHeader("Authorization")).thenReturn("Bearer removed.user.token");

        filter.filter(containerRequestContext);

        ArgumentCaptor<Response> response = ArgumentCaptor.forClass(Response.class);
        verify(containerRequestContext).abortWith(response.capture());
        assertEquals(401, response.getValue().getStatus());
        verify(containerRequestContext, never()).setSecurityContext(any());
    }

    /**
     * A user read from a hand-edited users.json can lack its roles. That is refused, not a server error.
     */
    @Test
    public void jwtOfUserWithoutStoredRolesIsRefused() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());
        when(jwtHelperMock.verifyAndParseJwtAccessToken("no.roles.token"))
                .thenReturn(new Authentication("noroles", Role.USER));
        User user = mock(User.class);
        doReturn(null).when(user).getRoles();
        when(userRegistryMock.get("noroles")).thenReturn(user);

        assertThrows(AuthenticationException.class, () -> filter.getSecurityContext("no.roles.token"));
    }

    @Test
    public void jwtLosesRolesTheUserNoLongerHas() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false));
        when(jwtHelperMock.verifyAndParseJwtAccessToken("admin.token"))
                .thenReturn(new Authentication("demoted", new String[] { Role.ADMIN, Role.USER }, "admin"));
        ManagedUser user = new ManagedUser("demoted", "salt", "hash");
        user.setRoles(Set.of(Role.USER));
        when(userRegistryMock.get("demoted")).thenReturn(user);
        when(servletRequest.getHeader("Authorization")).thenReturn("Bearer admin.token");

        SecurityContext sc = filter.getSecurityContext(servletRequest, false);

        assertNotNull(sc);
        assertFalse(sc.isUserInRole(Role.ADMIN));
        assertTrue(sc.isUserInRole(Role.USER));
        Authentication auth = ((AuthenticationSecurityContext) sc).getAuthentication();
        assertEquals(Set.of(Role.USER), auth.getRoles());
        assertEquals("admin", auth.getScope());
    }

    @Test
    public void jwtDoesNotGainRolesAddedAfterItWasIssued() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());
        when(jwtHelperMock.verifyAndParseJwtAccessToken("user.token"))
                .thenReturn(new Authentication("promoted", Role.USER));
        ManagedUser user = new ManagedUser("promoted", "salt", "hash");
        user.setRoles(Set.of(Role.ADMIN, Role.USER));
        when(userRegistryMock.get("promoted")).thenReturn(user);

        SecurityContext sc = filter.getSecurityContext("user.token");

        assertNotNull(sc);
        assertFalse(sc.isUserInRole(Role.ADMIN));
        assertTrue(sc.isUserInRole(Role.USER));
    }

    @Test
    public void jwtOfUserFromAnotherProviderIsCheckedToo() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());
        when(jwtHelperMock.verifyAndParseJwtAccessToken("other.provider.token"))
                .thenReturn(new Authentication("external", Role.ADMIN, Role.USER));
        when(userRegistryMock.get("external")).thenReturn(new GenericUser("external", Set.of(Role.USER)));

        SecurityContext sc = filter.getSecurityContext("other.provider.token");

        assertNotNull(sc);
        assertFalse(sc.isUserInRole(Role.ADMIN));
        assertTrue(sc.isUserInRole(Role.USER));
    }

    // --- API Token (oh.*) Auth ---

    @Test
    public void apiTokenSetsUserSecurityContext() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false));
        Authentication auth = new Authentication("testuser", Role.ADMIN);
        ManagedUser user = new ManagedUser("testuser", "salt", "hash");
        user.setRoles(Set.of(Role.ADMIN));
        when(userRegistryMock.authenticate(any(Credentials.class))).thenReturn(auth);
        when(userRegistryMock.get("testuser")).thenReturn(user);
        when(servletRequest.getHeader("X-OPENHAB-TOKEN")).thenReturn(null);
        when(servletRequest.getHeader("Authorization")).thenReturn("Bearer oh.mytoken.secretvalue");

        SecurityContext sc = filter.getSecurityContext(servletRequest, false);

        assertNotNull(sc);
        assertInstanceOf(UserSecurityContext.class, sc);
        assertEquals("ApiToken", sc.getAuthenticationScheme());
    }

    @Test
    public void apiTokenUserNotFoundThrowsAuthenticationException() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false));
        Authentication auth = new Authentication("testuser", Role.ADMIN);
        when(userRegistryMock.authenticate(any(Credentials.class))).thenReturn(auth);
        when(userRegistryMock.get("testuser")).thenReturn(null);
        when(servletRequest.getHeader("X-OPENHAB-TOKEN")).thenReturn(null);
        when(servletRequest.getHeader("Authorization")).thenReturn("Bearer oh.mytoken.secretvalue");

        assertThrows(AuthenticationException.class, () -> filter.getSecurityContext(servletRequest, false));
    }

    // --- X-OPENHAB-TOKEN Header ---

    @Test
    public void altAuthHeaderWithJwtToken() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false));
        Authentication auth = new Authentication("testuser", Role.USER);
        when(jwtHelperMock.verifyAndParseJwtAccessToken("jwt.from.header")).thenReturn(auth);
        when(servletRequest.getHeader("X-OPENHAB-TOKEN")).thenReturn("jwt.from.header");

        SecurityContext sc = filter.getSecurityContext(servletRequest, false);

        assertNotNull(sc);
        assertInstanceOf(JwtSecurityContext.class, sc);
    }

    @Test
    public void altAuthHeaderWithApiToken() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false));
        Authentication auth = new Authentication("testuser", Role.ADMIN);
        ManagedUser user = new ManagedUser("testuser", "salt", "hash");
        user.setRoles(Set.of(Role.ADMIN));
        when(userRegistryMock.authenticate(any(Credentials.class))).thenReturn(auth);
        when(userRegistryMock.get("testuser")).thenReturn(user);
        when(servletRequest.getHeader("X-OPENHAB-TOKEN")).thenReturn("oh.mytoken.secretvalue");

        SecurityContext sc = filter.getSecurityContext(servletRequest, false);

        assertNotNull(sc);
        assertInstanceOf(UserSecurityContext.class, sc);
        assertEquals("ApiToken", sc.getAuthenticationScheme());
    }

    @Test
    public void altAuthHeaderTakesPrecedenceOverAuthorizationHeader() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false));
        Authentication auth = new Authentication("testuser", Role.USER);
        when(jwtHelperMock.verifyAndParseJwtAccessToken("alt.header.token")).thenReturn(auth);
        when(servletRequest.getHeader("X-OPENHAB-TOKEN")).thenReturn("alt.header.token");
        when(servletRequest.getHeader("Authorization")).thenReturn("Bearer other.jwt.token");

        filter.getSecurityContext(servletRequest, false);

        verify(jwtHelperMock).verifyAndParseJwtAccessToken("alt.header.token");
        verify(jwtHelperMock, never()).verifyAndParseJwtAccessToken("other.jwt.token");
    }

    // --- Basic Auth ---

    @Test
    public void basicAuthWithUsernamePasswordWhenAllowed() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false, AuthFilter.CONFIG_ALLOW_BASIC_AUTH, true));
        String credentials = Base64.getEncoder().encodeToString("testuser:testpass".getBytes(StandardCharsets.UTF_8));
        Authentication auth = new Authentication("testuser", Role.ADMIN);
        ManagedUser user = new ManagedUser("testuser", "salt", "hash");
        user.setRoles(Set.of(Role.ADMIN));
        when(userRegistryMock.authenticate(any(Credentials.class))).thenReturn(auth);
        when(userRegistryMock.get("testuser")).thenReturn(user);
        when(servletRequest.getHeader("X-OPENHAB-TOKEN")).thenReturn(null);
        when(servletRequest.getHeader("Authorization")).thenReturn("Basic " + credentials);

        SecurityContext sc = filter.getSecurityContext(servletRequest, false);

        assertNotNull(sc);
        assertInstanceOf(UserSecurityContext.class, sc);
        assertEquals("Basic", sc.getAuthenticationScheme());
    }

    @Test
    public void basicAuthWithUsernamePasswordWhenDisabledThrowsAuthenticationException() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false, AuthFilter.CONFIG_ALLOW_BASIC_AUTH, false));
        String credentials = Base64.getEncoder().encodeToString("testuser:testpass".getBytes(StandardCharsets.UTF_8));
        when(servletRequest.getHeader("X-OPENHAB-TOKEN")).thenReturn(null);
        when(servletRequest.getHeader("Authorization")).thenReturn("Basic " + credentials);

        assertThrows(AuthenticationException.class, () -> filter.getSecurityContext(servletRequest, false));
    }

    @Test
    public void basicAuthSinglePartTreatedAsBearerToken() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false));
        String singlePartToken = Base64.getEncoder().encodeToString("some-jwt-token".getBytes(StandardCharsets.UTF_8));
        Authentication auth = new Authentication("testuser", Role.USER);
        when(jwtHelperMock.verifyAndParseJwtAccessToken("some-jwt-token")).thenReturn(auth);
        when(servletRequest.getHeader("X-OPENHAB-TOKEN")).thenReturn(null);
        when(servletRequest.getHeader("Authorization")).thenReturn("Basic " + singlePartToken);

        SecurityContext sc = filter.getSecurityContext(servletRequest, false);

        assertNotNull(sc);
        assertInstanceOf(JwtSecurityContext.class, sc);
    }

    @Test
    public void basicAuthMoreThanTwoPartsThrowsAuthenticationException() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false, AuthFilter.CONFIG_ALLOW_BASIC_AUTH, true));
        String credentials = Base64.getEncoder().encodeToString("user:pass:extra".getBytes(StandardCharsets.UTF_8));
        when(servletRequest.getHeader("X-OPENHAB-TOKEN")).thenReturn(null);
        when(servletRequest.getHeader("Authorization")).thenReturn("Basic " + credentials);

        assertThrows(AuthenticationException.class, () -> filter.getSecurityContext(servletRequest, false));
    }

    // --- Query Token (accessToken parameter) ---

    @Test
    public void queryTokenAllowedWithBearerToken() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false));
        Authentication auth = new Authentication("testuser", Role.USER);
        when(jwtHelperMock.verifyAndParseJwtAccessToken("jwt.query.token")).thenReturn(auth);
        when(servletRequest.getHeader("X-OPENHAB-TOKEN")).thenReturn(null);
        when(servletRequest.getHeader("Authorization")).thenReturn(null);
        when(servletRequest.getParameterMap()).thenReturn(Map.of("accessToken", new String[] { "jwt.query.token" }));

        SecurityContext sc = filter.getSecurityContext(servletRequest, true);

        assertNotNull(sc);
        assertInstanceOf(JwtSecurityContext.class, sc);
    }

    @Test
    public void queryTokenFallsBackToBasicAuthWhenBearerFails() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false, AuthFilter.CONFIG_ALLOW_BASIC_AUTH, true));
        String base64Credentials = Base64.getEncoder()
                .encodeToString("testuser:testpass".getBytes(StandardCharsets.UTF_8));
        when(jwtHelperMock.verifyAndParseJwtAccessToken(base64Credentials))
                .thenThrow(new AuthenticationException("not a JWT"));
        Authentication auth = new Authentication("testuser", Role.USER);
        ManagedUser user = new ManagedUser("testuser", "salt", "hash");
        user.setRoles(Set.of(Role.USER));
        when(userRegistryMock.authenticate(any(Credentials.class))).thenReturn(auth);
        when(userRegistryMock.get("testuser")).thenReturn(user);
        when(servletRequest.getHeader("X-OPENHAB-TOKEN")).thenReturn(null);
        when(servletRequest.getHeader("Authorization")).thenReturn(null);
        when(servletRequest.getParameterMap()).thenReturn(Map.of("accessToken", new String[] { base64Credentials }));

        SecurityContext sc = filter.getSecurityContext(servletRequest, true);

        assertNotNull(sc);
        assertInstanceOf(UserSecurityContext.class, sc);
    }

    @Test
    public void queryTokenNotUsedWhenAllowQueryTokenIsFalse() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false));
        when(servletRequest.getHeader("X-OPENHAB-TOKEN")).thenReturn(null);
        when(servletRequest.getHeader("Authorization")).thenReturn(null);
        when(servletRequest.getParameterMap()).thenReturn(Map.of("accessToken", new String[] { "some.token" }));

        SecurityContext sc = filter.getSecurityContext(servletRequest, false);

        assertNull(sc);
    }

    // --- Credential Checking Order ---

    @Test
    public void noCredentialsNoImplicitRoleReturnsNull() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false));
        when(servletRequest.getHeader("X-OPENHAB-TOKEN")).thenReturn(null);
        when(servletRequest.getHeader("Authorization")).thenReturn(null);

        SecurityContext sc = filter.getSecurityContext(servletRequest, false);

        assertNull(sc);
    }

    @Test
    public void noCredentialsWithImplicitRoleReturnsAnonymousContext() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, true));
        when(servletRequest.getHeader("X-OPENHAB-TOKEN")).thenReturn(null);
        when(servletRequest.getHeader("Authorization")).thenReturn(null);

        SecurityContext sc = filter.getSecurityContext(servletRequest, false);

        assertNotNull(sc);
        assertInstanceOf(AnonymousUserSecurityContext.class, sc);
    }

    // --- Limiting failed Basic authentication logins ---

    @Test
    public void basicAuthIsCheckedThroughTheLoginLimiter() throws Exception {
        AuthFilter filter = basicAuthFilter();

        filter.getSecurityContext(servletRequest, false);

        verify(loginLimiterMock).check(eq("192.168.0.100"), eq("testuser"), eq("testpass"), any());
        verify(userRegistryMock).authenticate(any(Credentials.class));
    }

    @Test
    public void basicAuthFromQueryIsCheckedThroughTheLoginLimiter() throws Exception {
        AuthFilter filter = basicAuthFilter();
        String base64Credentials = Base64.getEncoder()
                .encodeToString("testuser:testpass".getBytes(StandardCharsets.UTF_8));
        when(jwtHelperMock.verifyAndParseJwtAccessToken(base64Credentials))
                .thenThrow(new AuthenticationException("not a JWT"));
        when(servletRequest.getHeader("Authorization")).thenReturn(null);
        when(servletRequest.getParameterMap()).thenReturn(Map.of("accessToken", new String[] { base64Credentials }));

        filter.getSecurityContext(servletRequest, true);

        verify(loginLimiterMock).check(eq("192.168.0.100"), eq("testuser"), eq("testpass"), any());
    }

    @Test
    public void basicAuthRefusedByTheLoginLimiterIsUnauthorized() throws Exception {
        AuthFilter filter = basicAuthFilter();
        doThrow(new AuthenticationException("Too many consecutive login attempts")).when(loginLimiterMock).check(any(),
                any(), any(), any());

        assertThrows(AuthenticationException.class, () -> filter.getSecurityContext(servletRequest, false));
        verify(userRegistryMock, never()).authenticate(any(Credentials.class));
    }

    @Test
    public void cachedBasicAuthSkipsTheLoginLimiter() throws Exception {
        AuthFilter filter = basicAuthFilter();

        filter.getSecurityContext(servletRequest, false);
        filter.getSecurityContext(servletRequest, false);

        verify(loginLimiterMock, times(1)).check(any(), any(), any(), any());
    }

    /**
     * The login limiter runs checks with the same user name one after another, so a request that waited for an accepted
     * one must not check the password again.
     */
    @Test
    public void basicAuthThatWaitedForAnAcceptedCheckUsesItsResult() throws Exception {
        AuthFilter filter = basicAuthFilter();
        AtomicBoolean otherRequestFirst = new AtomicBoolean(true);
        doAnswer(invocation -> {
            if (otherRequestFirst.getAndSet(false)) {
                filter.getSecurityContext(servletRequest, false);
            }
            return invocation.<PasswordCheck<?>> getArgument(3).run();
        }).when(loginLimiterMock).check(any(), any(), any(), any());

        SecurityContext sc = filter.getSecurityContext(servletRequest, false);

        assertInstanceOf(UserSecurityContext.class, sc);
        verify(userRegistryMock, times(1)).authenticate(any(Credentials.class));
    }

    private AuthFilter basicAuthFilter() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false, AuthFilter.CONFIG_ALLOW_BASIC_AUTH, true));
        String credentials = Base64.getEncoder().encodeToString("testuser:testpass".getBytes(StandardCharsets.UTF_8));
        when(userRegistryMock.authenticate(any(Credentials.class)))
                .thenReturn(new Authentication("testuser", Role.ADMIN));
        when(servletRequest.getHeader("X-OPENHAB-TOKEN")).thenReturn(null);
        when(servletRequest.getHeader("Authorization")).thenReturn("Basic " + credentials);
        return filter;
    }

    // --- Basic Auth Caching ---

    @Test
    public void basicAuthCachedOnSecondCall() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false, AuthFilter.CONFIG_ALLOW_BASIC_AUTH, true));
        String credentials = Base64.getEncoder().encodeToString("testuser:testpass".getBytes(StandardCharsets.UTF_8));
        Authentication auth = new Authentication("testuser", Role.ADMIN);
        ManagedUser user = new ManagedUser("testuser", "salt", "hash");
        user.setRoles(Set.of(Role.ADMIN));
        when(userRegistryMock.authenticate(any(Credentials.class))).thenReturn(auth);
        when(userRegistryMock.get("testuser")).thenReturn(user);
        when(servletRequest.getHeader("X-OPENHAB-TOKEN")).thenReturn(null);
        when(servletRequest.getHeader("Authorization")).thenReturn("Basic " + credentials);

        filter.getSecurityContext(servletRequest, false);
        filter.getSecurityContext(servletRequest, false);

        verify(userRegistryMock, times(1)).authenticate(any(Credentials.class));
    }

    @Test
    public void basicAuthCacheDisabledWithZeroExpiration() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false, AuthFilter.CONFIG_ALLOW_BASIC_AUTH, true,
                AuthFilter.CONFIG_CACHE_EXPIRATION, 0L));
        String credentials = Base64.getEncoder().encodeToString("testuser:testpass".getBytes(StandardCharsets.UTF_8));
        Authentication auth = new Authentication("testuser", Role.ADMIN);
        ManagedUser user = new ManagedUser("testuser", "salt", "hash");
        user.setRoles(Set.of(Role.ADMIN));
        when(userRegistryMock.authenticate(any(Credentials.class))).thenReturn(auth);
        when(userRegistryMock.get("testuser")).thenReturn(user);
        when(servletRequest.getHeader("X-OPENHAB-TOKEN")).thenReturn(null);
        when(servletRequest.getHeader("Authorization")).thenReturn("Basic " + credentials);

        filter.getSecurityContext(servletRequest, false);
        filter.getSecurityContext(servletRequest, false);

        verify(userRegistryMock, times(2)).authenticate(any(Credentials.class));
    }

    // --- getSecurityContext(String bearerToken) overload ---

    @Test
    public void getSecurityContextWithNullBearerTokenReturnsNull() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());

        SecurityContext sc = filter.getSecurityContext((String) null);

        assertNull(sc);
    }

    @Test
    public void getSecurityContextWithJwtBearerToken() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());
        Authentication auth = new Authentication("testuser", Role.USER);
        when(jwtHelperMock.verifyAndParseJwtAccessToken("my.jwt.token")).thenReturn(auth);

        SecurityContext sc = filter.getSecurityContext("my.jwt.token");

        assertNotNull(sc);
        assertInstanceOf(JwtSecurityContext.class, sc);
    }

    @Test
    public void getSecurityContextWithApiTokenBearerToken() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());
        Authentication auth = new Authentication("testuser", Role.ADMIN);
        ManagedUser user = new ManagedUser("testuser", "salt", "hash");
        user.setRoles(Set.of(Role.ADMIN));
        when(userRegistryMock.authenticate(any(Credentials.class))).thenReturn(auth);
        when(userRegistryMock.get("testuser")).thenReturn(user);

        SecurityContext sc = filter.getSecurityContext("oh.mytoken.secretvalue");

        assertNotNull(sc);
        assertInstanceOf(UserSecurityContext.class, sc);
    }

    @Test
    public void trustedNetworkDeniesAccessForSpoofedLoopbackForwardedHeader() throws IOException {
        authFilter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false, AuthFilter.CONFIG_TRUSTED_NETWORKS,
                "127.0.0.1/32"));
        when(servletRequest.getRemoteAddr()).thenReturn("203.0.113.7");
        when(servletRequest.getHeader("x-forwarded-for")).thenReturn("127.0.0.1, 203.0.113.7");
        authFilter.filter(containerRequestContext);

        verify(containerRequestContext, never()).setSecurityContext(any());
    }

    @Test
    public void trustedNetworkAllowsAccessIfRemoteAddressMatchesDespiteUntrustedForwardedHeader() throws IOException {
        authFilter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false, AuthFilter.CONFIG_TRUSTED_NETWORKS,
                "192.168.0.0/24"));
        when(servletRequest.getHeader("x-forwarded-for")).thenReturn("203.0.113.7");
        authFilter.filter(containerRequestContext);

        verify(containerRequestContext).setSecurityContext(any());
    }

    @Test
    public void loopbackTrustedNetworksAreDetected() {
        authFilter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false, AuthFilter.CONFIG_TRUSTED_NETWORKS,
                "127.0.0.1/32, 127.0.0.0/8, ::1/128, 0.0.0.0/0, 192.168.1.0/24, 10.0.0.0/8"));

        assertThat(authFilter.findLoopbackTrustedNetworks(),
                contains("127.0.0.1/32", "127.0.0.0/8", "::1/128", "0.0.0.0/0"));
    }

    @Test
    public void trustedNetworksWithoutLoopbackAreNotReported() {
        authFilter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false, AuthFilter.CONFIG_TRUSTED_NETWORKS,
                "192.168.1.0/24, 10.0.0.0/8, 126.0.0.0/8, 128.0.0.0/8"));

        assertThat(authFilter.findLoopbackTrustedNetworks(), is(empty()));
    }

    /**
     * Behaviour change in 5.3: with a reverse proxy on the same host, every request now has the proxy as its connection
     * peer, so configuring the proxy address as a trusted network grants the implicit user role to all forwarded
     * requests, including those from the internet. The configuration warns about this, but the request is still
     * accepted.
     */
    @Test
    public void trustedNetworkWithLoopbackGrantsAccessToEveryProxiedClient() throws IOException {
        authFilter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false, AuthFilter.CONFIG_TRUSTED_NETWORKS,
                "127.0.0.1/32"));
        when(servletRequest.getRemoteAddr()).thenReturn("127.0.0.1");
        when(servletRequest.getHeader("x-forwarded-for")).thenReturn("203.0.113.7");
        authFilter.filter(containerRequestContext);

        verify(containerRequestContext).setSecurityContext(any());
        // before 5.3: verify(containerRequestContext, never()).setSecurityContext(any());
        assertThat(authFilter.findLoopbackTrustedNetworks(), contains("127.0.0.1/32"));
    }

    /**
     * Behaviour change in 5.3: clients reaching the instance through a reverse proxy can no longer be told apart by
     * their own address, because only the address of the proxy is available. They are treated as external traffic and
     * have to authenticate. This worked before and is the setup the trusted networks option was originally added for,
     * but restoring it would require trusting a forwarded header, which is what allowed the trusted network check to be
     * bypassed.
     */
    @Test
    public void trustedNetworkDeniesAccessForClientBehindProxy() throws IOException {
        authFilter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false, AuthFilter.CONFIG_TRUSTED_NETWORKS,
                "192.168.1.0/24"));
        when(servletRequest.getRemoteAddr()).thenReturn("127.0.0.1");
        when(servletRequest.getHeader("x-forwarded-for")).thenReturn("192.168.1.50");
        authFilter.filter(containerRequestContext);

        verify(containerRequestContext, never()).setSecurityContext(any());
        // before 5.3: verify(containerRequestContext).setSecurityContext(any());
    }
}
