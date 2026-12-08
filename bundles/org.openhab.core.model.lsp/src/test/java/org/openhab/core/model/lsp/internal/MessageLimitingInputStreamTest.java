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
package org.openhab.core.model.lsp.internal;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link MessageLimitingInputStream}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class MessageLimitingInputStreamTest {

    private static final byte[] DATA = { 1, 2, 3, 4, 5, 6, 7, 8, 9, 10 };

    @Test
    public void readsContentThatFitsIntoTheLimit() throws IOException {
        MessageLimitingInputStream stream = new MessageLimitingInputStream(new ByteArrayInputStream(DATA), 6);

        assertEquals(1, stream.read());
        assertArrayEquals(new byte[] { 2, 3, 4, 5, 6 }, stream.readContent(5));
        stream.messageRead();
        assertArrayEquals(new byte[] { 7, 8, 9 }, stream.readContent(3));
        assertFalse(stream.isLimitExceeded());
    }

    @Test
    public void rejectsContentLargerThanTheLimitWithoutReadingIt() throws IOException {
        ByteArrayInputStream data = new ByteArrayInputStream(DATA);
        MessageLimitingInputStream stream = new MessageLimitingInputStream(data, 6);

        assertEquals(1, stream.read());
        assertNull(stream.readContent(6));
        assertTrue(stream.isLimitExceeded());
        assertEquals(DATA.length - 1, data.available());
    }

    @Test
    public void returnsNoContentWhenTheStreamEndsFirst() throws IOException {
        MessageLimitingInputStream stream = new MessageLimitingInputStream(new ByteArrayInputStream(DATA), 20);

        assertNull(stream.readContent(11));
        assertFalse(stream.isLimitExceeded());
    }

    @Test
    public void endsWhenAMessageExceedsTheLimit() throws IOException {
        MessageLimitingInputStream stream = new MessageLimitingInputStream(new ByteArrayInputStream(DATA), 4);

        assertEquals(1, stream.read());
        assertArrayEquals(new byte[] { 2, 3, 4 }, stream.readNBytes(8));
        assertTrue(stream.isLimitExceeded());
        assertEquals(-1, stream.read());
        assertEquals(-1, stream.read(new byte[2], 0, 2));
    }

    @Test
    public void countsEveryMessageSeparately() throws IOException {
        MessageLimitingInputStream stream = new MessageLimitingInputStream(new ByteArrayInputStream(DATA), 4);

        assertArrayEquals(new byte[] { 1, 2, 3, 4 }, stream.readNBytes(4));
        stream.messageRead();
        assertArrayEquals(new byte[] { 5, 6, 7, 8 }, stream.readNBytes(4));
        stream.messageRead();
        assertEquals(2, stream.skip(2));
        assertEquals(-1, stream.read());
        assertFalse(stream.isLimitExceeded());
    }

    @Test
    public void newLimitAppliesFromTheNextMessage() throws IOException {
        MessageLimitingInputStream stream = new MessageLimitingInputStream(new ByteArrayInputStream(DATA), 2);

        stream.setMaxMessageSize(8);
        assertArrayEquals(new byte[] { 1, 2 }, stream.readNBytes(8));
        assertTrue(stream.isLimitExceeded());

        stream = new MessageLimitingInputStream(new ByteArrayInputStream(DATA), 2);
        assertArrayEquals(new byte[] { 1, 2 }, stream.readNBytes(2));
        stream.setMaxMessageSize(8);
        stream.messageRead();
        assertArrayEquals(new byte[] { 3, 4, 5, 6, 7, 8, 9, 10 }, stream.readNBytes(8));
        assertFalse(stream.isLimitExceeded());
    }

    @Test
    public void staysAtTheEndOnceTheLimitWasExceeded() throws IOException {
        MessageLimitingInputStream stream = new MessageLimitingInputStream(new ByteArrayInputStream(DATA), 2);

        assertArrayEquals(new byte[] { 1, 2 }, stream.readNBytes(4));
        assertTrue(stream.isLimitExceeded());
        stream.messageRead();
        assertEquals(-1, stream.read());
    }
}
