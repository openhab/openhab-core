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

import java.io.Closeable;
import java.io.IOException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The limits of one client and a way to disconnect it when it goes over one.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
class ClientSession {

    private final Logger logger = LoggerFactory.getLogger(ClientSession.class);

    private final ClientLimits limits;
    private final Object client;
    private final Closeable connection;

    private volatile int messageSize;

    /**
     * @param limits the limits of the client
     * @param client the client as it is named in the log
     * @param connection the connection to close when the client goes over a limit
     */
    ClientSession(ClientLimits limits, Object client, Closeable connection) {
        this.limits = limits;
        this.client = client;
        this.connection = connection;
    }

    ClientLimits limits() {
        return limits;
    }

    /**
     * Sets the size of the message the server is handling, so the requests it creates can be counted with their size.
     *
     * @param messageSize the content length of the message, or 0 once it is handled
     */
    void setMessageSize(int messageSize) {
        this.messageSize = messageSize;
    }

    int messageSize() {
        return messageSize;
    }

    /**
     * Closes the connection of the client. A client can cause this as often as it likes, so it is only logged at debug
     * level.
     *
     * @param reason why the connection is closed, to complete the sentence "Closing the connection ... as"
     */
    void disconnect(String reason) {
        logger.debug("Closing the connection of LSP client {} as {}", client, reason);
        try {
            connection.close();
        } catch (IOException e) {
            logger.debug("Error closing the connection of LSP client {}: {}", client, e.getMessage());
        }
    }
}
