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

import java.time.Duration;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * What one client of the language server may use.
 *
 * @param handshakeTimeout the time a client has for each step of the handshake: to start sending after it connected,
 *            to send initialize once the server has set up the connection, and to send initialized after the answer to
 *            initialize
 * @param writeTimeout the time a write to the client may be blocked, because the client does not read
 * @param maxRequests the number of read requests a client may have in progress
 * @param maxQueuedRequests the number of requests a client may have waiting for the requests before them, read
 *            requests in progress included
 * @param maxQueuedBytes the total size of the messages of those requests
 * @param maxOpenDocuments the number of documents a client may have open
 * @param maxDocumentText the number of characters all open documents of a client may have together
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
record ClientLimits(Duration handshakeTimeout, Duration writeTimeout, int maxRequests, int maxQueuedRequests,
        long maxQueuedBytes, int maxOpenDocuments, long maxDocumentText) {

    // Far above what editing openHAB configuration files needs. The text limit is kept low, since the server's model
    // of a document takes many times the size of its text.
    static final ClientLimits DEFAULT = new ClientLimits(Duration.ofSeconds(10), Duration.ofSeconds(60), 32, 1000,
            8 * 1024 * 1024, 500, 2 * 1024 * 1024);
}
