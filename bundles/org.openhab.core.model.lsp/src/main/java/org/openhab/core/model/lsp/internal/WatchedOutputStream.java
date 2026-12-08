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

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.time.Duration;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Output stream that tells how long the current write has been blocked. A client that stops reading blocks every
 * thread that answers it, so it has to be disconnected.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
class WatchedOutputStream extends FilterOutputStream {

    private static final long NOT_WRITING = Long.MIN_VALUE;

    private volatile long writeStarted = NOT_WRITING;

    WatchedOutputStream(OutputStream out) {
        super(out);
    }

    boolean isBlockedLongerThan(Duration timeout) {
        long started = writeStarted;
        return started != NOT_WRITING && System.nanoTime() - started > timeout.toNanos();
    }

    @Override
    public void write(int b) throws IOException {
        writeStarted = System.nanoTime();
        try {
            out.write(b);
        } finally {
            writeStarted = NOT_WRITING;
        }
    }

    @Override
    public void write(byte @Nullable [] b, int off, int len) throws IOException {
        writeStarted = System.nanoTime();
        try {
            out.write(b, off, len);
        } finally {
            writeStarted = NOT_WRITING;
        }
    }

    @Override
    public void flush() throws IOException {
        writeStarted = System.nanoTime();
        try {
            out.flush();
        } finally {
            writeStarted = NOT_WRITING;
        }
    }
}
