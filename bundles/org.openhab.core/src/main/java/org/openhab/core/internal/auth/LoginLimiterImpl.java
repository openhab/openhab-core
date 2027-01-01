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

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.auth.AuthenticationException;
import org.openhab.core.auth.LoginLimiter;
import org.openhab.core.auth.ManagedUser;
import org.openhab.core.auth.User;
import org.openhab.core.auth.UserRegistry;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The {@link LoginLimiter} shared by the login pages and Basic authentication.
 *
 * A client is identified by its address, or by the /64 network of an IPv6 address, as a client can usually send from
 * any address in that network. X-Forwarded-For is not used, since any client can send it. Behind a reverse proxy, all
 * clients have the proxy's address, so failures for a user name through the proxy delay that user's logins through the
 * proxy, for at most {@link #MAX_BACKOFF} after the last one.
 *
 * Failures are counted per client and user name, and not per user name alone, since anyone could then keep a user
 * from signing in anywhere. Names that are not those of a user share one count per client, so made-up names can't
 * fill the table and push out the counts of real users.
 *
 * A wrong password that already failed for a client and user name is refused at once, without a check and without
 * being counted, so a device that keeps sending an old password, for example after a password change, neither keeps
 * its user out nor keeps the server busy. Only an HMAC of a failed password, with a key made at start, is kept, for
 * the last few different ones. The HMAC also covers the user name and the stored password hash, so once the password
 * was changed, a password that failed before is checked again.
 *
 * Only one check per client and user name runs at a time. Attempts sent at once wait for it, so after a failure they
 * are refused like attempts sent one after another.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
@Component(service = LoginLimiter.class)
public class LoginLimiterImpl implements LoginLimiter {

    // The wait after a failure grows by one second per consecutive failure up to this.
    static final Duration MAX_BACKOFF = Duration.ofMinutes(5);
    // Failures are remembered this long after the last one, so the wait keeps growing for a client that keeps guessing.
    static final Duration FAILURE_RETENTION = Duration.ofDays(1);
    // The number of clients and user names whose failures are remembered.
    static final int MAX_TRACKED = 1000;
    // How many different wrong passwords are remembered per client and user name.
    static final int MAX_FAILED_PASSWORDS = 5;
    // How long an attempt waits for a check of the same client and user name that is still running.
    static final Duration MAX_WAIT = Duration.ofSeconds(30);

    private static final Pattern IPV6_ADDRESS = Pattern.compile("\\[?[0-9a-fA-F]*:[0-9a-fA-F:.]*(%[\\w.-]+)?]?");

    private final Logger logger = LoggerFactory.getLogger(LoginLimiterImpl.class);

    private final UserRegistry userRegistry;
    private final Clock clock;
    private final SecretKeySpec fingerprintKey = new SecretKeySpec(randomBytes(32), "HmacSHA256");
    private final Duration maxWait;
    // guarded by this
    private final Map<Key, Attempts> tracked = new HashMap<>();

    @Activate
    public LoginLimiterImpl(@Reference UserRegistry userRegistry) {
        this(userRegistry, Clock.systemUTC(), MAX_WAIT);
    }

    LoginLimiterImpl(UserRegistry userRegistry, Clock clock, Duration maxWait) {
        this.userRegistry = userRegistry;
        this.clock = clock;
        this.maxWait = maxWait;
    }

    private enum Outcome {
        PASSED,
        FAILED,
        ERROR
    }

    @Override
    public <T> T check(String clientAddress, String username, String password, PasswordCheck<T> check)
            throws AuthenticationException {
        User user = userRegistry.get(username);
        Key key = new Key(client(clientAddress), user != null ? username : "");
        String fingerprint = fingerprint(user, username, password);
        Attempts attempts = startCheck(key, fingerprint);
        Outcome outcome = Outcome.ERROR;
        try {
            T result = check.run();
            outcome = Outcome.PASSED;
            return result;
        } catch (AuthenticationException e) {
            outcome = Outcome.FAILED;
            throw e;
        } finally {
            endCheck(key, attempts, outcome, fingerprint);
        }
    }

    private synchronized Attempts startCheck(Key key, String fingerprint) throws AuthenticationException {
        long deadline = System.nanoTime() + maxWait.toNanos();
        while (true) {
            Instant now = clock.instant();
            Attempts attempts = tracked.get(key);
            if (attempts == null) {
                makeRoom(now);
                attempts = new Attempts();
                tracked.put(key, attempts);
            } else if (attempts.isBackingOff(now)) {
                throw new AuthenticationException("Too many consecutive login attempts");
            } else if (attempts.isKnownWrongPassword(now, fingerprint)) {
                throw new AuthenticationException("The same wrong password was sent again");
            }
            if (!attempts.checking) {
                attempts.checking = true;
                return attempts;
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new AuthenticationException("Another login attempt is still being checked");
            }
            try {
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AuthenticationException("Interrupted while waiting for another login attempt");
            }
        }
    }

    private synchronized void endCheck(Key key, Attempts attempts, Outcome outcome, String fingerprint) {
        attempts.checking = false;
        if (outcome == Outcome.FAILED) {
            attempts.addFailure(clock.instant(), fingerprint);
        } else if (outcome == Outcome.PASSED || attempts.count == 0) {
            tracked.remove(key, attempts);
        }
        notifyAll();
    }

    private void makeRoom(Instant now) {
        if (tracked.size() < MAX_TRACKED) {
            return;
        }
        tracked.values().removeIf(attempts -> !attempts.checking && attempts.isForgotten(now));
        if (tracked.size() >= MAX_TRACKED) {
            tracked.entrySet().stream().filter(entry -> !entry.getValue().checking)
                    .min(Comparator.comparing(entry -> entry.getValue().lastFailure)).ifPresent(oldest -> {
                        logger.debug("Forgetting the failed logins of {} to make room", oldest.getKey());
                        tracked.remove(oldest.getKey());
                    });
        }
    }

    /**
     * Returns a keyed fingerprint of a password sent for a user, which can be compared with earlier ones but tells
     * nothing about the password. It changes when the user's stored password hash changes.
     */
    String fingerprint(@Nullable User user, String username, String password) {
        String passwordHash = user instanceof ManagedUser managedUser ? managedUser.getPasswordHash() : "";
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(fingerprintKey);
            for (String part : List.of(passwordHash, username, password)) {
                byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
                // The length first, so that different parts can't give the same input.
                mac.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
                mac.update(bytes);
            }
            return Base64.getEncoder().encodeToString(mac.doFinal());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is not available", e);
        }
    }

    private static byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        new SecureRandom().nextBytes(bytes);
        return bytes;
    }

    /**
     * Returns what identifies a client: its IPv4 address, or the /64 network of its IPv6 address.
     */
    static String client(String address) {
        if (!IPV6_ADDRESS.matcher(address).matches()) {
            return address;
        }
        try {
            InetAddress inetAddress = InetAddress.getByName(address);
            if (inetAddress instanceof Inet6Address) {
                byte[] bytes = inetAddress.getAddress();
                return HexFormat.of().formatHex(bytes, 0, 8) + "::/64";
            }
            return inetAddress.getHostAddress();
        } catch (UnknownHostException e) {
            return address;
        }
    }

    synchronized int trackedCount() {
        return tracked.size();
    }

    private record Key(String client, String username) {
    }

    private static class Attempts {
        private int count;
        private Instant lastFailure = Instant.MIN;
        private boolean checking;
        private final Deque<String> failedPasswords = new ArrayDeque<>();

        void addFailure(Instant now, String failedPassword) {
            if (isForgotten(now)) {
                count = 0;
                failedPasswords.clear();
            }
            count = (int) Math.min(count + 1L, MAX_BACKOFF.toSeconds());
            lastFailure = now;
            failedPasswords.addLast(failedPassword);
            if (failedPasswords.size() > MAX_FAILED_PASSWORDS) {
                failedPasswords.removeFirst();
            }
        }

        boolean isBackingOff(Instant now) {
            // After the clock was set back, the last failure must not seem to lie in the future.
            lastFailure = lastFailure.isAfter(now) ? now : lastFailure;
            return now.isBefore(lastFailure.plusSeconds(count));
        }

        boolean isKnownWrongPassword(Instant now, String fingerprint) {
            return !isForgotten(now) && failedPasswords.contains(fingerprint);
        }

        boolean isForgotten(Instant now) {
            return !now.isBefore(lastFailure.plus(FAILURE_RETENTION));
        }
    }
}
