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
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Answers;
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
import org.openhab.core.io.rest.auth.internal.CorsConfiguration;
import org.openhab.core.io.rest.auth.internal.JwtHelper;
import org.openhab.core.io.rest.auth.internal.JwtSecurityContext;
import org.openhab.core.io.rest.auth.internal.LearnedHostNameDTO;
import org.openhab.core.io.rest.auth.internal.UserSecurityContext;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.openhab.core.storage.json.internal.JsonStorage;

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
 * @author Dan Cunningham - Tests for requests from pages of other sites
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
    public @Mock @NonNullByDefault({}) CorsConfiguration corsConfigurationMock;
    public @Mock(answer = Answers.RETURNS_MOCKS) @NonNullByDefault({}) StorageService storageServiceMock;
    private final MapStorage<LearnedHostNameDTO> learnedHostStorage = new MapStorage<>();
    private LocalDate today = LocalDate.of(2026, 12, 9);

    private @Mock @NonNullByDefault({}) ContainerRequestContext containerRequestContext;
    private @Mock @NonNullByDefault({}) HttpServletRequest servletRequest;

    @BeforeEach
    public void setup() throws Exception {
        MockitoAnnotations.openMocks(this);
        when(loginLimiterMock.check(any(), any(), any(), any()))
                .thenAnswer(invocation -> invocation.<PasswordCheck<?>> getArgument(3).run());
        when(servletRequest.getRemoteAddr()).thenReturn("192.168.0.100");
        when(servletRequest.getHeader("Host")).thenReturn("192.168.0.10:8080");
        when(servletRequest.getServerName()).thenReturn("192.168.0.10");
        when(storageServiceMock.<LearnedHostNameDTO> getStorage(eq("org.openhab.restauth.learnedHosts"), any()))
                .thenReturn(learnedHostStorage);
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
        // neither the host name of the build machine nor the current day must decide the tests
        return new AuthFilter(jwtHelperMock, userRegistryMock, loginLimiterMock, corsConfigurationMock,
                storageServiceMock) {
            @Override
            Set<String> lookUpMachineHostNames() {
                return Set.of();
            }

            @Override
            LocalDate today() {
                return today;
            }
        };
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

    // --- Requests that a browser sends for a page of another site (CSRF, cross-site WebSocket hijacking) ---

    /**
     * Sets up the mocked request as one that a browser sends without credentials.
     */
    private HttpServletRequest browserRequest(String method, String host, @Nullable String origin) {
        when(servletRequest.getMethod()).thenReturn(method);
        when(servletRequest.getHeader("Host")).thenReturn(host);
        when(servletRequest.getServerName()).thenReturn(host.replaceFirst(":\\d+$", ""));
        when(servletRequest.getHeader("Origin")).thenReturn(origin);
        return servletRequest;
    }

    private HttpServletRequest webSocketHandshake(String host, @Nullable String origin) {
        browserRequest("GET", host, origin);
        when(servletRequest.getHeader("Upgrade")).thenReturn("websocket");
        when(servletRequest.getHeader("Sec-WebSocket-Version")).thenReturn("13");
        return servletRequest;
    }

    private void enableCors(boolean enabled) {
        when(corsConfigurationMock.isEnabled()).thenReturn(enabled);
    }

    @ParameterizedTest
    @CsvSource({ //
            // what a page of another site can make a browser send without asking first
            "POST,   openhab.local:8080, http://attacker.example", //
            "POST,   192.168.0.10:8080,  https://attacker.example", //
            // the origin "null" of sandboxed frames and of pages that hide where they come from
            "POST,   openhab.local:8080, null", //
            "POST,   openhab.local:8080, http://openhab.local.attacker.example", //
            "POST,   openhab.local:8080, http://openhab.local:8080.attacker.example", //
            "POST,   openhab.local:8080, http://192.168.0.10:8080", //
            // what such a page can send if CORS allowed it
            "PUT,    openhab.local:8080, http://attacker.example", //
            "DELETE, openhab.local:8080, http://attacker.example", //
            "PATCH,  openhab.local:8080, http://attacker.example" })
    public void crossOriginWriteDoesNotGetImplicitUserRole(String method, String host, String origin) throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());

        assertNull(filter.getSecurityContext(browserRequest(method, host, origin), false));
    }

    @Test
    public void crossOriginWriteIsLeftWithoutSecurityContext() throws IOException {
        authFilter.activate(Map.of());
        browserRequest("POST", "openhab.local:8080", "http://attacker.example");

        authFilter.filter(containerRequestContext);

        verify(containerRequestContext, never()).setSecurityContext(any());
        verify(containerRequestContext, never()).abortWith(any());
    }

    @ParameterizedTest
    @ValueSource(strings = { "http://attacker.example", "null" })
    public void crossOriginWebSocketHandshakeDoesNotGetImplicitUserRole(String origin) throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());

        assertNull(filter.getSecurityContext(webSocketHandshake("openhab.local:8080", origin), true));
    }

    @Test
    public void webSocketHandshakeIsRecognizedByEitherHeader() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());
        browserRequest("GET", "openhab.local:8080", "http://attacker.example");

        when(servletRequest.getHeader("Upgrade")).thenReturn("WebSocket");
        assertNull(filter.getSecurityContext(servletRequest, true));

        // a proxy can drop Upgrade, and WebSocket over HTTP/2 has none
        when(servletRequest.getHeader("Upgrade")).thenReturn(null);
        when(servletRequest.getHeader("Sec-WebSocket-Version")).thenReturn("13");
        assertNull(filter.getSecurityContext(servletRequest, true));
    }

    @Test
    public void crossOriginWriteFromTrustedNetworkDoesNotGetImplicitUserRole() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false, AuthFilter.CONFIG_TRUSTED_NETWORKS,
                "192.168.0.0/24"));

        assertNull(filter.getSecurityContext(browserRequest("POST", "openhab.local:8080", "http://attacker.example"),
                false));
        assertNull(
                filter.getSecurityContext(webSocketHandshake("openhab.local:8080", "http://attacker.example"), true));
        assertInstanceOf(AnonymousUserSecurityContext.class, filter
                .getSecurityContext(browserRequest("POST", "openhab.local:8080", "http://openhab.local:8080"), false));
    }

    @ParameterizedTest
    @CsvSource({ //
            // the UIs served by openHAB itself
            "POST,   openhab.local:8080,         http://openhab.local:8080", //
            "PUT,    192.168.0.10:8080,          http://192.168.0.10:8080", //
            "POST,   '[fd00::10]:8443',          'https://[fd00::10]:8443'", //
            "DELETE, OpenHAB.local:8080,         http://openhab.local:8080", //
            "POST,   openhab.local.,             http://openhab.local", //
            // browsers accept an underscore in host names
            "POST,   open_hab:8080,              http://open_hab:8080", //
            "POST,   my_nas.local,               http://my_nas.local", //
            // host names are compared without ports
            "POST,   openhab.local:8080,         https://openhab.local:8443" })
    public void sameOriginWriteKeepsImplicitUserRole(String method, String host, String origin) throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());

        assertInstanceOf(AnonymousUserSecurityContext.class,
                filter.getSecurityContext(browserRequest(method, host, origin), false));
    }

    @ParameterizedTest
    @CsvSource({ //
            // the connector on this machine forwards the browser's request with the cloud's port in Host
            "home.myopenhab.org:443,     https://home.myopenhab.org", //
            "connect.myopenhab.org:3000, https://connect.myopenhab.org" })
    public void myopenhabRequestKeepsImplicitUserRole(String host, String origin) throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());
        when(servletRequest.getRemoteAddr()).thenReturn("127.0.0.1");

        assertInstanceOf(AnonymousUserSecurityContext.class,
                filter.getSecurityContext(browserRequest("POST", host, origin), false));
        assertNull(filter.getSecurityContext(browserRequest("POST", host, "https://attacker.example"), false));
    }

    @Test
    public void sameOriginWebSocketHandshakeKeepsImplicitUserRole() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());

        assertInstanceOf(AnonymousUserSecurityContext.class,
                filter.getSecurityContext(webSocketHandshake("openhab.local:8080", "http://openhab.local:8080"), true));
    }

    @ParameterizedTest
    @ValueSource(strings = { "POST", "PUT", "DELETE", "GET" })
    public void requestWithoutOriginKeepsImplicitUserRole(String method) throws Exception {
        // what apps, scripts and the myopenHAB connector send for their own requests
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());

        assertInstanceOf(AnonymousUserSecurityContext.class,
                filter.getSecurityContext(browserRequest(method, "openhab.local:8080", null), false));
        assertInstanceOf(AnonymousUserSecurityContext.class,
                filter.getSecurityContext(webSocketHandshake("openhab.local:8080", null), true));
    }

    @ParameterizedTest
    @ValueSource(strings = { "GET", "HEAD", "OPTIONS" })
    public void crossOriginReadKeepsImplicitUserRole(String method) throws Exception {
        // the browser keeps the answer from the page, as CORS is off
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());

        assertInstanceOf(AnonymousUserSecurityContext.class, filter
                .getSecurityContext(browserRequest(method, "openhab.local:8080", "http://attacker.example"), false));
    }

    @ParameterizedTest
    @CsvSource(nullValues = "NULL", value = { //
            // a reverse proxy with HTTPS that replaces Host and sends no X-Forwarded-Host
            "same-origin, localhost:8080,     https://openhab.example.org, true", //
            "none,        openhab.local:8443, NULL,                        true", //
            "cross-site,  openhab.local:8443, https://openhab.local:8443,  false", //
            "cross-site,  openhab.local:8443, NULL,                        false", //
            // another port of the same host
            "same-site,   openhab.local:8443, https://openhab.local:9443,  true", //
            "same-site,   openhab.local:8443, https://nas.openhab.local,   false", //
            "same-site,   openhab.local:8443, NULL,                        false" })
    public void fetchSiteHeaderIsUsedWhenPresent(String fetchSite, String host, @Nullable String origin,
            boolean allowed) throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());
        browserRequest("POST", host, origin);
        when(servletRequest.getHeader("Sec-Fetch-Site")).thenReturn(fetchSite);

        assertEquals(allowed, filter.getSecurityContext(servletRequest, false) instanceof AnonymousUserSecurityContext);
    }

    @Test
    public void originMayMatchForwardedHostName() throws Exception {
        // a reverse proxy that replaces Host and passes the browser's name on in X-Forwarded-Host
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());
        when(servletRequest.getHeaders("X-Forwarded-Host"))
                .thenAnswer(invocation -> Collections.enumeration(List.of("openhab.home.arpa")));

        assertInstanceOf(AnonymousUserSecurityContext.class, filter
                .getSecurityContext(browserRequest("POST", "localhost:8080", "https://openhab.home.arpa"), false));
        assertNull(
                filter.getSecurityContext(browserRequest("POST", "localhost:8080", "https://attacker.example"), false));
    }

    @Test
    public void credentialsAreNotAffectedByOriginOrHostName() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_ALLOW_BASIC_AUTH, true));
        when(jwtHelperMock.verifyAndParseJwtAccessToken("valid.jwt.token"))
                .thenReturn(new Authentication("testuser", Role.USER));
        when(userRegistryMock.authenticate(any(Credentials.class)))
                .thenReturn(new Authentication("testuser", Role.USER));
        HttpServletRequest request = browserRequest("POST", "attacker.example:8080", "http://attacker.example");

        when(request.getHeader("Authorization")).thenReturn("Bearer valid.jwt.token");
        assertInstanceOf(JwtSecurityContext.class, filter.getSecurityContext(request, false));

        when(request.getHeader("Authorization")).thenReturn(
                "Basic " + Base64.getEncoder().encodeToString("testuser:testpass".getBytes(StandardCharsets.UTF_8)));
        assertInstanceOf(UserSecurityContext.class, filter.getSecurityContext(request, false));

        when(request.getHeader("Authorization")).thenReturn(null);
        when(request.getHeader("X-OPENHAB-TOKEN")).thenReturn("oh.token.secret");
        assertInstanceOf(UserSecurityContext.class, filter.getSecurityContext(request, false));

        when(request.getHeader("X-OPENHAB-TOKEN")).thenReturn(null);
        webSocketHandshake("attacker.example:8080", "http://attacker.example");
        when(request.getParameterMap()).thenReturn(Map.of("accessToken", new String[] { "valid.jwt.token" }));
        assertInstanceOf(JwtSecurityContext.class, filter.getSecurityContext(request, true));
    }

    @Test
    public void corsKeepsImplicitUserRoleForPagesOfOtherSites() throws Exception {
        enableCors(true);
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());

        assertInstanceOf(AnonymousUserSecurityContext.class, filter
                .getSecurityContext(browserRequest("POST", "openhab.local:8080", "http://dashboard.example"), false));
        assertInstanceOf(AnonymousUserSecurityContext.class,
                filter.getSecurityContext(webSocketHandshake("openhab.local:8080", "http://dashboard.example"), true));
    }

    @Test
    public void disabledCorsDoesNotKeepImplicitUserRole() throws Exception {
        enableCors(false);
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());

        assertNull(filter.getSecurityContext(browserRequest("POST", "openhab.local:8080", "http://dashboard.example"),
                false));
    }

    @Test
    public void corsChangeAppliesWithoutRestart() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());
        browserRequest("POST", "openhab.local:8080", "http://dashboard.example");

        enableCors(true);
        assertInstanceOf(AnonymousUserSecurityContext.class, filter.getSecurityContext(servletRequest, false));
        enableCors(false);
        assertNull(filter.getSecurityContext(servletRequest, false));
    }

    // --- Host names (DNS rebinding) ---

    @ParameterizedTest
    @ValueSource(strings = { "127.0.0.1:8080", "192.168.0.10", "[::1]:8080", "[fe80::1]", "localhost:8080", "openhab",
            "OpenHAB:8080", "openhabian.local", "openhabian.local.", "a.b.lan", "openhab.home.arpa", "openhab.internal",
            "nas.localdomain", "ui.localhost", "nas.home", "nas.corp", "myopenhab.org", "home.myopenhab.org:443",
            "connect.myopenhab.org" })
    public void localHostNameIsTrusted(String host) throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());

        assertInstanceOf(AnonymousUserSecurityContext.class,
                filter.getSecurityContext(browserRequest("GET", host, null), false));
    }

    /**
     * Behaviour change in 5.3: requests without credentials need a host name that cannot belong to somebody else, or
     * one listed in the trusted host names.
     */
    @ParameterizedTest
    @ValueSource(strings = { "attacker.example:8080", "openhab.local.attacker.example", "127.0.0.1.attacker.example",
            "nas.lan.attacker.example", "openhab.notlocal", "openhab.fritz.box", "openhab.example.org", "nas.intranet",
            "nas.private", "myopenhab.org.attacker.example", "notmyopenhab.org" })
    public void foreignHostNameIsRefused(String host) throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());

        // a page under a rebound name is same-origin, so Origin does not help
        assertNull(filter.getSecurityContext(browserRequest("GET", host, null), false));
        assertNull(filter.getSecurityContext(webSocketHandshake(host, "http://" + host), true));
    }

    @Test
    public void foreignHostNameIsRefusedInTrustedNetwork() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_IMPLICIT_USER_ROLE, false, AuthFilter.CONFIG_TRUSTED_NETWORKS,
                "192.168.0.0/24"));

        assertNull(filter.getSecurityContext(browserRequest("GET", "attacker.example:8080", null), false));
    }

    @Test
    public void trustedHostsAreAccepted() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_TRUSTED_HOSTS,
                "openhab.example.org, Home.Example.NET:8443 ,*.my.example.com,, https://url.example.org/, "
                        + "http://port.example.org:8443/basicui/app, not a name, .dot.example.org, Bücher.example"));

        for (String host : List.of("openhab.example.org", "OPENHAB.example.org:443", "home.example.net",
                "a.my.example.com", "b.a.my.example.com", "url.example.org", "port.example.org",
                "xn--bcher-kva.example")) {
            assertInstanceOf(AnonymousUserSecurityContext.class,
                    filter.getSecurityContext(browserRequest("GET", host, null), false), host);
        }
        for (String host : List.of("example.org", "other.example.org", "my.example.com", "amy.example.com",
                "a.dot.example.org", "not a name")) {
            assertNull(filter.getSecurityContext(browserRequest("GET", host, null), false), host);
        }
    }

    @Test
    public void machineHostNameIsTrusted() throws Exception {
        AuthFilter filter = new AuthFilter(jwtHelperMock, userRegistryMock, loginLimiterMock, corsConfigurationMock,
                storageServiceMock) {
            @Override
            Set<String> lookUpMachineHostNames() {
                return Set.of("server.example.org");
            }
        };
        filter.activate(Map.of());

        assertInstanceOf(AnonymousUserSecurityContext.class,
                filter.getSecurityContext(browserRequest("GET", "server.example.org:8080", null), false));
        assertNull(filter.getSecurityContext(browserRequest("GET", "other.example.org:8080", null), false));
    }

    @Test
    public void forwardedHostNamesMustBeTrustedToo() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_TRUSTED_HOSTS, "openhab.example.org"));
        browserRequest("GET", "localhost:8080", null);

        // a page can send this header as well, so it never stands in for Host
        when(servletRequest.getHeaders("X-Forwarded-Host"))
                .thenReturn(Collections.enumeration(List.of("attacker.example")));
        assertNull(filter.getSecurityContext(servletRequest, false));

        when(servletRequest.getHeaders("X-Forwarded-Host"))
                .thenReturn(Collections.enumeration(List.of("openhab.example.org:8443, attacker.example")));
        assertNull(filter.getSecurityContext(servletRequest, false));

        when(servletRequest.getHeaders("X-Forwarded-Host"))
                .thenReturn(Collections.enumeration(List.of("openhab.example.org", "attacker.example")));
        assertNull(filter.getSecurityContext(servletRequest, false));

        when(servletRequest.getHeaders("X-Forwarded-Host"))
                .thenReturn(Collections.enumeration(List.of("openhab.example.org:8443, localhost")));
        assertInstanceOf(AnonymousUserSecurityContext.class, filter.getSecurityContext(servletRequest, false));

        browserRequest("GET", "attacker.example:8080", null);
        when(servletRequest.getHeaders("X-Forwarded-Host"))
                .thenReturn(Collections.enumeration(List.of("openhab.example.org")));
        assertNull(filter.getSecurityContext(servletRequest, false));
    }

    @Test
    public void hostHeaderAndServerNameMustBothBeTrusted() throws Exception {
        // Jetty takes the server name from forwarded headers if it is set up to do so
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());
        browserRequest("GET", "attacker.example:8080", null);

        when(servletRequest.getServerName()).thenReturn("localhost");
        assertNull(filter.getSecurityContext(servletRequest, false));

        when(servletRequest.getHeader("Host")).thenReturn("localhost:8080");
        when(servletRequest.getServerName()).thenReturn("attacker.example");
        assertNull(filter.getSecurityContext(servletRequest, false));

        when(servletRequest.getHeader("Host")).thenReturn(null);
        when(servletRequest.getServerName()).thenReturn(null);
        assertNull(filter.getSecurityContext(servletRequest, false));
    }

    @Test
    public void corsDoesNotKeepImplicitUserRoleForForeignHostNames() throws Exception {
        enableCors(true);
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());

        assertNull(filter.getSecurityContext(browserRequest("GET", "attacker.example:8080", null), false));
    }

    // --- Names confirmed by administrators on the sign-in page ---

    @ParameterizedTest
    @ValueSource(strings = { "127.0.0.1", "::1" })
    public void requestFromThisMachineIsCheckedToo(String remoteAddress) throws Exception {
        // a reverse proxy on this machine that answers any name forwards rebound pages from there
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());
        when(servletRequest.getRemoteAddr()).thenReturn(remoteAddress);

        assertNull(filter.getSecurityContext(browserRequest("GET", "attacker.example", null), false));
    }

    private HttpServletRequest administratorRequest(String host) throws Exception {
        when(jwtHelperMock.verifyAndParseJwtAccessToken("admin.jwt.token"))
                .thenReturn(new Authentication("testuser", Role.ADMIN, Role.USER));
        HttpServletRequest request = browserRequest("GET", host, null);
        when(request.getHeader("Authorization")).thenReturn("Bearer admin.jwt.token");
        return request;
    }

    private void withoutCredentials() {
        when(servletRequest.getHeader("Authorization")).thenReturn(null);
        when(servletRequest.getHeader("X-OPENHAB-TOKEN")).thenReturn(null);
        when(servletRequest.getHeaders("X-Forwarded-Host")).thenReturn(null);
    }

    private static User user(String name, String... roles) {
        ManagedUser user = new ManagedUser(name, "salt", "hash");
        user.setRoles(Set.of(roles));
        return user;
    }

    private static final User ADMINISTRATOR = user("testuser", Role.ADMIN, Role.USER);

    private static Instant startOf(String day) {
        return LocalDate.parse(day).atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    private LearnedHostNameDTO storedEntry(String name) {
        return assertInstanceOf(LearnedHostNameDTO.class, learnedHostStorage.entries.get(name), name);
    }

    private void storeLearnedHostName(String name, @Nullable String lastUsed) {
        LearnedHostNameDTO entry = new LearnedHostNameDTO();
        entry.user = "admin";
        entry.lastUsed = lastUsed != null ? startOf(lastUsed) : null;
        learnedHostStorage.put(name, entry);
    }

    private boolean isTrustedWithoutCredentials(AuthFilter filter, String host) throws Exception {
        withoutCredentials();
        return filter.getSecurityContext(browserRequest("GET", host, null),
                false) instanceof AnonymousUserSecurityContext;
    }

    @Test
    public void signInPageIsToldWhichNameIsNotTrusted() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_TRUSTED_HOSTS, "configured.example.org"));

        assertNull(filter.getUntrustedHostName(browserRequest("GET", "openhab.local:8080", null)));
        assertNull(filter.getUntrustedHostName(browserRequest("GET", "configured.example.org", null)));
        assertEquals("oh.example.org", filter.getUntrustedHostName(browserRequest("GET", "OH.example.org:8443", null)));

        // a reverse proxy that replaces Host and passes the browser's name on
        browserRequest("GET", "localhost:8080", null);
        when(servletRequest.getHeaders("X-Forwarded-Host"))
                .thenAnswer(invocation -> Collections.enumeration(List.of("proxy.example.org")));
        assertEquals("proxy.example.org", filter.getUntrustedHostName(servletRequest));

        // of several unknown names, the one in the browser's address bar comes first
        browserRequest("GET", "backend.example.net:8080", null);
        when(servletRequest.getHeaders("X-Forwarded-Host"))
                .thenAnswer(invocation -> Collections.enumeration(List.of("first.example.org, second.example.org")));
        assertEquals("first.example.org", filter.getUntrustedHostName(servletRequest));
        when(servletRequest.getHeaders("X-Forwarded-Host")).thenReturn(null);
        when(servletRequest.getServerName()).thenReturn("server.example.net");
        assertEquals("server.example.net", filter.getUntrustedHostName(servletRequest));
    }

    @Test
    public void administratorConfirmationTeachesHostName() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());
        assertFalse(isTrustedWithoutCredentials(filter, "oh.example.org"));

        filter.learnHostName("oh.example.org", ADMINISTRATOR);

        assertEquals(Set.of("oh.example.org"), learnedHostStorage.entries.keySet());
        LearnedHostNameDTO entry = storedEntry("oh.example.org");
        assertEquals("testuser", entry.user);
        assertEquals(startOf("2026-12-09"), entry.lastUsed);
        assertTrue(isTrustedWithoutCredentials(filter, "oh.example.org"));
        assertNull(filter.getUntrustedHostName(browserRequest("GET", "oh.example.org", null)));
        assertFalse(isTrustedWithoutCredentials(filter, "other.example.org"));
    }

    @Test
    public void confirmationOfUserWithoutAdministratorRoleTeachesNothing() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());

        filter.learnHostName("oh.example.org", user("plainuser", Role.USER));

        assertFalse(isTrustedWithoutCredentials(filter, "oh.example.org"));
        assertTrue(learnedHostStorage.entries.isEmpty());
    }

    /**
     * Credentials, even an administrator's, do not make a name trusted. openHAB shows its sign-in page under any name,
     * so a sign-in under the name of another site would make that site trusted.
     */
    @Test
    public void credentialsDoNotTeachHostNames() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_ALLOW_BASIC_AUTH, true));
        when(userRegistryMock.authenticate(any(Credentials.class)))
                .thenReturn(new Authentication("testuser", Role.ADMIN, Role.USER));
        HttpServletRequest request = administratorRequest("oh.example.org:8443");
        when(request.getHeaders("X-Forwarded-Host"))
                .thenAnswer(invocation -> Collections.enumeration(List.of("proxy.example.org")));

        assertInstanceOf(JwtSecurityContext.class, filter.getSecurityContext(request, false));
        when(request.getHeader("Authorization")).thenReturn(
                "Basic " + Base64.getEncoder().encodeToString("testuser:testpass".getBytes(StandardCharsets.UTF_8)));
        assertInstanceOf(UserSecurityContext.class, filter.getSecurityContext(request, false));
        when(request.getHeader("Authorization")).thenReturn(null);
        when(request.getHeader("X-OPENHAB-TOKEN")).thenReturn("oh.token.secret");
        assertInstanceOf(UserSecurityContext.class, filter.getSecurityContext(request, false));

        assertTrue(learnedHostStorage.entries.isEmpty());
        assertFalse(isTrustedWithoutCredentials(filter, "oh.example.org"));
        assertFalse(isTrustedWithoutCredentials(filter, "proxy.example.org"));
    }

    @Test
    public void trustedOrInvalidNamesAreNotLearned() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_TRUSTED_HOSTS, "*.example.org"));

        for (String name : List.of("openhab.local", "192.168.0.10", "oh.example.org", "bad name", "a..b.example.net",
                "a/b.example.net", "OH.example.net")) {
            filter.learnHostName(name, ADMINISTRATOR);
        }

        assertTrue(learnedHostStorage.entries.isEmpty());
    }

    @Test
    public void expiredNamesDoNotCountAgainstTheLimit() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());
        for (int i = 0; i < 20; i++) {
            filter.learnHostName("name" + i + ".example.org", ADMINISTRATOR);
        }
        today = LocalDate.of(2027, 12, 10);

        filter.learnHostName("new.example.org", ADMINISTRATOR);

        assertEquals(Set.of("new.example.org"), learnedHostStorage.entries.keySet());
        assertTrue(isTrustedWithoutCredentials(filter, "new.example.org"));
    }

    @Test
    public void learnedHostNamesAreKeptAcrossRestarts() throws Exception {
        storeLearnedHostName("oh.example.org", "2026-12-01");
        // edited by hand: written back in normal form, and a missing date counts as today
        storeLearnedHostName("Edited.Example.org.", null);
        // a day after today, from a clock that was ahead, would keep the name longer
        storeLearnedHostName("future.example.org", "2029-12-09");
        // a value of another type counts like one without a date
        learnedHostStorage.entries.put("string.example.org", "admin");
        storeLearnedHostName("not a name", "2026-12-01");
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());

        for (String host : List.of("oh.example.org", "edited.example.org", "future.example.org",
                "string.example.org")) {
            assertInstanceOf(AnonymousUserSecurityContext.class,
                    filter.getSecurityContext(browserRequest("GET", host, null), false), host);
        }
        assertNull(filter.getSecurityContext(browserRequest("GET", "not a name", null), false));
        assertEquals(Set.of("oh.example.org", "edited.example.org", "future.example.org", "string.example.org"),
                learnedHostStorage.entries.keySet());
        assertEquals(startOf("2026-12-01"), storedEntry("oh.example.org").lastUsed);
        for (String name : List.of("edited.example.org", "future.example.org", "string.example.org")) {
            assertEquals(startOf("2026-12-09"), storedEntry(name).lastUsed, name);
        }
    }

    @Test
    public void unusedLearnedHostNamesAreForgotten() throws Exception {
        storeLearnedHostName("old.example.org", "2025-12-08");
        storeLearnedHostName("recent.example.org", "2025-12-09");
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());

        assertNull(filter.getSecurityContext(browserRequest("GET", "old.example.org", null), false));
        assertInstanceOf(AnonymousUserSecurityContext.class,
                filter.getSecurityContext(browserRequest("GET", "recent.example.org", null), false));
        assertEquals(Set.of("recent.example.org"), learnedHostStorage.entries.keySet());
    }

    @Test
    public void unusedLearnedHostNamesAreForgottenWhileRunning() throws Exception {
        List<String> names = List.of("host.example.org", "origin.example.org", "admin.example.org");
        names.forEach(name -> storeLearnedHostName(name, "2026-12-01"));
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());

        today = LocalDate.of(2027, 12, 1);
        assertTrue(isTrustedWithoutCredentials(filter, "host.example.org"));
        assertInstanceOf(AnonymousUserSecurityContext.class, filter
                .getSecurityContext(browserRequest("POST", "openhab.lan:8080", "https://origin.example.org"), false));
        today = LocalDate.of(2027, 12, 2);
        int writes = learnedHostStorage.writes;

        // each name is used in another way first
        assertFalse(isTrustedWithoutCredentials(filter, "host.example.org"));
        assertNull(filter.getSecurityContext(browserRequest("POST", "openhab.lan:8080", "https://origin.example.org"),
                false));
        assertInstanceOf(JwtSecurityContext.class,
                filter.getSecurityContext(administratorRequest("admin.example.org"), false));

        assertTrue(learnedHostStorage.entries.isEmpty());
        assertEquals(writes + 3, learnedHostStorage.writes);
        for (String name : names) {
            assertFalse(isTrustedWithoutCredentials(filter, name), name);
            assertEquals(name, filter.getUntrustedHostName(browserRequest("GET", name, null)));
        }
    }

    /**
     * An administrator can confirm a name again while a request finds its old entry expired. The new entry must stay.
     */
    @Test
    public void nameConfirmedAgainWhileItIsForgottenIsKept() throws Exception {
        storeLearnedHostName("oh.example.org", "2026-12-01");
        AtomicBoolean confirmAgain = new AtomicBoolean();
        AuthFilter filter = new AuthFilter(jwtHelperMock, userRegistryMock, loginLimiterMock, corsConfigurationMock,
                storageServiceMock) {
            @Override
            Set<String> lookUpMachineHostNames() {
                return Set.of();
            }

            @Override
            LocalDate today() {
                if (confirmAgain.getAndSet(false)) {
                    learnHostName("oh.example.org", ADMINISTRATOR);
                }
                return today;
            }
        };
        filter.activate(Map.of());
        today = LocalDate.of(2027, 12, 2);

        confirmAgain.set(true);
        assertFalse(isTrustedWithoutCredentials(filter, "oh.example.org"));

        assertTrue(isTrustedWithoutCredentials(filter, "oh.example.org"));
        assertEquals(startOf("2027-12-02"), storedEntry("oh.example.org").lastUsed);
    }

    @Test
    public void learnedHostNameIsMarkedAsUsedOnceADay() throws Exception {
        storeLearnedHostName("oh.example.org", "2026-06-01");
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());
        int writes = learnedHostStorage.writes;

        filter.getSecurityContext(administratorRequest("oh.example.org"), false);
        filter.getSecurityContext(administratorRequest("oh.example.org"), false);
        assertEquals(writes + 1, learnedHostStorage.writes);
        assertEquals(startOf("2026-12-09"), storedEntry("oh.example.org").lastUsed);

        today = today.plusDays(1);
        filter.getSecurityContext(administratorRequest("oh.example.org"), false);
        assertEquals(writes + 2, learnedHostStorage.writes);
        assertEquals(startOf("2026-12-10"), storedEntry("oh.example.org").lastUsed);

        // a year after the last use by an administrator, the name is still trusted
        today = LocalDate.of(2027, 12, 10);
        assertTrue(isTrustedWithoutCredentials(filter, "oh.example.org"));
    }

    @Test
    public void administratorWithCachedBasicLoginKeepsLearnedHostName() throws Exception {
        storeLearnedHostName("oh.example.org", "2026-06-01");
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_ALLOW_BASIC_AUTH, true));
        // a reverse proxy on this machine that asks for Basic authentication and passes it on
        when(servletRequest.getRemoteAddr()).thenReturn("127.0.0.1");
        when(userRegistryMock.authenticate(any(Credentials.class)))
                .thenReturn(new Authentication("testuser", Role.ADMIN));
        when(browserRequest("GET", "oh.example.org", null).getHeader("Authorization")).thenReturn(
                "Basic " + Base64.getEncoder().encodeToString("testuser:testpass".getBytes(StandardCharsets.UTF_8)));

        assertInstanceOf(UserSecurityContext.class, filter.getSecurityContext(servletRequest, false));
        today = today.plusDays(1);
        assertInstanceOf(UserSecurityContext.class, filter.getSecurityContext(servletRequest, false));

        verify(userRegistryMock, times(1)).authenticate(any(Credentials.class));
        assertEquals(startOf("2026-12-10"), storedEntry("oh.example.org").lastUsed);
    }

    @Test
    public void userWithoutAdministratorRoleDoesNotKeepLearnedHostName() throws Exception {
        storeLearnedHostName("oh.example.org", "2026-06-01");
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());
        int writes = learnedHostStorage.writes;
        when(userRegistryMock.get("plainuser")).thenReturn(user("plainuser", Role.USER));
        when(jwtHelperMock.verifyAndParseJwtAccessToken("user.jwt.token"))
                .thenReturn(new Authentication("plainuser", Role.USER));
        when(browserRequest("GET", "oh.example.org", null).getHeader("Authorization"))
                .thenReturn("Bearer user.jwt.token");

        assertInstanceOf(JwtSecurityContext.class, filter.getSecurityContext(servletRequest, false));

        assertEquals(writes, learnedHostStorage.writes);
        assertEquals(startOf("2026-06-01"), storedEntry("oh.example.org").lastUsed);
    }

    @Test
    public void learnedHostNamesAreLimited() throws Exception {
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());
        for (int i = 0; i <= 20; i++) {
            filter.learnHostName("name" + i + ".example.org", ADMINISTRATOR);
        }

        assertEquals(20, learnedHostStorage.entries.size());
        assertTrue(isTrustedWithoutCredentials(filter, "name19.example.org"));
        assertFalse(isTrustedWithoutCredentials(filter, "name20.example.org"));
    }

    @Test
    public void originMayMatchLearnedOrConfiguredHostName() throws Exception {
        // a reverse proxy that replaces Host with the name of openHAB
        storeLearnedHostName("learned.example.org", "2026-12-01");
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of(AuthFilter.CONFIG_TRUSTED_HOSTS, "configured.example.org, *.wildcard.example.org"));

        for (String origin : List.of("https://learned.example.org", "https://configured.example.org")) {
            assertInstanceOf(AnonymousUserSecurityContext.class,
                    filter.getSecurityContext(browserRequest("POST", "openhab.lan:8080", origin), false), origin);
        }
        // a wildcard entry and the names trusted automatically can belong to another device in the network
        for (String origin : List.of("https://printer.wildcard.example.org", "http://nas.lan", "http://192.168.0.20",
                "http://printer")) {
            assertNull(filter.getSecurityContext(browserRequest("POST", "openhab.lan:8080", origin), false), origin);
        }
        // the wildcard entry still covers the host name check
        assertInstanceOf(AnonymousUserSecurityContext.class,
                filter.getSecurityContext(browserRequest("GET", "oh.wildcard.example.org", null), false));
    }

    // --- Learned names in the JSON storage that openHAB uses ---

    private JsonStorage<LearnedHostNameDTO> jsonStorage(Path file) throws IOException {
        // the storage writes a copy of each version there
        Files.createDirectories(file.resolveSibling("backup"));
        JsonStorage<LearnedHostNameDTO> storage = new JsonStorage<>(file.toFile(), getClass().getClassLoader(), 0, 0, 0,
                List.of());
        when(storageServiceMock.<LearnedHostNameDTO> getStorage(eq("org.openhab.restauth.learnedHosts"), any()))
                .thenReturn(storage);
        return storage;
    }

    @Test
    public void learnedHostNamesAreStoredWithTheirDay(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("learnedHosts.json");
        JsonStorage<LearnedHostNameDTO> storage = jsonStorage(file);
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());

        filter.learnHostName("oh.example.org", ADMINISTRATOR);
        storage.flush();

        assertThat(Files.readString(file), containsString("\"lastUsed\": \"2026-12-09T00:00:00Z\""));
        JsonStorage<LearnedHostNameDTO> reloaded = jsonStorage(file);
        AuthFilter restarted = createAuthFilter();
        restarted.activate(Map.of());
        assertTrue(isTrustedWithoutCredentials(restarted, "oh.example.org"));
        today = LocalDate.of(2027, 12, 10);
        assertFalse(isTrustedWithoutCredentials(restarted, "oh.example.org"));
        // writes are scheduled, and must not reach the directory while it is deleted
        reloaded.flush();
    }

    /**
     * Entries edited by hand keep their name, with today as the day, also when the storage cannot read them: a day
     * written as text or as something else, a time outside the range of a date, a class that does not exist, or a
     * value of another type.
     */
    @Test
    public void storedEntriesWithoutUsableDayAreKept(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("learnedHosts.json");
        Files.writeString(file, """
                {
                  "date.example.org": {
                    "class": "org.openhab.core.io.rest.auth.internal.LearnedHostNameDTO",
                    "value": { "user": "admin", "lastUsed": "2026-12-01" }
                  },
                  "junk.example.org": {
                    "class": "org.openhab.core.io.rest.auth.internal.LearnedHostNameDTO",
                    "value": { "user": "admin", "lastUsed": "soon" }
                  },
                  "far.example.org": {
                    "class": "org.openhab.core.io.rest.auth.internal.LearnedHostNameDTO",
                    "value": { "user": "admin", "lastUsed": "+1000000000-01-01T00:00:00Z" }
                  },
                  "unknown.example.org": {
                    "class": "org.example.Missing",
                    "value": { "user": "admin", "lastUsed": "2026-12-01" }
                  },
                  "string.example.org": {
                    "class": "java.lang.String",
                    "value": "admin"
                  }
                }
                """);
        JsonStorage<LearnedHostNameDTO> storage = jsonStorage(file);
        AuthFilter filter = createAuthFilter();
        filter.activate(Map.of());

        for (String name : List.of("date.example.org", "junk.example.org", "far.example.org", "unknown.example.org",
                "string.example.org")) {
            assertTrue(isTrustedWithoutCredentials(filter, name), name);
            LearnedHostNameDTO entry = storage.get(name);
            assertNotNull(entry, name);
            assertEquals(startOf("2026-12-09"), entry.lastUsed, name);
        }
        storage.flush();
    }

    /**
     * Keeps stored values in memory, as the JSON storage keeps them between restarts, and counts the writes. Like the
     * JSON storage, it returns a value of another type without a cast.
     */
    private static class MapStorage<T> implements Storage<T> {
        private final Map<String, @Nullable Object> entries = new HashMap<>();
        private int writes;

        @Override
        public @Nullable T put(String key, @Nullable T value) {
            writes++;
            return cast(entries.put(key, value));
        }

        @Override
        public @Nullable T remove(String key) {
            writes++;
            return cast(entries.remove(key));
        }

        @Override
        public boolean containsKey(String key) {
            return entries.containsKey(key);
        }

        @Override
        public @Nullable T get(String key) {
            return cast(entries.get(key));
        }

        @Override
        public Collection<String> getKeys() {
            return entries.keySet();
        }

        @Override
        public Collection<@Nullable T> getValues() {
            return entries.values().stream().map(MapStorage::<T> cast).toList();
        }

        @SuppressWarnings("unchecked")
        private static <T> @Nullable T cast(@Nullable Object value) {
            return (T) value;
        }
    }
}
