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

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Input stream that ends once a client sends more bytes for one message, headers included, than allowed. The stream is
 * meant to be used by a single thread.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
class MessageLimitingInputStream extends FilterInputStream {

    private int maxMessageSize;
    private int remaining;
    private boolean limitExceeded;

    MessageLimitingInputStream(InputStream in, int maxMessageSize) {
        super(in);
        this.maxMessageSize = maxMessageSize;
        this.remaining = maxMessageSize;
    }

    /**
     * Sets the limit for the messages that follow the current one.
     */
    void setMaxMessageSize(int maxMessageSize) {
        this.maxMessageSize = maxMessageSize;
    }

    int getMaxMessageSize() {
        return maxMessageSize;
    }

    /**
     * Reads the content of the current message, after its headers.
     *
     * @param length the content length from the headers
     * @return the content, or {@code null} if the message is larger than allowed or the stream ends first
     */
    byte @Nullable [] readContent(int length) throws IOException {
        if (length > remaining) {
            limitExceeded = true;
            return null;
        }
        byte[] content = readNBytes(length);
        return content.length == length ? content : null;
    }

    /**
     * Starts counting anew for the next message.
     */
    void messageRead() {
        if (!limitExceeded) {
            remaining = maxMessageSize;
        }
    }

    boolean isLimitExceeded() {
        return limitExceeded;
    }

    @Override
    public int read() throws IOException {
        if (remaining <= 0) {
            limitExceeded = true;
            return -1;
        }
        int value = super.read();
        if (value >= 0) {
            remaining--;
        }
        return value;
    }

    @Override
    public int read(byte @Nullable [] b, int off, int len) throws IOException {
        if (len == 0) {
            return 0;
        }
        if (remaining <= 0) {
            limitExceeded = true;
            return -1;
        }
        int count = super.read(b, off, Math.min(len, remaining));
        if (count > 0) {
            remaining -= count;
        }
        return count;
    }

    @Override
    public long skip(long n) throws IOException {
        long count = super.skip(Math.min(n, Math.max(remaining, 0)));
        remaining -= (int) count;
        return count;
    }

    @Override
    public int available() throws IOException {
        return Math.min(super.available(), Math.max(remaining, 0));
    }

    @Override
    public boolean markSupported() {
        return false;
    }
}
