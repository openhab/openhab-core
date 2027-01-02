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
import java.util.Comparator;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.openhab.core.auth.AuthenticatedUser;
import org.openhab.core.auth.AuthenticationException;
import org.openhab.core.auth.ManagedUser;
import org.openhab.core.auth.PendingToken;
import org.openhab.core.auth.Role;
import org.openhab.core.auth.User;
import org.openhab.core.auth.UserApiToken;
import org.openhab.core.auth.UserApiTokenCredentials;
import org.openhab.core.auth.UserSession;
import org.openhab.core.auth.UsernamePasswordCredentials;
import org.openhab.core.common.registry.RegistryChangeListener;
import org.openhab.core.io.json.InstantTypeAdapter;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.osgi.framework.BundleContext;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;

/**
 * Tests the {@link UserRegistryImpl} with the {@link ManagedUserProvider} and a storage, for changes of a user's record
 * that run at the same time or start from an older copy of the record.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class UserRegistryImplStorageTest {

    private final UserStorage users = new UserStorage();
    private final UserStorage state = new UserStorage();
    private final StorageService storageService = new StorageService() {
        @Override
        @SuppressWarnings("unchecked")
        public <T> Storage<T> getStorage(String name, @Nullable ClassLoader classLoader) {
            return (Storage<T>) ("users".equals(name) ? users : state);
        }

        @Override
        public <T> Storage<T> getStorage(String name) {
            return getStorage(name, null);
        }
    };
    private @NonNullByDefault({}) UserRegistryImpl registry;

    @BeforeEach
    public void setUp() {
        registry = start(new UserRegistryImpl(mock(BundleContext.class), Map.of(), storageService));
    }

    private UserRegistryImpl start(UserRegistryImpl registry) {
        registry.setManagedProvider(new ManagedUserProvider(storageService));
        registry.waitForCompletedAsyncActivationTasks();
        return registry;
    }

    /**
     * An update that is being written while the user is removed must not write the user back.
     */
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void updateRunningDuringRemovalDoesNotBringTheUserBack() throws Exception {
        User bob = registry.register("bob", "secret", Set.of(Role.USER));

        runDuringWrite(() -> registry.update(bob), () -> registry.remove("bob"));

        assertNull(users.get("bob"));
        assertNull(registry.get("bob"));
    }

    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void refreshRunningDuringRemovalDoesNotBringTheUserBack() throws Exception {
        User bob = registry.register("bob", "secret", Set.of(Role.USER));
        UserSession session = new UserSession(UUID.randomUUID().toString(), "rt", "cid", "uri", "scope");
        registry.addUserSession(bob, session);

        runDuringWrite(() -> registry.refreshUserSession(bob, session), () -> registry.remove("bob"));

        assertNull(users.get("bob"));
        assertNull(registry.get("bob"));
        assertFalse(registry.refreshUserSession(bob, session));
    }

    /**
     * A copy of a user read before the user was removed and added again must not replace the new user's record.
     */
    @Test
    public void copyFromBeforeTheUserWasAddedAgainIsNotStored() throws Exception {
        User oldBob = registry.register("bob", "old secret", Set.of(Role.ADMIN));
        registry.remove("bob");
        User newBob = registry.register("bob", "new secret", Set.of(Role.USER));

        assertNull(registry.update(oldBob));

        assertSame(newBob, registry.get("bob"));
        assertSame(newBob, users.get("bob"));
        assertDoesNotThrow(() -> registry.authenticate(new UsernamePasswordCredentials("bob", "new secret")));
        assertThrows(AuthenticationException.class,
                () -> registry.authenticate(new UsernamePasswordCredentials("bob", "old secret")));
    }

    @Test
    public void changesThroughACopyAreMadeToTheCurrentRecord() throws Exception {
        User oldBob = registry.register("bob", "old secret", Set.of(Role.ADMIN));
        registry.remove("bob");
        User newBob = registry.register("bob", "new secret", Set.of(Role.USER));

        registry.addUserSession(oldBob, new UserSession("id-1", "rt", "cid", "uri", "scope"));
        registry.addUserApiToken(oldBob, "token", "scope");

        assertEquals(1, ((AuthenticatedUser) newBob).getSessions().size());
        assertEquals(1, ((AuthenticatedUser) newBob).getApiTokens().size());
        assertEquals(0, ((AuthenticatedUser) oldBob).getSessions().size());
        assertEquals(0, ((AuthenticatedUser) oldBob).getApiTokens().size());
    }

    @Test
    public void refreshIsRecordedForCurrentSessionsOnly() throws Exception {
        User bob = registry.register("bob", "secret", Set.of(Role.USER));
        Instant now = Instant.now();
        UserSession session = new UserSession("id-1", "rt", "cid", "uri", "scope");
        session.setLastRefreshTime(Date.from(now.minus(Duration.ofDays(1))));
        UserSession expired = new UserSession("id-2", "rt2", "cid", "uri", "scope");
        expired.setLastRefreshTime(Date.from(now.minus(UserSession.MAX_IDLE_TIME).minus(Duration.ofDays(1))));
        registry.addUserSession(bob, session);
        registry.addUserSession(bob, expired);

        assertTrue(registry.refreshUserSession(bob, session));
        assertTrue(session.getLastRefreshTime().toInstant().isAfter(now.minus(Duration.ofMinutes(1))));
        assertFalse(registry.refreshUserSession(bob, expired));

        // sessions are found by their ID, so a copy works as well
        registry.removeUserSession(bob, new UserSession("id-1", "rt", "cid", "uri", "scope"));
        assertFalse(registry.refreshUserSession(bob, session));
    }

    /**
     * Other threads read the sessions and API tokens without the lock, for example to check an access token.
     */
    @Test
    public void listsThatOthersReadAreNotChangedInPlace() throws Exception {
        User bob = registry.register("bob", "secret", Set.of(Role.USER));
        registry.addUserSession(bob, new UserSession("id-1", "rt1", "cid", "uri", "scope"));
        registry.addUserApiToken(bob, "first", "scope");
        List<UserSession> sessions = ((AuthenticatedUser) bob).getSessions();
        List<UserApiToken> apiTokens = ((AuthenticatedUser) bob).getApiTokens();
        Iterator<UserSession> readingSessions = sessions.iterator();
        Iterator<UserApiToken> readingApiTokens = apiTokens.iterator();

        registry.addUserSession(bob, new UserSession("id-2", "rt2", "cid", "uri", "scope"));
        registry.removeUserSession(bob, new UserSession("id-1", "rt1", "cid", "uri", "scope"));
        registry.addUserApiToken(bob, "second", "scope");

        assertEquals("id-1", readingSessions.next().getSessionId());
        assertFalse(readingSessions.hasNext());
        assertEquals("first", readingApiTokens.next().getName());
        assertFalse(readingApiTokens.hasNext());
        assertEquals(List.of("id-2"),
                ((AuthenticatedUser) bob).getSessions().stream().map(UserSession::getSessionId).toList());
        assertEquals(List.of("first", "second"),
                ((AuthenticatedUser) bob).getApiTokens().stream().map(UserApiToken::getName).toList());
    }

    /**
     * A change puts the lists into the record before it changes them, so a thread may be going through them meanwhile.
     */
    @Test
    public void listsThatOthersReadCanBeGoneThroughWhileTheyChange() throws Exception {
        User bob = registry.register("bob", "secret", Set.of(Role.USER));
        registry.addUserSession(bob, new UserSession("id-1", "rt1", "cid", "uri", "scope"));
        registry.addUserApiToken(bob, "first", "scope");
        List<UserSession> sessions = ((AuthenticatedUser) bob).getSessions();
        List<UserApiToken> apiTokens = ((AuthenticatedUser) bob).getApiTokens();
        Iterator<UserSession> readingSessions = sessions.iterator();
        Iterator<UserApiToken> readingApiTokens = apiTokens.iterator();

        sessions.add(new UserSession("id-2", "rt2", "cid", "uri", "scope"));
        apiTokens.clear();

        assertEquals("id-1", readingSessions.next().getSessionId());
        assertEquals("first", readingApiTokens.next().getName());
    }

    @Test
    public void passwordIsChangedWithTheCurrentPasswordOnly() throws Exception {
        User bob = registry.register("bob", "old secret", Set.of(Role.USER));

        assertThrows(AuthenticationException.class, () -> registry.changePassword(bob, "wrong", "new secret"));
        assertAccepted("bob", "old secret");

        registry.changePassword(bob, "old secret", "new secret");
        assertAccepted("bob", "new secret");
        assertRefused("bob", "old secret");
    }

    /**
     * Someone who knows the old password must not be able to undo an administrator's password change that happens
     * while the old password is being checked.
     */
    @Test
    public void passwordChangedWhileTheOldOneIsCheckedIsNotUndone() throws Exception {
        AtomicBoolean changeDuringCheck = new AtomicBoolean();
        UserRegistryImpl registry = start(new UserRegistryImpl(mock(BundleContext.class), Map.of(), storageService) {
            @Override
            Optional<String> hash(String password, String salt, int iterations) {
                if ("old secret".equals(password) && changeDuringCheck.getAndSet(false)) {
                    changePassword(Objects.requireNonNull(get("bob")), "administrator's secret");
                }
                return super.hash(password, salt, iterations);
            }
        });
        User bob = registry.register("bob", "old secret", Set.of(Role.USER));
        changeDuringCheck.set(true);

        assertThrows(AuthenticationException.class, () -> registry.changePassword(bob, "old secret", "old secret"));

        assertFalse(changeDuringCheck.get());
        assertDoesNotThrow(
                () -> registry.authenticate(new UsernamePasswordCredentials("bob", "administrator's secret")));
        assertThrows(AuthenticationException.class,
                () -> registry.authenticate(new UsernamePasswordCredentials("bob", "old secret")));
    }

    /**
     * Someone who signed in with the old password must not get an API token after the password was changed, nor
     * after the user was removed and added again.
     */
    @Test
    public void apiTokenIsOnlyAddedWhileTheCheckedPasswordIsCurrent() throws Exception {
        User bob = registry.register("bob", "old secret", Set.of(Role.USER));
        String checkedPasswordHash = ((ManagedUser) bob).getPasswordHash();
        assertNotNull(registry.addUserApiToken(bob, "first", "scope", checkedPasswordHash));

        registry.changePassword(bob, "administrator's secret");
        assertThrows(AuthenticationException.class,
                () -> registry.addUserApiToken(bob, "second", "scope", checkedPasswordHash));

        String newHash = ((ManagedUser) bob).getPasswordHash();
        registry.remove("bob");
        User newBob = registry.register("bob", "administrator's secret", Set.of(Role.USER));
        assertThrows(AuthenticationException.class, () -> registry.addUserApiToken(newBob, "third", "scope", newHash));

        assertEquals(List.of("first"),
                ((AuthenticatedUser) bob).getApiTokens().stream().map(UserApiToken::getName).toList());
        assertTrue(((AuthenticatedUser) newBob).getApiTokens().isEmpty());
    }

    @Test
    public void passwordChangeEndsAllSessionsButKeepsApiTokens() throws Exception {
        User bob = registry.register("bob", "old secret", Set.of(Role.USER));
        UserSession first = new UserSession("id-1", "rt1", "cid", "uri", "scope");
        UserSession second = new UserSession("id-2", "rt2", "cid", "uri", "scope");
        registry.addUserSession(bob, first);
        String apiToken = registry.addUserApiToken(bob, "token", "scope");

        registry.changePassword(bob, "old secret", "new secret");
        assertFalse(registry.refreshUserSession(bob, first));

        registry.addUserSession(bob, second);
        registry.changePassword(bob, "administrator's secret");
        assertFalse(registry.refreshUserSession(bob, second));

        assertTrue(((AuthenticatedUser) bob).getSessions().isEmpty());
        assertDoesNotThrow(() -> registry.authenticate(new UserApiTokenCredentials(apiToken)));
    }

    @Test
    public void passwordOfARemovedUserIsNotChanged() throws Exception {
        User bob = registry.register("bob", "old secret", Set.of(Role.USER));
        registry.remove("bob");

        assertThrows(AuthenticationException.class, () -> registry.changePassword(bob, "old secret", "new secret"));
        assertNull(users.get("bob"));
    }

    private void assertAccepted(String username, String password) {
        assertDoesNotThrow(() -> registry.authenticate(new UsernamePasswordCredentials(username, password)));
    }

    private void assertRefused(String username, String password) {
        assertThrows(AuthenticationException.class,
                () -> registry.authenticate(new UsernamePasswordCredentials(username, password)));
    }

    @Test
    public void authorizationCodeIsExchangedOnce() throws Exception {
        User bob = registry.register("bob", "secret", Set.of(Role.USER));
        assertTrue(registry.setPendingToken(bob, pendingToken("code"), passwordHash(bob)));

        assertTrue(registry.exchangePendingToken(bob, "code", new UserSession("id-1", "rt1", "cid", "uri", "scope")));
        assertFalse(registry.exchangePendingToken(bob, "code", new UserSession("id-2", "rt2", "cid", "uri", "scope")));

        assertNull(((AuthenticatedUser) bob).getPendingToken());
        assertEquals(List.of("id-1"), sessionIds(bob));
    }

    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void authorizationCodeSentTwiceAtOnceGivesOneSession() throws Exception {
        User bob = registry.register("bob", "secret", Set.of(Role.USER));
        assertTrue(registry.setPendingToken(bob, pendingToken("code"), passwordHash(bob)));
        List<Boolean> exchanged = new CopyOnWriteArrayList<>();

        runDuringWrite(
                () -> exchanged
                        .add(registry.exchangePendingToken(bob, "code", new UserSession("id-1", "rt1", "c", "u", "s"))),
                () -> exchanged.add(
                        registry.exchangePendingToken(bob, "code", new UserSession("id-2", "rt2", "c", "u", "s"))));

        assertEquals(List.of(true, false), exchanged.stream().sorted(Comparator.reverseOrder()).toList());
        assertEquals(1, ((AuthenticatedUser) bob).getSessions().size());
    }

    @Test
    public void expiredOrReplacedAuthorizationCodeIsNotExchanged() throws Exception {
        User bob = registry.register("bob", "secret", Set.of(Role.USER));
        UserSession session = new UserSession("id-1", "rt1", "cid", "uri", "scope");

        assertTrue(registry.setPendingToken(bob,
                createdAt(pendingToken("old"), Instant.now().minus(PendingToken.LIFETIME)), passwordHash(bob)));
        assertFalse(registry.exchangePendingToken(bob, "old", session));

        assertTrue(registry.setPendingToken(bob, pendingToken("first"), passwordHash(bob)));
        assertTrue(registry.setPendingToken(bob, pendingToken("second"), passwordHash(bob)));
        assertFalse(registry.exchangePendingToken(bob, "first", session));
        assertFalse(registry.exchangePendingToken(bob, "unknown", session));

        assertTrue(sessionIds(bob).isEmpty());
        assertTrue(registry.exchangePendingToken(bob, "second", session));
    }

    /**
     * Withdrawing access also cancels a code that was handed out but not exchanged, for example by a site that kept it.
     */
    @Test
    public void clearingSessionsOrChangingThePasswordCancelsTheAuthorizationCode() throws Exception {
        User bob = registry.register("bob", "secret", Set.of(Role.USER));
        UserSession session = new UserSession("id-1", "rt1", "cid", "uri", "scope");

        assertTrue(registry.setPendingToken(bob, pendingToken("code"), passwordHash(bob)));
        registry.clearSessions(bob);
        assertFalse(registry.exchangePendingToken(bob, "code", session));

        assertTrue(registry.setPendingToken(bob, pendingToken("code"), passwordHash(bob)));
        registry.changePassword(bob, "secret", "new secret");
        assertFalse(registry.exchangePendingToken(bob, "code", session));

        assertTrue(registry.setPendingToken(bob, pendingToken("code"), passwordHash(bob)));
        registry.changePassword(bob, "administrator's secret");
        assertFalse(registry.exchangePendingToken(bob, "code", session));
    }

    /**
     * Signing out of one session, or dropping an expired one, must not end a sign-in that another device is doing.
     */
    @Test
    public void signingOutOfOneSessionKeepsAPendingCode() throws Exception {
        User bob = registry.register("bob", "secret", Set.of(Role.USER));
        UserSession session = new UserSession("id-1", "rt1", "cid", "uri", "scope");
        registry.addUserSession(bob, session);
        assertTrue(registry.setPendingToken(bob, pendingToken("code"), passwordHash(bob)));

        registry.removeUserSession(bob, session);

        assertTrue(registry.exchangePendingToken(bob, "code", new UserSession("id-2", "rt2", "cid", "uri", "scope")));
    }

    /**
     * Someone who signed in with the old password must not get a code after the password was changed, nor after the
     * user was removed and added again.
     */
    @Test
    public void codeIsOnlySetWhileTheCheckedPasswordIsCurrent() throws Exception {
        User bob = registry.register("bob", "old secret", Set.of(Role.USER));
        String checkedPasswordHash = passwordHash(bob);

        registry.changePassword(bob, "administrator's secret");
        assertFalse(registry.setPendingToken(bob, pendingToken("old"), checkedPasswordHash));

        String newHash = passwordHash(bob);
        registry.remove("bob");
        User newBob = registry.register("bob", "administrator's secret", Set.of(Role.USER));
        assertFalse(registry.setPendingToken(newBob, pendingToken("re-added"), newHash));

        assertNull(((AuthenticatedUser) newBob).getPendingToken());
        assertTrue(registry.setPendingToken(newBob, pendingToken("current"), passwordHash(newBob)));
        assertTrue(registry.exchangePendingToken(newBob, "current", new UserSession("id", "rt", "c", "u", "s")));
    }

    private static String passwordHash(User user) {
        return ((ManagedUser) user).getPasswordHash();
    }

    private static PendingToken pendingToken(String code) {
        return new PendingToken(code, "cid", "uri", "scope", "challenge", "S256");
    }

    private static PendingToken createdAt(PendingToken pendingToken, Instant createdTime) {
        Gson gson = new GsonBuilder().registerTypeAdapter(Instant.class, new InstantTypeAdapter()).create();
        JsonObject json = gson.toJsonTree(pendingToken).getAsJsonObject();
        json.addProperty("createdTime", createdTime.toString());
        return Objects.requireNonNull(gson.fromJson(json, PendingToken.class));
    }

    private static List<String> sessionIds(User user) {
        return ((AuthenticatedUser) user).getSessions().stream().map(UserSession::getSessionId).toList();
    }

    @Test
    public void changesOfARemovedUserAreNotStored() throws Exception {
        User bob = registry.register("bob", "secret", Set.of(Role.USER));
        UserSession session = new UserSession("id-1", "rt", "cid", "uri", "scope");
        registry.addUserSession(bob, session);
        registry.remove("bob");

        assertNull(registry.update(bob));
        assertFalse(registry.refreshUserSession(bob, session));
        assertThrows(IllegalArgumentException.class,
                () -> registry.addUserSession(bob, new UserSession("id-2", "rt2", "cid", "uri", "scope")));
        assertThrows(IllegalArgumentException.class, () -> registry.addUserApiToken(bob, "token", "scope"));
        assertThrows(IllegalArgumentException.class, () -> registry.changePassword(bob, "new secret"));
        registry.clearSessions(bob);

        assertNull(users.get("bob"));
        assertNull(registry.get("bob"));
    }

    /**
     * A registration of a name that runs while another registration of it is being written must be refused, so the
     * stored record stays the one the registry holds.
     */
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void secondRegistrationOfTheSameNameIsRefused() throws Exception {
        AtomicBoolean refused = new AtomicBoolean();

        runDuringWrite(() -> registry.register("bob", "first secret", Set.of(Role.USER)), () -> {
            try {
                registry.register("bob", "second secret", Set.of(Role.ADMIN));
            } catch (IllegalArgumentException e) {
                refused.set(true);
            }
        });

        assertTrue(refused.get());
        User bob = registry.get("bob");
        assertNotNull(bob);
        assertSame(bob, users.get("bob"));
        assertEquals(Set.of(Role.USER), bob.getRoles());
        assertDoesNotThrow(() -> registry.authenticate(new UsernamePasswordCredentials("bob", "first secret")));
        assertThrows(AuthenticationException.class,
                () -> registry.authenticate(new UsernamePasswordCredentials("bob", "second secret")));
    }

    /**
     * Listeners, for example the one removing a user's conversations, are told about removals and changes.
     */
    @Test
    @SuppressWarnings("unchecked")
    public void removalsAndChangesAreReportedToListeners() throws Exception {
        RegistryChangeListener<User> listener = mock(RegistryChangeListener.class);
        registry.addRegistryChangeListener(listener);
        User bob = registry.register("bob", "secret", Set.of(Role.USER));

        registry.addUserSession(bob, new UserSession("id-1", "rt", "cid", "uri", "scope"));
        registry.remove("bob");

        verify(listener).added(bob);
        verify(listener).updated(any(), same(bob));
        verify(listener).removed(bob);
    }

    /**
     * Starts a change that pauses while it writes the user's record, runs a second change meanwhile, and lets the first
     * one finish once the second one has finished or waits for it.
     */
    private void runDuringWrite(Runnable change, Runnable otherChange) throws Exception {
        FutureTask<@Nullable Void> writer = new FutureTask<>(change, null);
        Thread writerThread = new Thread(writer, "writer");
        writerThread.setDaemon(true);
        users.pausePutsOf(writerThread);
        writerThread.start();
        assertTrue(users.paused.await(10, TimeUnit.SECONDS));

        FutureTask<@Nullable Void> other = new FutureTask<>(otherChange, null);
        Thread otherThread = new Thread(other, "other change");
        otherThread.setDaemon(true);
        otherThread.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!other.isDone() && otherThread.getState() != Thread.State.BLOCKED) {
            assertTrue(System.nanoTime() < deadline, "the other change neither finished nor waited");
            Thread.sleep(5);
        }

        users.resume.countDown();
        writer.get(10, TimeUnit.SECONDS);
        other.get(10, TimeUnit.SECONDS);
    }

    /**
     * Storage kept in memory, which can pause the writes of one thread.
     */
    private static class UserStorage implements Storage<Object> {
        private final Map<String, Object> map = new ConcurrentHashMap<>();
        private final CountDownLatch paused = new CountDownLatch(1);
        private final CountDownLatch resume = new CountDownLatch(1);
        private volatile @Nullable Thread pausedThread;

        void pausePutsOf(Thread thread) {
            pausedThread = thread;
        }

        @Override
        @SuppressWarnings("PMD.CompareObjectsWithEquals")
        public @Nullable Object put(String key, @Nullable Object value) {
            if (Thread.currentThread() == pausedThread) {
                paused.countDown();
                try {
                    assertTrue(resume.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }
            return value == null ? map.remove(key) : map.put(key, value);
        }

        @Override
        public @Nullable Object remove(String key) {
            return map.remove(key);
        }

        @Override
        public boolean containsKey(String key) {
            return map.containsKey(key);
        }

        @Override
        public @Nullable Object get(String key) {
            return map.get(key);
        }

        @Override
        public Collection<String> getKeys() {
            return map.keySet();
        }

        @Override
        public Collection<@Nullable Object> getValues() {
            return new ArrayList<>(map.values());
        }
    }
}
