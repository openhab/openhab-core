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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Tests for {@link WatchedOutputStream}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
@Timeout(value = 30, unit = TimeUnit.SECONDS)
public class WatchedOutputStreamTest {

    @Test
    public void tellsHowLongAWriteIsBlocked() throws IOException, InterruptedException {
        CountDownLatch writing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        WatchedOutputStream output = new WatchedOutputStream(new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                writing.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException();
                }
            }
        });
        assertFalse(output.isBlockedLongerThan(Duration.ZERO));

        Thread writer = new Thread(() -> {
            try {
                output.write(new byte[] { 1, 2 });
            } catch (IOException e) {
                // The test fails below if the write did not finish.
            }
        });
        writer.setDaemon(true);
        writer.start();
        writing.await();

        assertFalse(output.isBlockedLongerThan(Duration.ofMinutes(1)));
        while (!output.isBlockedLongerThan(Duration.ZERO)) {
            Thread.onSpinWait();
        }

        release.countDown();
        writer.join(10000);
        assertFalse(writer.isAlive());
        assertFalse(output.isBlockedLongerThan(Duration.ZERO));
        output.close();
    }

    @Test
    public void writesAndFlushesThrough() throws IOException {
        CountDownLatch flushed = new CountDownLatch(1);
        StringBuilder written = new StringBuilder();
        try (WatchedOutputStream output = new WatchedOutputStream(new OutputStream() {
            @Override
            public void write(int b) {
                written.append((char) b);
            }

            @Override
            public void flush() {
                flushed.countDown();
            }
        })) {
            output.write('a');
            output.write("bc".getBytes(StandardCharsets.US_ASCII), 0, 2);
            output.flush();
        }

        assertEquals("abc", written.toString());
        assertEquals(0, flushed.getCount());
    }
}
