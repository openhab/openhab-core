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
package org.openhab.core.auth;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.io.json.InstantTypeAdapter;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

/**
 * Tests the expiry of the {@link PendingToken} and how it is stored.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class PendingTokenTest {

    // the user store's JSON storage writes an Instant with this adapter
    private final Gson gson = new GsonBuilder().registerTypeAdapter(Instant.class, new InstantTypeAdapter()).create();

    @Test
    public void authorizationCodeExpiresAfterItsLifetime() {
        PendingToken pendingToken = new PendingToken("code", "cid", "uri", "scope", "challenge", "S256");
        Instant createdTime = Objects.requireNonNull(pendingToken.getCreatedTime());

        assertFalse(createdTime.isAfter(Instant.now()));
        assertFalse(pendingToken.isExpired(createdTime));
        assertFalse(pendingToken.isExpired(createdTime.plus(Duration.ofMinutes(5)).minusMillis(1)));
        assertTrue(pendingToken.isExpired(createdTime.plus(Duration.ofMinutes(5))));
    }

    /**
     * A clock that was behind when the code was stored, or was set back since, must not make the code last longer.
     */
    @Test
    public void authorizationCodeCreatedAfterNowHasExpired() {
        PendingToken pendingToken = new PendingToken("code", "cid", "uri", "scope", "challenge", "S256");
        Instant createdTime = Objects.requireNonNull(pendingToken.getCreatedTime());

        assertTrue(pendingToken.isExpired(createdTime.minusMillis(1)));
        assertTrue(pendingToken.isExpired(createdTime.minus(Duration.ofHours(1))));
    }

    @Test
    public void storedAuthorizationCodeKeepsItsCreationTime() {
        PendingToken pendingToken = new PendingToken("code", "cid", "uri", "scope", "challenge", "S256");

        String json = gson.toJson(pendingToken);
        PendingToken stored = Objects.requireNonNull(gson.fromJson(json, PendingToken.class));

        assertTrue(json.contains("\"createdTime\":\"" + pendingToken.getCreatedTime() + "\""));
        assertEquals(pendingToken.getCreatedTime(), stored.getCreatedTime());
        assertEquals("code", stored.getAuthorizationCode());
    }

    /**
     * Earlier versions stored pending tokens without a creation time, so their age is unknown.
     */
    @Test
    public void authorizationCodeStoredByAnEarlierVersionHasExpired() {
        String json = """
                {"authorizationCode":"code","clientId":"cid","redirectUri":"uri","scope":"scope",\
                "codeChallenge":"challenge","codeChallengeMethod":"S256"}""";

        PendingToken stored = Objects.requireNonNull(gson.fromJson(json, PendingToken.class));

        assertNull(stored.getCreatedTime());
        assertTrue(stored.isExpired(Instant.now()));
        assertEquals("code", stored.getAuthorizationCode());
    }
}
