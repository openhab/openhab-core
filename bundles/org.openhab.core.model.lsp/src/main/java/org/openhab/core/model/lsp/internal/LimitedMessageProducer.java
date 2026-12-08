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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.lsp4j.jsonrpc.MessageConsumer;
import org.eclipse.lsp4j.jsonrpc.json.MessageJsonHandler;
import org.eclipse.lsp4j.jsonrpc.json.StreamMessageProducer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Message producer that checks the size of a message before reading it, and reads it whole before parsing it. LSP4J's
 * own producer can lose track of where the next message starts when a message cannot be parsed. A message that cannot
 * be read ends the connection, since LSP4J would log each of them, with text from the client.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
class LimitedMessageProducer extends StreamMessageProducer {

    private final Logger logger = LoggerFactory.getLogger(LimitedMessageProducer.class);
    private final MessageLimitingInputStream input;
    private final ClientSession session;

    LimitedMessageProducer(MessageLimitingInputStream input, MessageJsonHandler jsonHandler, ClientSession session) {
        // Without an issue handler, LSP4J reports messages with invalid parameters through fireError too.
        super(input, jsonHandler, null);
        this.input = input;
        this.session = session;
    }

    @Override
    public void listen(@NonNullByDefault({}) MessageConsumer callback) {
        super.listen(message -> {
            if (message == null) {
                fireError(new IllegalStateException("Empty message"));
            } else {
                callback.consume(message);
            }
        });
    }

    @Override
    protected boolean handleMessage(@NonNullByDefault({}) InputStream unused, @NonNullByDefault({}) Headers headers) {
        byte[] content;
        try {
            content = input.readContent(headers.contentLength);
        } catch (IOException e) {
            return false;
        }
        if (content == null) {
            return false;
        }
        // LSP4J hands the message to the language server before it reads the next one.
        session.setMessageSize(content.length);
        boolean keepRunning = super.handleMessage(new ByteArrayInputStream(content), headers);
        session.setMessageSize(0);
        input.messageRead();
        return keepRunning;
    }

    @Override
    protected void fireError(@NonNullByDefault({}) Throwable error) {
        logger.debug("Closing the connection of an LSP client as it sent a message that cannot be read: {}",
                error.getClass().getSimpleName());
        close();
    }
}
