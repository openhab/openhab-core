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
package org.openhab.core.library.types;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@link RawType}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class RawTypeTest {

    private static final byte[] DATA = "<script>alert(1)</script>".getBytes(StandardCharsets.UTF_8);
    private static final String BASE64_DATA = Base64.getEncoder().encodeToString(DATA);

    @ParameterizedTest
    @ValueSource(strings = { "image/png", "image/jpeg", "image/svg+xml", "image/x-icon", "image/vnd.microsoft.icon",
            "application/octet-stream", "audio/mpeg", "text/html", "IMAGE/PNG" })
    public void valueOfKeepsAWellFormedMimeType(String mimeType) {
        RawType raw = RawType.valueOf("data:" + mimeType + ";base64," + BASE64_DATA);

        assertEquals(mimeType, raw.getMimeType());
        assertArrayEquals(DATA, raw.getBytes());
    }

    @Test
    public void valueOfDropsParameters() {
        RawType raw = RawType.valueOf("data:image/jpeg;charset=UTF-8;base64," + BASE64_DATA);

        assertEquals("image/jpeg", raw.getMimeType());
    }

    @Test
    public void valueOfTrimsSpacesAroundTheMimeType() {
        RawType raw = RawType.valueOf("data: image/jpeg ;base64," + BASE64_DATA);

        assertEquals("image/jpeg", raw.getMimeType());
    }

    @ParameterizedTest
    @ValueSource(strings = { "text/html\"><script>alert(1)</script><x a=\"", "image/png\"", "image/png'", "image/png<",
            "<svg>", "image/svg+xml onload=alert(1)", "image /png", "image/ png", "image/", "image", "/png", "image/*",
            "image/png/x", "image/png`", "-image/png" })
    public void valueOfRejectsAMalformedMimeType(String mimeType) {
        assertThrows(IllegalArgumentException.class,
                () -> RawType.valueOf("data:" + mimeType + ";base64," + BASE64_DATA));
    }

    @Test
    public void constructorKeepsAWellFormedMimeType() {
        assertEquals("image/svg+xml", new RawType(DATA, "image/svg+xml").getMimeType());
    }

    @ParameterizedTest
    @ValueSource(strings = { "image/jpeg; charset=UTF-8", "image/jpeg;charset=utf-8", " image/jpeg ",
            "image/jpeg ; name=\"a<b>.jpg\"" })
    public void constructorDropsParametersAndSpaces(String mimeType) {
        assertEquals("image/jpeg", new RawType(DATA, mimeType).getMimeType());
    }

    @ParameterizedTest
    @ValueSource(strings = { "text/html\"><script>alert(1)</script>", "image/png\"", "jpeg", "image/", "image/*",
            "image png", " " })
    public void constructorReplacesAMalformedMimeTypeWithTheDefault(String mimeType) {
        RawType raw = new RawType(DATA, mimeType);

        assertEquals(RawType.DEFAULT_MIME_TYPE, raw.getMimeType());
        assertArrayEquals(DATA, raw.getBytes());
    }

    @Test
    public void constructorRejectsAnEmptyMimeType() {
        assertThrows(IllegalArgumentException.class, () -> new RawType(DATA, ""));
    }

    @ParameterizedTest
    @ValueSource(strings = { "image/png", "image/jpeg; charset=UTF-8", "image/jpeg ;charset=UTF-8", "jpeg",
            "text/html\"><script>" })
    public void valueOfReadsBackEveryConstructedValue(String mimeType) {
        RawType raw = new RawType(DATA, mimeType);

        assertEquals(raw, RawType.valueOf(raw.toFullString()));
    }
}
