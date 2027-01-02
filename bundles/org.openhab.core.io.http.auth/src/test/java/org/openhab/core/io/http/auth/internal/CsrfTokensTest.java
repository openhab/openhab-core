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

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests {@link CsrfTokens}.
 *
 * @author Kai Kreuzer - Initial contribution
 */
@NonNullByDefault
public class CsrfTokensTest {

    private static final Instant START = Instant.parse("2027-01-01T12:00:00Z");

    private final Clock clock = mock(Clock.class);
    private final CsrfTokens tokens = new CsrfTokens(clock);

    @BeforeEach
    public void setUp() {
        setTime(START);
    }

    @Test
    public void createdTokenCanBeUsedOnce() {
        String token = tokens.create();

        assertTrue(tokens.isValid(token));
        assertTrue(tokens.isValid(token), "checking a token must not use it up");
        assertTrue(tokens.use(token));
        assertFalse(tokens.isValid(token));
        assertFalse(tokens.use(token));
    }

    @Test
    public void tokenExpiresWithoutAnotherRequest() {
        String token = tokens.create();

        setTime(START.plus(CsrfTokens.LIFETIME));
        assertTrue(tokens.isValid(token));

        setTime(START.plus(CsrfTokens.LIFETIME).plusMillis(1));
        assertFalse(tokens.isValid(token));
        assertFalse(tokens.use(token));
    }

    @Test
    public void tokenFromTheFutureIsRefused() {
        String token = tokens.create();

        setTime(START.minus(Duration.ofMinutes(1)));

        assertFalse(tokens.isValid(token));
        assertFalse(tokens.use(token));
    }

    @Test
    public void tokenOfAnotherInstanceIsRefused() {
        assertFalse(tokens.use(new CsrfTokens(clock).create()));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = { "", "csrf", "0123456789abcdef0123456789abcdef", "%%%", "ä" })
    public void otherTextIsRefused(@Nullable String text) {
        assertFalse(tokens.isValid(text));
        assertFalse(tokens.use(text));
    }

    @Test
    public void changedTokenIsRefused() {
        String token = tokens.create();

        for (int i = 0; i < token.length() - 1; i++) {
            char changed = token.charAt(i) == 'A' ? 'B' : 'A';
            assertFalse(tokens.use(token.substring(0, i) + changed + token.substring(i + 1)), "position " + i);
        }
        assertFalse(tokens.use(token.substring(0, token.length() - 1) + "%"));
        assertFalse(tokens.use(token + "A"));
        assertFalse(tokens.use(token.substring(1)));
        assertTrue(tokens.use(token));
    }

    /**
     * The last character of the text has bits that are not part of the token, so other characters can stand for the
     * same token. They must not make a used token usable again.
     */
    @Test
    public void otherTextForAUsedTokenIsRefused() {
        String token = tokens.create();
        assertTrue(tokens.use(token));

        String start = token.substring(0, token.length() - 1);
        for (char c : "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray()) {
            assertFalse(tokens.use(start + c), "last character " + c);
        }
    }

    /**
     * Requesting a page any number of times must not make the tokens of others unusable.
     */
    @Test
    public void unusedTokensAreNotPushedOut() {
        String token = tokens.create();

        for (int i = 0; i < 10 * CsrfTokens.MAX_USED_TOKENS; i++) {
            tokens.create();
        }
        for (int i = 0; i < 2 * CsrfTokens.MAX_USED_TOKENS; i++) {
            assertTrue(tokens.use(tokens.create()));
        }

        assertTrue(tokens.use(token));
        assertFalse(tokens.use(token));
    }

    @Test
    public void tokenSentSeveralTimesAtOnceIsAcceptedOnce() throws Exception {
        String token = tokens.create();
        int count = 8;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(count);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                Callable<Boolean> use = () -> {
                    start.await();
                    return tokens.use(token);
                };
                results.add(executor.submit(use));
            }
            start.countDown();

            int accepted = 0;
            for (Future<Boolean> result : results) {
                if (result.get(10, TimeUnit.SECONDS)) {
                    accepted++;
                }
            }
            assertEquals(1, accepted);
        } finally {
            executor.shutdownNow();
        }
    }

    private void setTime(Instant time) {
        when(clock.instant()).thenReturn(time);
        when(clock.millis()).thenReturn(time.toEpochMilli());
    }
}
