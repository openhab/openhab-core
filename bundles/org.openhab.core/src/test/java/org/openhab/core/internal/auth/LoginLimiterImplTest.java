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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.openhab.core.auth.AuthenticationException;
import org.openhab.core.auth.ManagedUser;
import org.openhab.core.auth.User;
import org.openhab.core.auth.UserRegistry;

/**
 * Tests the {@link LoginLimiterImpl}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class LoginLimiterImplTest {

    private static final String CLIENT = "192.0.2.1";
    private static final String OTHER_CLIENT = "192.0.2.2";

    private final TestClock clock = new TestClock();
    private final UserRegistry userRegistry = mock(UserRegistry.class);
    private final AtomicInteger checks = new AtomicInteger();
    private final AtomicInteger guesses = new AtomicInteger();
    private final LoginLimiterImpl limiter = new LoginLimiterImpl(userRegistry, clock, LoginLimiterImpl.MAX_WAIT);

    @BeforeEach
    public void setUp() {
        when(userRegistry.get("alice")).thenReturn(new ManagedUser("alice", "salt", "hash"));
        when(userRegistry.get("bob")).thenReturn(new ManagedUser("bob", "salt", "hash"));
    }

    @Test
    public void failureDelaysTheNextCheckByOneSecond() {
        fail(CLIENT, "alice");

        assertRefused(CLIENT, "alice");
        clock.advance(Duration.ofMillis(999));
        assertRefused(CLIENT, "alice");
        clock.advance(Duration.ofMillis(1));
        assertPasses(CLIENT, "alice");
    }

    @Test
    public void waitGrowsByOneSecondPerFailureUpToTheMaximum() {
        long max = LoginLimiterImpl.MAX_BACKOFF.toSeconds();
        for (int failures = 1; failures <= max + 10; failures++) {
            fail(CLIENT, "alice");
            long wait = Math.min(failures, max);
            clock.advance(Duration.ofSeconds(wait - 1));
            assertRefused(CLIENT, "alice");
            clock.advance(Duration.ofSeconds(1));
        }
        assertPasses(CLIENT, "alice");
    }

    @Test
    public void refusedAttemptsDoNotCount() {
        fail(CLIENT, "alice");
        for (int i = 0; i < 3000; i++) {
            assertRefused(CLIENT, "alice");
        }

        clock.advance(Duration.ofSeconds(1));
        fail(CLIENT, "alice");
        clock.advance(Duration.ofSeconds(2));
        assertPasses(CLIENT, "alice");
    }

    @Test
    public void successClearsTheFailures() {
        for (int i = 0; i < 5; i++) {
            fail(CLIENT, "alice");
            clock.advance(Duration.ofMinutes(1));
        }
        assertPasses(CLIENT, "alice");

        fail(CLIENT, "alice");
        clock.advance(Duration.ofSeconds(1));
        assertPasses(CLIENT, "alice");
    }

    @Test
    public void otherClientsAreNotDelayed() {
        fail(CLIENT, "alice");

        assertPasses(OTHER_CLIENT, "alice");
    }

    @Test
    public void otherUsersOfTheSameClientAreNotDelayed() {
        fail(CLIENT, "alice");

        assertPasses(CLIENT, "bob");
        assertRefused(CLIENT, "alice");
    }

    @Test
    public void unknownUserNamesShareOneCountPerClient() {
        fail(CLIENT, "nobody");

        assertRefused(CLIENT, "somebody");
        assertPasses(CLIENT, "alice");
        assertPasses(OTHER_CLIENT, "somebody");
    }

    @Test
    public void checksFailingWithOtherErrorsAreNotCounted() {
        for (int i = 0; i < 3; i++) {
            assertThrows(IllegalStateException.class, () -> limiter.check(CLIENT, "alice", "secret", () -> {
                throw new IllegalStateException("provider not ready");
            }));
        }

        assertPasses(CLIENT, "alice");
    }

    @Test
    public void failuresAreForgottenADayAfterTheLast() {
        for (int i = 0; i < 10; i++) {
            fail(CLIENT, "alice");
            clock.advance(Duration.ofMinutes(1));
        }
        clock.advance(LoginLimiterImpl.FAILURE_RETENTION);

        fail(CLIENT, "alice");
        clock.advance(Duration.ofSeconds(1));
        assertPasses(CLIENT, "alice");
    }

    @Test
    public void numberOfTrackedClientsIsLimited() {
        fail(address(0), "alice");
        clock.advance(Duration.ofSeconds(1));
        fail(address(0), "alice");
        for (int i = 1; i <= LoginLimiterImpl.MAX_TRACKED; i++) {
            clock.advance(Duration.ofNanos(1000));
            fail(address(i), "alice");
        }

        assertEquals(LoginLimiterImpl.MAX_TRACKED, limiter.trackedCount());
        assertRefused(address(1), "alice");
        // the client whose last failure is oldest is forgotten first, even though it would still have to wait
        assertPasses(address(0), "alice");
    }

    @Test
    public void forgottenFailuresMakeRoomFirst() {
        for (int i = 0; i < LoginLimiterImpl.MAX_TRACKED; i++) {
            fail(address(i), "alice");
        }
        clock.advance(LoginLimiterImpl.FAILURE_RETENTION);
        fail(CLIENT, "alice");

        assertEquals(1, limiter.trackedCount());
    }

    /**
     * A device that keeps sending an old password, for example after a password change, must neither keep its user out
     * nor have that password checked again and again.
     */
    @Test
    public void wrongPasswordSentAgainIsRefusedWithoutACheck() {
        fail(CLIENT, "alice", "old password");
        clock.advance(Duration.ofSeconds(1));
        for (int i = 0; i < 100; i++) {
            assertRepeatRefused(CLIENT, "alice", "old password");
        }

        assertPasses(CLIENT, "alice");
    }

    @Test
    public void differentWrongPasswordsStillCount() {
        fail(CLIENT, "alice", "first guess");
        clock.advance(Duration.ofSeconds(1));
        assertRepeatRefused(CLIENT, "alice", "first guess");
        fail(CLIENT, "alice", "second guess");

        clock.advance(Duration.ofSeconds(1));
        assertRefused(CLIENT, "alice");
        clock.advance(Duration.ofSeconds(1));
        assertPasses(CLIENT, "alice");
    }

    @Test
    public void onlyTheLastFewWrongPasswordsAreRemembered() {
        fail(CLIENT, "alice", "guess 0");
        for (int i = 1; i <= LoginLimiterImpl.MAX_FAILED_PASSWORDS; i++) {
            clock.advance(Duration.ofSeconds(i));
            fail(CLIENT, "alice", "guess " + i);
        }
        clock.advance(Duration.ofSeconds(LoginLimiterImpl.MAX_FAILED_PASSWORDS + 1));

        fail(CLIENT, "alice", "guess 0");

        clock.advance(Duration.ofSeconds(LoginLimiterImpl.MAX_FAILED_PASSWORDS + 1));
        assertRefused(CLIENT, "alice");
        clock.advance(Duration.ofSeconds(1));
        assertPasses(CLIENT, "alice");
    }

    @Test
    public void rememberedPasswordsAreForgottenWithTheFailures() {
        fail(CLIENT, "alice", "first guess");
        clock.advance(Duration.ofSeconds(1));
        fail(CLIENT, "alice", "second guess");
        clock.advance(LoginLimiterImpl.FAILURE_RETENTION);

        fail(CLIENT, "alice", "first guess");
        clock.advance(Duration.ofSeconds(1));
        fail(CLIENT, "alice", "second guess");

        clock.advance(Duration.ofSeconds(1));
        assertRefused(CLIENT, "alice");
        clock.advance(Duration.ofSeconds(1));
        assertPasses(CLIENT, "alice");
    }

    @Test
    public void passwordThatFailedWorksOnceThePasswordWasChangedToIt() {
        fail(CLIENT, "alice", "secret");
        clock.advance(Duration.ofSeconds(1));
        assertRepeatRefused(CLIENT, "alice", "secret");

        when(userRegistry.get("alice")).thenReturn(new ManagedUser("alice", "salt", "new hash"));

        assertPasses(CLIENT, "alice");
    }

    /**
     * Names that are not those of a user share one count, but may still be users of another login service.
     */
    @Test
    public void passwordThatFailedForOneUnknownNameIsCheckedForAnother() {
        fail(CLIENT, "nobody", "guess");
        clock.advance(Duration.ofSeconds(1));

        fail(CLIENT, "somebody", "guess");
    }

    @Test
    public void fingerprintOfAPasswordTellsNothingAboutIt() throws Exception {
        User alice = new ManagedUser("alice", "salt", "hash");
        String fingerprint = limiter.fingerprint(alice, "alice", "secret");
        String sha256 = Base64.getEncoder()
                .encodeToString(MessageDigest.getInstance("SHA-256").digest("secret".getBytes(StandardCharsets.UTF_8)));

        assertEquals(fingerprint, limiter.fingerprint(alice, "alice", "secret"));
        assertNotEquals(fingerprint, limiter.fingerprint(alice, "alice", "other"));
        assertFalse(fingerprint.contains("secret"));
        assertNotEquals(sha256, fingerprint);
        assertNotEquals(fingerprint, new LoginLimiterImpl(userRegistry, clock, LoginLimiterImpl.MAX_WAIT)
                .fingerprint(alice, "alice", "secret"));
    }

    @Test
    public void clockSetBackDoesNotProlongTheWait() {
        fail(CLIENT, "alice");
        clock.advance(Duration.ofHours(-1));

        assertRefused(CLIENT, "alice");
        clock.advance(Duration.ofSeconds(1));
        assertPasses(CLIENT, "alice");
    }

    @Test
    public void addressesOfOneIpv6NetworkAreOneClient() {
        assertEquals(LoginLimiterImpl.client("2001:db8::1"), LoginLimiterImpl.client("2001:db8::ffff:2"));
        assertEquals(LoginLimiterImpl.client("2001:db8::1"), LoginLimiterImpl.client("[2001:db8:0:0:1:2:3:4]"));
        assertNotEquals(LoginLimiterImpl.client("2001:db8::1"), LoginLimiterImpl.client("2001:db8:0:1::1"));
        assertEquals("192.0.2.1", LoginLimiterImpl.client("::ffff:192.0.2.1"));
        assertEquals("192.0.2.1", LoginLimiterImpl.client("192.0.2.1"));
        assertEquals("not an address", LoginLimiterImpl.client("not an address"));

        fail("2001:db8::1", "alice");
        assertRefused("2001:db8::2", "alice");
        assertPasses("2001:db8:0:1::1", "alice");
    }

    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void attemptWaitsForTheRunningCheckAndIsRefusedWhenItFails() throws Exception {
        BlockedCheck first = BlockedCheck.start(limiter, CLIENT, "alice");
        AtomicBoolean secondRan = new AtomicBoolean();
        Started second = startThread(() -> limiter.check(CLIENT, "alice", "other guess", () -> {
            secondRan.set(true);
            return null;
        }));
        second.awaitWaiting();

        first.fail();

        ExecutionException e = assertThrows(ExecutionException.class, () -> second.task.get(10, TimeUnit.SECONDS));
        assertEquals("Too many consecutive login attempts",
                assertInstanceOf(AuthenticationException.class, e.getCause()).getMessage());
        assertFalse(secondRan.get());
    }

    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void attemptWaitsForTheRunningCheckAndRunsWhenItPasses() throws Exception {
        BlockedCheck first = BlockedCheck.start(limiter, CLIENT, "alice");
        Started second = startThread(() -> limiter.check(CLIENT, "alice", "secret",
                () -> first.finished.get() ? "ran after the first" : "ran too early"));
        second.awaitWaiting();

        first.pass();

        assertEquals("ran after the first", second.task.get(10, TimeUnit.SECONDS));
    }

    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void attemptsOfOtherClientsAndUsersDoNotWait() throws Exception {
        BlockedCheck first = BlockedCheck.start(limiter, CLIENT, "alice");

        assertPasses(OTHER_CLIENT, "alice");
        assertPasses(CLIENT, "bob");
        first.pass();
    }

    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void waitForTheRunningCheckIsLimited() throws Exception {
        LoginLimiterImpl limiter = new LoginLimiterImpl(userRegistry, clock, Duration.ofMillis(50));
        BlockedCheck first = BlockedCheck.start(limiter, CLIENT, "alice");

        AuthenticationException e = assertThrows(AuthenticationException.class,
                () -> limiter.check(CLIENT, "alice", "secret", () -> checks.incrementAndGet()));
        assertEquals("Another login attempt is still being checked", e.getMessage());
        assertEquals(0, checks.get());
        first.pass();
    }

    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void interruptedWaitIsRefused() throws Exception {
        BlockedCheck first = BlockedCheck.start(limiter, CLIENT, "alice");
        AtomicBoolean interruptKept = new AtomicBoolean();
        Started second = startThread(() -> {
            try {
                return limiter.check(CLIENT, "alice", "secret", () -> checks.incrementAndGet());
            } finally {
                interruptKept.set(Thread.currentThread().isInterrupted());
            }
        });
        second.awaitWaiting();

        second.thread.interrupt();

        ExecutionException e = assertThrows(ExecutionException.class, () -> second.task.get(10, TimeUnit.SECONDS));
        assertInstanceOf(AuthenticationException.class, e.getCause());
        assertTrue(interruptKept.get());
        assertEquals(0, checks.get());
        first.pass();
    }

    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void runningCheckIsNotForgottenToMakeRoom() throws Exception {
        BlockedCheck first = BlockedCheck.start(limiter, CLIENT, "alice");
        for (int i = 0; i < LoginLimiterImpl.MAX_TRACKED; i++) {
            fail(address(i), "alice");
        }
        AtomicBoolean secondRan = new AtomicBoolean();
        Started second = startThread(() -> limiter.check(CLIENT, "alice", "other guess", () -> {
            secondRan.set(true);
            return null;
        }));
        second.awaitWaiting();

        first.fail();

        assertThrows(ExecutionException.class, () -> second.task.get(10, TimeUnit.SECONDS));
        assertFalse(secondRan.get());
    }

    /**
     * Wrong passwords sent at once get one password check, like wrong passwords sent one after another.
     */
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void burstOfWrongPasswordsGetsOneCheck() throws Exception {
        int attempts = 40;
        CyclicBarrier barrier = new CyclicBarrier(attempts);
        List<Started> tasks = new ArrayList<>();
        for (int i = 0; i < attempts; i++) {
            String guess = "guess " + i;
            tasks.add(startThread(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return limiter.check(CLIENT, "alice", guess, () -> {
                    checks.incrementAndGet();
                    throw new AuthenticationException("Wrong password");
                });
            }));
        }
        for (Started task : tasks) {
            assertThrows(ExecutionException.class, () -> task.task.get(10, TimeUnit.SECONDS));
        }

        assertEquals(1, checks.get());
    }

    /**
     * A wrong password that already failed, sent many times at once, is refused at once: no check runs and no attempt
     * waits for another.
     */
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void burstOfOneWrongPasswordSentAgainGetsNoCheck() throws Exception {
        fail(CLIENT, "alice", "old password");
        clock.advance(Duration.ofSeconds(1));
        int before = checks.get();
        int attempts = 40;
        CyclicBarrier barrier = new CyclicBarrier(attempts);
        List<Started> tasks = new ArrayList<>();
        for (int i = 0; i < attempts; i++) {
            tasks.add(startThread(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return limiter.check(CLIENT, "alice", "old password", () -> {
                    checks.incrementAndGet();
                    throw new AuthenticationException("Wrong password");
                });
            }));
        }
        for (Started task : tasks) {
            ExecutionException e = assertThrows(ExecutionException.class, () -> task.task.get(10, TimeUnit.SECONDS));
            assertEquals("The same wrong password was sent again",
                    assertInstanceOf(AuthenticationException.class, e.getCause()).getMessage());
        }

        assertEquals(before, checks.get());
    }

    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void wrongPasswordSentAgainDoesNotWaitForTheRunningCheck() throws Exception {
        fail(CLIENT, "alice", "old password");
        clock.advance(Duration.ofSeconds(1));
        BlockedCheck running = BlockedCheck.start(limiter, CLIENT, "alice");

        Started repeat = startThread(
                () -> limiter.check(CLIENT, "alice", "old password", () -> checks.incrementAndGet()));

        ExecutionException e = assertThrows(ExecutionException.class, () -> repeat.task.get(10, TimeUnit.SECONDS));
        assertEquals("The same wrong password was sent again",
                assertInstanceOf(AuthenticationException.class, e.getCause()).getMessage());
        running.pass();
    }

    private interface Attempt {
        @Nullable
        Object run() throws Exception;
    }

    private static Started startThread(Attempt attempt) {
        FutureTask<@Nullable Object> task = new FutureTask<>(attempt::run);
        Thread thread = new Thread(task, "login attempt");
        thread.setDaemon(true);
        thread.start();
        return new Started(thread, task);
    }

    private record Started(Thread thread, FutureTask<@Nullable Object> task) {
        /**
         * Waits until the attempt waits for a running check.
         */
        void awaitWaiting() throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (thread.getState() != Thread.State.TIMED_WAITING) {
                if (task.isDone() || System.nanoTime() > deadline) {
                    throw new AssertionError("The attempt did not wait for the running check");
                }
                Thread.sleep(5);
            }
        }
    }

    /**
     * A failing or passing check that runs in its own thread until it is told how to end.
     */
    private static class BlockedCheck {
        private final CountDownLatch started = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicBoolean passes = new AtomicBoolean();
        private final AtomicBoolean finished = new AtomicBoolean();
        private @Nullable FutureTask<@Nullable Object> task;

        static BlockedCheck start(LoginLimiterImpl limiter, String client, String username) throws Exception {
            BlockedCheck check = new BlockedCheck();
            FutureTask<@Nullable Object> task = new FutureTask<>(
                    () -> limiter.check(client, username, "blocked", () -> {
                        check.started.countDown();
                        check.awaitRelease();
                        check.finished.set(true);
                        if (!check.passes.get()) {
                            throw new AuthenticationException("Wrong password");
                        }
                        return null;
                    }));
            check.task = task;
            Thread thread = new Thread(task, "running check");
            thread.setDaemon(true);
            thread.start();
            assertTrue(check.started.await(10, TimeUnit.SECONDS));
            return check;
        }

        private void awaitRelease() {
            try {
                assertTrue(release.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }

        void pass() throws Exception {
            passes.set(true);
            end();
        }

        void fail() throws Exception {
            end();
        }

        private void end() throws Exception {
            release.countDown();
            FutureTask<@Nullable Object> task = this.task;
            assertNotNull(task);
            try {
                task.get(10, TimeUnit.SECONDS);
            } catch (ExecutionException e) {
                assertInstanceOf(AuthenticationException.class, e.getCause());
            }
        }
    }

    private void fail(String client, String username) {
        fail(client, username, "wrong password " + guesses.incrementAndGet());
    }

    private void fail(String client, String username, String password) {
        int before = checks.get();
        assertThrows(AuthenticationException.class, () -> limiter.check(client, username, password, () -> {
            checks.incrementAndGet();
            throw new AuthenticationException("Wrong password");
        }));
        assertEquals(before + 1, checks.get(), "the failing check was not run");
    }

    private void assertRepeatRefused(String client, String username, String password) {
        int before = checks.get();
        AuthenticationException e = assertThrows(AuthenticationException.class,
                () -> limiter.check(client, username, password, () -> checks.incrementAndGet()));
        assertEquals("The same wrong password was sent again", e.getMessage());
        assertEquals(before, checks.get(), "a refused check was run");
    }

    private void assertRefused(String client, String username) {
        int before = checks.get();
        AuthenticationException e = assertThrows(AuthenticationException.class,
                () -> limiter.check(client, username, "secret", () -> checks.incrementAndGet()));
        assertEquals("Too many consecutive login attempts", e.getMessage());
        assertEquals(before, checks.get(), "a refused check was run");
    }

    private void assertPasses(String client, String username) {
        int before = checks.get();
        assertDoesNotThrow(() -> limiter.check(client, username, "secret", () -> checks.incrementAndGet()));
        assertEquals(before + 1, checks.get());
    }

    private static String address(int i) {
        return "10.0." + (i / 256) + "." + (i % 256);
    }

    private static class TestClock extends Clock {
        private volatile Instant now = Instant.parse("2026-12-01T00:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(@NonNullByDefault({}) ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
