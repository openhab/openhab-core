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
package org.openhab.core.internal.auth;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.openhab.core.auth.Authentication;
import org.openhab.core.auth.AuthenticationException;
import org.openhab.core.auth.ManagedUser;
import org.openhab.core.auth.Role;
import org.openhab.core.auth.User;
import org.openhab.core.auth.UserApiToken;
import org.openhab.core.auth.UserApiTokenCredentials;
import org.openhab.core.auth.UserSession;
import org.openhab.core.auth.UsernamePasswordCredentials;
import org.openhab.core.library.types.DateTimeType;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceEvent;
import org.osgi.framework.ServiceListener;
import org.osgi.framework.ServiceReference;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * @author Yannick Schaus - Initial contribution
 * @author Gabor Bicskei - Added regression tests for role and auth behavior
 * @author Dan Cunningham - Tests for session and API token limits, session expiry and first user sign-up
 */
@ExtendWith(MockitoExtension.class)
@NonNullByDefault
public class UserRegistryImplTest {

    @SuppressWarnings("rawtypes")
    private @Mock @NonNullByDefault({}) ServiceReference managedProviderRefMock;
    private @Mock @NonNullByDefault({}) BundleContext bundleContextMock;
    private @Mock @NonNullByDefault({}) ManagedUserProvider managedProviderMock;

    private @NonNullByDefault({}) UserRegistryImpl registry;
    private @NonNullByDefault({}) ServiceListener providerTracker;

    private final MapStorage stateStorage = new MapStorage();
    private final StorageService storageService = new StorageService() {
        @Override
        @SuppressWarnings("unchecked")
        public <T> Storage<T> getStorage(String name, @Nullable ClassLoader classLoader) {
            assertEquals(UserRegistryImpl.STATE_STORAGE_NAME, name);
            return (Storage<T>) stateStorage;
        }

        @Override
        public <T> Storage<T> getStorage(String name) {
            return getStorage(name, null);
        }
    };

    @BeforeEach
    @SuppressWarnings("unchecked")
    public void setup() throws Exception {
        when(bundleContextMock.getService(same(managedProviderRefMock))).thenReturn(managedProviderMock);

        registry = new UserRegistryImpl(bundleContextMock, Map.of(), storageService);
        registry.setManagedProvider(managedProviderMock);
        registry.waitForCompletedAsyncActivationTasks();

        ArgumentCaptor<ServiceListener> captor = ArgumentCaptor.forClass(ServiceListener.class);
        verify(bundleContextMock).addServiceListener(captor.capture(), any());
        providerTracker = captor.getValue();
        providerTracker.serviceChanged(new ServiceEvent(ServiceEvent.REGISTERED, managedProviderRefMock));
    }

    @Test
    public void testGetEmpty() throws Exception {
        User res = registry.get("none");
        assertNull(res);
    }

    @Test
    public void testUserManagement() throws Exception {
        User user = registry.register("username", "password", Set.of("administrator"));
        registry.added(managedProviderMock, user);
        assertNotNull(user);
        registry.authenticate(new UsernamePasswordCredentials("username", "password"));
        registry.changePassword(user, "password2");
        registry.authenticate(new UsernamePasswordCredentials("username", "password2"));
        registry.remove(user.getName());
        registry.removed(managedProviderMock, user);
        user = registry.get("username");
        assertNull(user);
    }

    @Test
    public void testSessions() throws Exception {
        ManagedUser user = (ManagedUser) registry.register("username", "password", Set.of("administrator"));
        registry.added(managedProviderMock, user);
        assertNotNull(user);
        UserSession session1 = new UserSession(UUID.randomUUID().toString(), "s1", "urn:test", "urn:test", "scope");
        UserSession session2 = new UserSession(UUID.randomUUID().toString(), "s2", "urn:test", "urn:test", "scope2");
        UserSession session3 = new UserSession(UUID.randomUUID().toString(), "s3", "urn:test", "urn:test", "scope3");
        registry.addUserSession(user, session1);
        registry.addUserSession(user, session2);
        registry.addUserSession(user, session3);
        assertEquals(3, user.getSessions().size());
        registry.removeUserSession(user, session3);
        assertEquals(2, user.getSessions().size());
        registry.clearSessions(user);
        assertEquals(0, user.getSessions().size());
    }

    @Test
    public void testApiTokens() throws Exception {
        ManagedUser user = (ManagedUser) registry.register("username", "password", Set.of("administrator"));
        registry.added(managedProviderMock, user);
        assertNotNull(user);
        String token1 = registry.addUserApiToken(user, "token1", "scope1");
        String token2 = registry.addUserApiToken(user, "token2", "scope2");
        String token3 = registry.addUserApiToken(user, "token3", "scope3");
        assertEquals(3, user.getApiTokens().size());
        registry.authenticate(new UserApiTokenCredentials(token1));
        registry.authenticate(new UserApiTokenCredentials(token2));
        registry.authenticate(new UserApiTokenCredentials(token3));
        registry.removeUserApiToken(user,
                user.getApiTokens().stream().filter(t -> "token1".equals(t.getName())).findAny().get());
        registry.removeUserApiToken(user,
                user.getApiTokens().stream().filter(t -> "token2".equals(t.getName())).findAny().get());
        registry.removeUserApiToken(user,
                user.getApiTokens().stream().filter(t -> "token3".equals(t.getName())).findAny().get());
        assertEquals(0, user.getApiTokens().size());
    }

    // --- Custom Role Strings ---

    @Test
    public void customRoleStringsAccepted() throws Exception {
        // The registry does not validate role strings — any string is accepted
        User user = registry.register("roleuser", "password", Set.of("custom_role", "another_role"));
        registry.added(managedProviderMock, user);

        assertNotNull(user);
        assertTrue(user.getRoles().contains("custom_role"));
        assertTrue(user.getRoles().contains("another_role"));
    }

    @Test
    public void standardRolesAccepted() throws Exception {
        User user = registry.register("stduser", "password", Set.of(Role.ADMIN, Role.USER));
        registry.added(managedProviderMock, user);

        assertTrue(user.getRoles().contains(Role.ADMIN));
        assertTrue(user.getRoles().contains(Role.USER));
    }

    @Test
    public void rolesPreservedAfterAuthentication() throws Exception {
        Set<String> roles = Set.of(Role.ADMIN, "custom_role");
        User user = registry.register("roleuser", "password", roles);
        registry.added(managedProviderMock, user);

        Authentication auth = registry.authenticate(new UsernamePasswordCredentials("roleuser", "password"));

        assertEquals("roleuser", auth.getUsername());
        assertTrue(auth.getRoles().contains(Role.ADMIN));
        assertTrue(auth.getRoles().contains("custom_role"));
    }

    @Test
    public void rolesSurviveRoundTripViaSetRoles() throws Exception {
        ManagedUser user = (ManagedUser) registry.register("roleuser", "password", Set.of(Role.ADMIN, Role.USER));
        registry.added(managedProviderMock, user);

        // Verify initial roles
        assertEquals(2, user.getRoles().size());
        assertTrue(user.getRoles().contains(Role.ADMIN));
        assertTrue(user.getRoles().contains(Role.USER));

        // Modify roles directly on ManagedUser (simulating addRole)
        user.getRoles().add("custom_role");
        assertEquals(3, user.getRoles().size());

        // Authenticate and verify all roles come back
        Authentication auth = registry.authenticate(new UsernamePasswordCredentials("roleuser", "password"));
        assertTrue(auth.getRoles().contains(Role.ADMIN));
        assertTrue(auth.getRoles().contains(Role.USER));
        assertTrue(auth.getRoles().contains("custom_role"));
    }

    @Test
    public void removeRoleFromUser() throws Exception {
        ManagedUser user = (ManagedUser) registry.register("roleuser", "password",
                Set.of(Role.ADMIN, Role.USER, "extra_role"));
        registry.added(managedProviderMock, user);

        assertEquals(3, user.getRoles().size());

        // Remove a role
        user.getRoles().remove("extra_role");
        assertEquals(2, user.getRoles().size());
        assertFalse(user.getRoles().contains("extra_role"));

        // Verify removed role does not appear in authentication
        Authentication auth = registry.authenticate(new UsernamePasswordCredentials("roleuser", "password"));
        assertFalse(auth.getRoles().contains("extra_role"));
        assertTrue(auth.getRoles().contains(Role.ADMIN));
        assertTrue(auth.getRoles().contains(Role.USER));
    }

    @Test
    public void emptyRolesAccepted() throws Exception {
        User user = registry.register("noroleuser", "password", Set.of());
        registry.added(managedProviderMock, user);

        assertTrue(user.getRoles().isEmpty());

        Authentication auth = registry.authenticate(new UsernamePasswordCredentials("noroleuser", "password"));
        assertTrue(auth.getRoles().isEmpty());
    }

    // --- Authentication Error Cases ---

    @Test
    public void authenticateUnknownUserThrowsException() {
        assertThrows(AuthenticationException.class,
                () -> registry.authenticate(new UsernamePasswordCredentials("nonexistent", "password")));
    }

    @Test
    public void authenticateWrongPasswordThrowsException() throws Exception {
        User user = registry.register("testuser", "correct_password", Set.of(Role.USER));
        registry.added(managedProviderMock, user);

        assertThrows(AuthenticationException.class,
                () -> registry.authenticate(new UsernamePasswordCredentials("testuser", "wrong_password")));
    }

    @Test
    public void oldPasswordFailsAfterChangePassword() throws Exception {
        User user = registry.register("testuser", "oldpass", Set.of(Role.USER));
        registry.added(managedProviderMock, user);

        registry.authenticate(new UsernamePasswordCredentials("testuser", "oldpass"));
        registry.changePassword(user, "newpass");

        assertThrows(AuthenticationException.class,
                () -> registry.authenticate(new UsernamePasswordCredentials("testuser", "oldpass")));

        // New password works
        registry.authenticate(new UsernamePasswordCredentials("testuser", "newpass"));
    }

    // --- API Token Format and Validation ---

    @Test
    public void apiTokenHasCorrectFormat() throws Exception {
        ManagedUser user = (ManagedUser) registry.register("testuser", "password", Set.of(Role.USER));
        registry.added(managedProviderMock, user);

        String token = registry.addUserApiToken(user, "mytoken", "scope");

        // Format: oh.{name}.{random}
        assertTrue(token.startsWith("oh.mytoken."));
        String[] parts = token.split("\\.");
        assertEquals(3, parts.length);
        assertEquals("oh", parts[0]);
        assertEquals("mytoken", parts[1]);
        assertFalse(parts[2].isEmpty());
    }

    @Test
    public void apiTokenNonAlphanumericNameRejected() throws Exception {
        ManagedUser user = (ManagedUser) registry.register("testuser", "password", Set.of(Role.USER));
        registry.added(managedProviderMock, user);

        assertThrows(IllegalArgumentException.class, () -> registry.addUserApiToken(user, "invalid-name", "scope"));
        assertThrows(IllegalArgumentException.class, () -> registry.addUserApiToken(user, "invalid_name", "scope"));
        assertThrows(IllegalArgumentException.class, () -> registry.addUserApiToken(user, "invalid name", "scope"));
    }

    @Test
    public void apiTokenInvalidFormatThrowsException() throws Exception {
        ManagedUser user = (ManagedUser) registry.register("testuser", "password", Set.of(Role.USER));
        registry.added(managedProviderMock, user);

        // Wrong prefix
        assertThrows(AuthenticationException.class,
                () -> registry.authenticate(new UserApiTokenCredentials("bad.token.value")));
        // Too few parts
        assertThrows(AuthenticationException.class,
                () -> registry.authenticate(new UserApiTokenCredentials("oh.onlytwoparts")));
        // Too many parts
        assertThrows(AuthenticationException.class,
                () -> registry.authenticate(new UserApiTokenCredentials("oh.token.value.extra")));
    }

    @Test
    public void apiTokenWithUnknownNameThrowsException() throws Exception {
        ManagedUser user = (ManagedUser) registry.register("testuser", "password", Set.of(Role.USER));
        registry.added(managedProviderMock, user);
        registry.addUserApiToken(user, "realtoken", "scope");

        assertThrows(AuthenticationException.class,
                () -> registry.authenticate(new UserApiTokenCredentials("oh.faketoken.randomvalue")));
    }

    @Test
    public void apiTokenAuthenticationReturnsCorrectScope() throws Exception {
        ManagedUser user = (ManagedUser) registry.register("testuser", "password", Set.of(Role.ADMIN));
        registry.added(managedProviderMock, user);

        String token = registry.addUserApiToken(user, "scopedtoken", "items:read");

        Authentication auth = registry.authenticate(new UserApiTokenCredentials(token));
        assertEquals("items:read", auth.getScope());
        assertEquals("testuser", auth.getUsername());
    }

    // --- Session Management Edge Cases ---

    @Test
    public void addSessionToNonAuthenticatedUserThrows() {
        // GenericUser does not implement AuthenticatedUser, so this should fail
        // We test with a mock User that is not AuthenticatedUser
        org.openhab.core.auth.GenericUser genericUser = new org.openhab.core.auth.GenericUser("testuser",
                Set.of(Role.USER));
        // We can't add genericUser to the registry easily, but we can test the method directly
        // by first adding it as a known user
        // Instead, test that the method validates the type
        UserSession session = new UserSession(UUID.randomUUID().toString(), "rt", "cid", "uri", "scope");
        assertThrows(IllegalArgumentException.class, () -> registry.addUserSession(genericUser, session));
    }

    @Test
    public void registerWithEmptyPasswordThrows() {
        assertThrows(IllegalArgumentException.class,
                () -> registry.register("testuser", "", Set.of(Role.USER)));
    }

    @Test
    public void changePasswordToEmptyPasswordThrows() throws Exception {
        User user = registry.register("testuser", "oldpass", Set.of(Role.USER));
        registry.added(managedProviderMock, user);

        assertThrows(IllegalArgumentException.class, () -> registry.changePassword(user, ""));

        registry.authenticate(new UsernamePasswordCredentials("testuser", "oldpass"));
    }

    @Test
    public void changePasswordOnNonManagedUserThrows() {
        org.openhab.core.auth.GenericUser genericUser = new org.openhab.core.auth.GenericUser("testuser",
                Set.of(Role.USER));
        assertThrows(IllegalArgumentException.class, () -> registry.changePassword(genericUser, "newpass"));
    }

    // --- Limits on what a user can add to their own record ---

    @Test
    public void addingASessionAtTheLimitDropsTheLeastRecentlyRefreshedOne() throws Exception {
        ManagedUser user = (ManagedUser) registry.register("testuser", "password", Set.of(Role.USER));
        registry.added(managedProviderMock, user);

        Instant now = Instant.now();
        List<UserSession> sessions = new ArrayList<>();
        for (int i = 0; i < UserRegistryImpl.MAX_SESSIONS; i++) {
            sessions.add(session("rt" + i, now.minus(Duration.ofMinutes(UserRegistryImpl.MAX_SESSIONS - i))));
            registry.addUserSession(user, sessions.get(i));
        }
        assertEquals(100, user.getSessions().size());

        // the oldest session is refreshed again, so the second oldest becomes the least recently refreshed one
        sessions.getFirst().setLastRefreshTime(Date.from(now));
        UserSession newSession = session("new", now);
        registry.addUserSession(user, newSession);

        assertEquals(100, user.getSessions().size());
        assertTrue(user.getSessions().contains(newSession));
        assertTrue(user.getSessions().contains(sessions.getFirst()));
        assertFalse(user.getSessions().contains(sessions.get(1)));
    }

    @Test
    public void expiredSessionsAreDroppedWhenASessionIsAdded() throws Exception {
        ManagedUser user = (ManagedUser) registry.register("testuser", "password", Set.of(Role.USER));
        registry.added(managedProviderMock, user);
        Instant now = Instant.now();
        UserSession expired = session("expired", now.minus(UserSession.MAX_IDLE_TIME).minus(Duration.ofDays(1)));
        UserSession idle = session("idle", now.minus(UserSession.MAX_IDLE_TIME).plus(Duration.ofDays(1)));
        user.setSessions(new ArrayList<>(List.of(expired, idle)));

        UserSession newSession = session("new", now);
        registry.addUserSession(user, newSession);

        assertEquals(List.of(idle, newSession), user.getSessions());
    }

    @Test
    public void apiTokenWithTooLongNameOrScopeRejected() throws Exception {
        ManagedUser user = (ManagedUser) registry.register("testuser", "password", Set.of(Role.USER));
        registry.added(managedProviderMock, user);

        String name = "n".repeat(UserRegistryImpl.MAX_API_TOKEN_NAME_LENGTH);
        String scope = "s".repeat(UserRegistryImpl.MAX_API_TOKEN_SCOPE_LENGTH);
        registry.addUserApiToken(user, name, scope);
        assertThrows(IllegalArgumentException.class, () -> registry.addUserApiToken(user, name + "n", "scope"));
        assertThrows(IllegalArgumentException.class, () -> registry.addUserApiToken(user, "name", scope + "s"));
        assertEquals(1, user.getApiTokens().size());
    }

    @Test
    public void numberOfApiTokensIsLimited() throws Exception {
        ManagedUser user = (ManagedUser) registry.register("testuser", "password", Set.of(Role.USER));
        registry.added(managedProviderMock, user);

        for (int i = 0; i < UserRegistryImpl.MAX_API_TOKENS; i++) {
            registry.addUserApiToken(user, "token" + i, "scope");
        }
        assertEquals(250, user.getApiTokens().size());
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> registry.addUserApiToken(user, "onetoomany", "scope"));
        assertEquals("Too many API tokens, at most 250 per user, remove unused ones first", e.getMessage());
        assertEquals(250, user.getApiTokens().size());

        // removing a token makes room for a new one
        registry.removeUserApiToken(user, user.getApiTokens().getFirst());
        registry.addUserApiToken(user, "onetoomany", "scope");
        assertEquals(250, user.getApiTokens().size());
    }

    // --- Clean-up of stored sessions and API tokens when the users are loaded ---

    @Test
    public void loadingUsersRemovesExpiredAndExcessSessionsButKeepsExcessApiTokens() throws Exception {
        Instant now = Instant.now();
        ManagedUser busy = new ManagedUser("busy", "salt", "hash");
        List<UserSession> sessions = new ArrayList<>();
        for (int i = 0; i < 130; i++) {
            sessions.add(session("rt" + i, now.minus(Duration.ofHours(i))));
        }
        sessions.add(session("expired", now.minus(UserSession.MAX_IDLE_TIME).minus(Duration.ofDays(1))));
        busy.setSessions(new ArrayList<>(sessions));
        // more API tokens than are allowed for new ones
        List<UserApiToken> apiTokens = new ArrayList<>();
        for (int i = 0; i < UserRegistryImpl.MAX_API_TOKENS + 10; i++) {
            apiTokens.add(new UserApiToken("token" + i, "hash:salt",
                    "s".repeat(UserRegistryImpl.MAX_API_TOKEN_SCOPE_LENGTH)));
        }
        busy.setApiTokens(new ArrayList<>(apiTokens));
        ManagedUser quiet = new ManagedUser("quiet", "salt", "hash");
        quiet.setSessions(new ArrayList<>(List.of(session("q", now))));

        UserRegistryImpl loaded = registryLoading(busy, quiet);

        ManagedUser loadedBusy = (ManagedUser) loaded.get("busy");
        assertNotNull(loadedBusy);
        assertEquals(sessions.subList(0, 100), loadedBusy.getSessions());
        assertEquals(apiTokens, loadedBusy.getApiTokens());
        verify(managedProviderMock).update(busy);
        verify(managedProviderMock, never()).update(quiet);
    }

    // --- First user sign-up ---

    @Test
    public void newInstallationAllowsSignupUntilTheFirstAccountIsAdded() throws Exception {
        assertTrue(registry.isFirstUserSignupAllowed());

        User admin = registry.register("admin", "password", Set.of(Role.ADMIN));
        registry.added(managedProviderMock, admin);

        assertFalse(registry.isFirstUserSignupAllowed());
        assertTrue(stateStorage.containsKey(UserRegistryImpl.ACCOUNT_CREATED_KEY));

        // removing every account doesn't offer the sign-up again
        registry.remove("admin");
        registry.removed(managedProviderMock, admin);
        assertTrue(registry.getAll().isEmpty());
        assertFalse(registry.isFirstUserSignupAllowed());
    }

    @Test
    public void anyAddedUserEndsTheSignup() throws Exception {
        User user = registry.register("someone", "password", Set.of(Role.USER));
        registry.added(managedProviderMock, user);

        assertFalse(registry.isFirstUserSignupAllowed());
    }

    @Test
    public void existingUsersAreRememberedWhenLoaded() throws Exception {
        UserRegistryImpl loaded = registryLoading(new ManagedUser("owner", "salt", "hash"));

        assertFalse(loaded.isFirstUserSignupAllowed());
        assertTrue(stateStorage.containsKey(UserRegistryImpl.ACCOUNT_CREATED_KEY));
    }

    @Test
    public void emptiedUserStoreDoesNotAllowSignupOnceAccountsExisted() throws Exception {
        stateStorage.put(UserRegistryImpl.ACCOUNT_CREATED_KEY, Instant.now().toString());

        UserRegistryImpl loaded = registryLoading();

        assertTrue(loaded.getAll().isEmpty());
        assertFalse(loaded.isFirstUserSignupAllowed());

        // registering an administrator, as the console command does, still works
        User admin = loaded.register("admin", "password", Set.of(Role.ADMIN));
        verify(managedProviderMock).add(admin);
    }

    @Test
    public void emptiedUserStoreLogsHowToAddAnAdministrator() throws Exception {
        LoggerContext logging = (LoggerContext) LoggerFactory.getILoggerFactory();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logging.getLogger(UserRegistryImpl.class).addAppender(appender);
        try {
            // a new installation has no accounts either, but offers the sign-up, so there is nothing to warn about
            registryLoading();
            assertEquals(List.of(), warnings(appender));

            stateStorage.put(UserRegistryImpl.ACCOUNT_CREATED_KEY, Instant.now().toString());
            registryLoading();
        } finally {
            logging.getLogger(UserRegistryImpl.class).detachAppender(appender);
        }

        List<String> warnings = warnings(appender);
        assertEquals(1, warnings.size());
        assertTrue(warnings.getFirst().contains("'openhab:users add <name> <password> administrator'"));
    }

    private static List<String> warnings(ListAppender<ILoggingEvent> appender) {
        return appender.list.stream().filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Test
    public void loadingUsersRemovesOversizedSessions() throws Exception {
        ManagedUser user = new ManagedUser("attacked", "salt", "hash");
        UserSession atTheLimits = new UserSession(UUID.randomUUID().toString(), "limits", "c".repeat(2048),
                "r".repeat(2048), "s".repeat(256));
        UserSession longScope = new UserSession(UUID.randomUUID().toString(), "scope", "cid", "uri", "s".repeat(257));
        UserSession longClientId = new UserSession(UUID.randomUUID().toString(), "client", "c".repeat(2049), "uri",
                "scope");
        UserSession longRedirectUri = new UserSession(UUID.randomUUID().toString(), "redirect", "cid", "r".repeat(2049),
                "scope");
        user.setSessions(new ArrayList<>(List.of(atTheLimits, longScope, longClientId, longRedirectUri)));

        registryLoading(user);

        assertEquals(List.of(atTheLimits), user.getSessions());
        verify(managedProviderMock).update(user);
    }

    @Test
    public void loadingUsersRemovesOversizedApiTokens() throws Exception {
        ManagedUser user = new ManagedUser("attacked", "salt", "hash");
        UserApiToken atTheLimits = new UserApiToken("n".repeat(256), "hash:salt", "s".repeat(256));
        UserApiToken longName = new UserApiToken("n".repeat(257), "hash:salt", "scope");
        UserApiToken longScope = new UserApiToken("token", "hash:salt", "s".repeat(100_000));
        user.setApiTokens(new ArrayList<>(List.of(atTheLimits, longName, longScope)));

        registryLoading(user);

        assertEquals(List.of(atTheLimits), user.getApiTokens());
        verify(managedProviderMock).update(user);
    }

    /**
     * A hand-edited user store can hold sessions without a last refresh time, which the clean-up and the session
     * limit have to cope with.
     */
    @Test
    public void sessionsWithoutRefreshTimeAreHandled() throws Exception {
        Instant now = Instant.now();
        UserSession createdNow = loadedWithout(session("createdNow", now), "lastRefreshTime");
        UserSession createdLongAgo = withCreatedTime(loadedWithout(session("createdLongAgo", now), "lastRefreshTime"),
                now.minus(UserSession.MAX_IDLE_TIME).minus(Duration.ofDays(1)));
        UserSession withoutTimes = loadedWithout(session("withoutTimes", now), "lastRefreshTime", "createdTime");
        assertFalse(createdNow.isExpired(now));
        assertTrue(createdLongAgo.isExpired(now));
        assertTrue(withoutTimes.isExpired(now));

        List<UserSession> refreshed = new ArrayList<>();
        for (int i = 1; i <= 100; i++) {
            refreshed.add(session("rt" + i, now.minus(Duration.ofHours(i))));
        }
        List<UserSession> sessions = new ArrayList<>(refreshed);
        sessions.addAll(List.of(createdNow, createdLongAgo, withoutTimes));
        ManagedUser user = new ManagedUser("edited", "salt", "hash");
        user.setSessions(sessions);

        registryLoading(user);

        // the two expired sessions are removed, then the least recently refreshed one to stay within the limit
        assertEquals(100, user.getSessions().size());
        assertTrue(user.getSessions().contains(createdNow));
        assertFalse(user.getSessions().contains(createdLongAgo));
        assertFalse(user.getSessions().contains(withoutTimes));
        assertFalse(user.getSessions().contains(refreshed.getLast()));
    }

    @Test
    public void brokenStoredUserDoesNotStopTheRegistry() throws Exception {
        // a record without its list of sessions, as Gson loads it from a hand-edited user store
        ManagedUser broken = gson().fromJson(
                "{\"name\":\"broken\",\"passwordHash\":\"hash\",\"passwordSalt\":\"salt\"}", ManagedUser.class);
        ManagedUser other = new ManagedUser("other", "salt", "hash");
        other.setSessions(new ArrayList<>(
                List.of(session("expired", Instant.now().minus(UserSession.MAX_IDLE_TIME).minus(Duration.ofDays(1))))));

        UserRegistryImpl loaded = registryLoading(broken, other);

        assertNotNull(loaded.get("broken"));
        assertTrue(other.getSessions().isEmpty());
        assertFalse(loaded.isFirstUserSignupAllowed());
    }

    @Test
    public void unreadableMarkerStoreKeepsSignupClosed() throws Exception {
        StorageService unreadable = new StorageService() {
            @Override
            public <T> Storage<T> getStorage(String name, @Nullable ClassLoader classLoader) {
                throw new IllegalStateException("users_state.json cannot be read");
            }

            @Override
            public <T> Storage<T> getStorage(String name) {
                return getStorage(name, null);
            }
        };
        when(managedProviderMock.getAll()).thenReturn(List.of());
        UserRegistryImpl loaded = new UserRegistryImpl(bundleContextMock, Map.of(), unreadable);
        loaded.setManagedProvider(managedProviderMock);
        loaded.waitForCompletedAsyncActivationTasks();

        assertTrue(loaded.getAll().isEmpty());
        assertFalse(loaded.isFirstUserSignupAllowed());

        // accounts can still be added and used to sign in
        User admin = loaded.register("admin", "password", Set.of(Role.ADMIN));
        loaded.added(managedProviderMock, admin);
        assertEquals("admin", loaded.authenticate(new UsernamePasswordCredentials("admin", "password")).getUsername());
    }

    @Test
    public void sessionExpiresAfterTheMaximumIdleTime() {
        Instant lastRefresh = Instant.parse("2026-01-01T12:00:00Z");
        UserSession session = session("rt", lastRefresh);

        assertFalse(session.isExpired(lastRefresh));
        assertFalse(session.isExpired(lastRefresh.plus(Duration.ofDays(90))));
        assertTrue(session.isExpired(lastRefresh.plus(Duration.ofDays(90)).plusMillis(1)));
    }

    private static Gson gson() {
        return new GsonBuilder().setDateFormat(DateTimeType.DATE_PATTERN_JSON_COMPAT).create();
    }

    /**
     * Stores the session and loads it again without the given values, as from a hand-edited user store.
     */
    private static UserSession loadedWithout(UserSession session, String... fields) {
        JsonObject json = gson().toJsonTree(session).getAsJsonObject();
        for (String field : fields) {
            json.remove(field);
        }
        return Objects.requireNonNull(gson().fromJson(json, UserSession.class));
    }

    private static UserSession withCreatedTime(UserSession session, Instant createdTime) {
        JsonObject json = gson().toJsonTree(session).getAsJsonObject();
        json.add("createdTime", gson().toJsonTree(Date.from(createdTime)));
        return Objects.requireNonNull(gson().fromJson(json, UserSession.class));
    }

    private static UserSession session(String refreshToken, Instant lastRefreshTime) {
        UserSession session = new UserSession(UUID.randomUUID().toString(), refreshToken, "cid", "uri", "scope");
        session.setLastRefreshTime(Date.from(lastRefreshTime));
        return session;
    }

    /**
     * Creates a registry the way it is started, with a user store that already holds the given users.
     */
    private UserRegistryImpl registryLoading(User... storedUsers) {
        when(managedProviderMock.getAll()).thenReturn(List.of(storedUsers));
        UserRegistryImpl loaded = new UserRegistryImpl(bundleContextMock, Map.of(), storageService);
        loaded.setManagedProvider(managedProviderMock);
        loaded.waitForCompletedAsyncActivationTasks();
        return loaded;
    }

    /**
     * Storage kept in memory, standing in for the JSON storage.
     */
    private static class MapStorage implements Storage<String> {
        private final Map<String, String> map = new HashMap<>();

        @Override
        public @Nullable String put(String key, @Nullable String value) {
            return value == null ? map.remove(key) : map.put(key, value);
        }

        @Override
        public @Nullable String remove(String key) {
            return map.remove(key);
        }

        @Override
        public boolean containsKey(String key) {
            return map.containsKey(key);
        }

        @Override
        public @Nullable String get(String key) {
            return map.get(key);
        }

        @Override
        public Collection<String> getKeys() {
            return map.keySet();
        }

        @Override
        public Collection<@Nullable String> getValues() {
            return new ArrayList<>(map.values());
        }
    }
}
