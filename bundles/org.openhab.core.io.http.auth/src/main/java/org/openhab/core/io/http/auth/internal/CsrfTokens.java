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

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * The CSRF tokens of a page with a form.
 *
 * A token consists of its creation time, a random id and an HMAC of both, with a key made at start. It can be checked
 * without having been stored, so requesting the page costs no memory, however often it is done, and can't push out the
 * tokens of others.
 *
 * A token can be used once. Only the ids of the last {@link #MAX_USED_TOKENS} used tokens are kept. If more are used
 * before a token expires, that token could be used again, but no unused token is ever refused because of it.
 *
 * @author Kai Kreuzer - Initial contribution
 */
@NonNullByDefault
class CsrfTokens {

    /** The time a user has to fill in and send the form. */
    static final Duration LIFETIME = Duration.ofMinutes(10);

    static final int MAX_USED_TOKENS = 1000;

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final int CONTENT_LENGTH = 3 * Long.BYTES;
    private static final int HMAC_LENGTH = 32;
    // of the Base64 encoding without padding
    private static final int TOKEN_LENGTH = ((CONTENT_LENGTH + HMAC_LENGTH) * 4 + 2) / 3;

    private final Clock clock;
    private final SecretKeySpec key;
    // guarded by itself, oldest first
    private final LinkedHashSet<UUID> usedTokens = new LinkedHashSet<>();

    CsrfTokens() {
        this(Clock.systemUTC());
    }

    CsrfTokens(Clock clock) {
        this.clock = clock;
        byte[] keyBytes = new byte[HMAC_LENGTH];
        new SecureRandom().nextBytes(keyBytes);
        this.key = new SecretKeySpec(keyBytes, HMAC_ALGORITHM);
    }

    /**
     * Creates a token for a form.
     *
     * @return the token, which only contains characters that are safe in HTML and URLs
     */
    String create() {
        UUID id = UUID.randomUUID();
        byte[] content = ByteBuffer.allocate(CONTENT_LENGTH).putLong(clock.millis())
                .putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
        byte[] token = ByteBuffer.allocate(CONTENT_LENGTH + HMAC_LENGTH).put(content).put(hmac(content)).array();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(token);
    }

    /**
     * Checks a token without using it up.
     *
     * @param token the token sent with the form, or null if there was none
     * @return true if the token was created here, has not expired and was not used yet
     */
    boolean isValid(@Nullable String token) {
        UUID id = verify(token);
        if (id == null) {
            return false;
        }
        synchronized (usedTokens) {
            return !usedTokens.contains(id);
        }
    }

    /**
     * Checks a token and uses it up. If the same token is sent several times at once, only one of the calls succeeds.
     *
     * @param token the token sent with the form, or null if there was none
     * @return true if the token was created here, has not expired and was not used yet
     */
    boolean use(@Nullable String token) {
        UUID id = verify(token);
        if (id == null) {
            return false;
        }
        synchronized (usedTokens) {
            if (!usedTokens.add(id)) {
                return false;
            }
            if (usedTokens.size() > MAX_USED_TOKENS) {
                usedTokens.removeFirst();
            }
            return true;
        }
    }

    /**
     * Returns the id of a token that was created here and has not expired, or null for any other. Used tokens are
     * recognized by this id and not by the token's text, as Base64 allows different texts for the same bytes.
     */
    private @Nullable UUID verify(@Nullable String token) {
        if (token == null || token.length() != TOKEN_LENGTH) {
            return null;
        }
        byte[] bytes;
        try {
            bytes = Base64.getUrlDecoder().decode(token);
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (bytes.length != CONTENT_LENGTH + HMAC_LENGTH) {
            return null;
        }
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        byte[] content = new byte[CONTENT_LENGTH];
        byte[] hmac = new byte[HMAC_LENGTH];
        buffer.get(content).get(hmac);
        if (!MessageDigest.isEqual(hmac(content), hmac)) {
            return null;
        }
        buffer.rewind();
        // a token from the future was created before the clock was set back, so its age is unknown
        Duration age = Duration.between(Instant.ofEpochMilli(buffer.getLong()), clock.instant());
        if (age.isNegative() || age.compareTo(LIFETIME) > 0) {
            return null;
        }
        return new UUID(buffer.getLong(), buffer.getLong());
    }

    private byte[] hmac(byte[] content) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(key);
            return mac.doFinal(content);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(HMAC_ALGORITHM + " is not available", e);
        }
    }
}
