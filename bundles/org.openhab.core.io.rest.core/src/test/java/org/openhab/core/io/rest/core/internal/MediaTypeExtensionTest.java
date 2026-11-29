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
package org.openhab.core.io.rest.core.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.annotation.Annotation;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedHashMap;

/**
 * Tests for {@link MediaTypeExtension}.
 *
 * @author Florian Hotze - Initial contribution
 */
@NonNullByDefault
public class MediaTypeExtensionTest {
    private static final Instant INSTANT = Instant.parse("2024-01-31T12:34:56.789Z");
    private static final String JSON = "{\"timestamp\":\"2024-01-31T12:34:56.789Z\"}";

    private final MediaTypeExtension<TimestampDTO> extension = new MediaTypeExtension<>();

    @Test
    public void testInstantIsWrittenAsIsoUtc() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        extension.writeTo(new TimestampDTO(INSTANT), TimestampDTO.class, TimestampDTO.class, new Annotation[0],
                MediaType.APPLICATION_JSON_TYPE, new MultivaluedHashMap<>(), out);

        assertThat(out.toString(StandardCharsets.UTF_8), is(JSON));
    }

    @Test
    public void testInstantIsReadFromIsoUtc() throws IOException {
        TimestampDTO dto = extension.readFrom(TimestampDTO.class, TimestampDTO.class, new Annotation[0],
                MediaType.APPLICATION_JSON_TYPE, new MultivaluedHashMap<>(),
                new ByteArrayInputStream(JSON.getBytes(StandardCharsets.UTF_8)));

        assertThat(dto.timestamp, is(INSTANT));
    }

    private static class TimestampDTO {
        private final Instant timestamp;

        TimestampDTO(Instant timestamp) {
            this.timestamp = timestamp;
        }
    }
}
