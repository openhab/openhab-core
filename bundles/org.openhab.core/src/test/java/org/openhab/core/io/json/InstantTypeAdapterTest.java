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
package org.openhab.core.io.json;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

/**
 * Tests for {@link InstantTypeAdapter}.
 *
 * @author Florian Hotze - Initial contribution
 */
@NonNullByDefault
public class InstantTypeAdapterTest {
    private static final Instant INSTANT = Instant.parse("2024-01-31T12:34:56.789Z");

    private final Gson gson = new GsonBuilder().registerTypeAdapter(Instant.class, new InstantTypeAdapter()).create();

    @Test
    public void testSerializesAsIsoUtc() {
        assertEquals("\"2024-01-31T12:34:56.789Z\"", gson.toJson(INSTANT));
    }

    @Test
    public void testDeserializesIsoUtc() {
        assertEquals(INSTANT, gson.fromJson("\"2024-01-31T12:34:56.789Z\"", Instant.class));
    }

    @Test
    public void testDeserializesEpochMillis() {
        assertEquals(INSTANT, gson.fromJson(String.valueOf(INSTANT.toEpochMilli()), Instant.class));
    }

    @Test
    public void testDeserializesNull() {
        assertNull(gson.fromJson("null", Instant.class));
    }

    @Test
    public void testRejectsInvalidValue() {
        assertThrows(JsonParseException.class, () -> gson.fromJson("\"not an instant\"", Instant.class));
    }
}
