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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;
import org.eclipse.lsp4j.jsonrpc.json.JsonRpcMethod;
import org.eclipse.lsp4j.jsonrpc.json.MessageJsonHandler;
import org.eclipse.lsp4j.jsonrpc.messages.Message;
import org.eclipse.lsp4j.jsonrpc.messages.NotificationMessage;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link LimitedMessageProducer}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class LimitedMessageProducerTest {

    private static final int LIMIT = 100;

    private final List<Message> messages = new ArrayList<>();
    private final ClientSession session = new ClientSession(ClientLimits.DEFAULT, "test", () -> {
    });

    @Test
    public void readsMessagesUpToTheLimit() {
        MessageLimitingInputStream input = input(notification("a", LIMIT) + notification("b", LIMIT));

        listen(input);

        assertEquals(List.of("a", "b"), methods());
        assertFalse(input.isLimitExceeded());
    }

    @Test
    public void stopsAtAMessageThatCannotBeParsed() {
        MessageLimitingInputStream input = input(header(4) + "{{{{" + notification("b", LIMIT));

        listen(input);

        assertEquals(List.of(), methods());
        assertFalse(input.isLimitExceeded());
    }

    @Test
    public void stopsAtAnEmptyMessage() {
        MessageLimitingInputStream input = input(header(0) + notification("b", LIMIT));

        listen(input);

        assertEquals(List.of(), methods());
    }

    @Test
    public void stopsAtAMessageWithInvalidParameters() {
        String content = "{\"jsonrpc\":\"2.0\",\"method\":\"x\",\"params\":{\"textDocument\":1}}";
        MessageJsonHandler jsonHandler = new MessageJsonHandler(
                Map.of("x", JsonRpcMethod.notification("x", DidOpenTextDocumentParams.class)));
        MessageLimitingInputStream input = input(header(content.length()) + content + notification("b", LIMIT));

        try (LimitedMessageProducer producer = new LimitedMessageProducer(input, jsonHandler, session)) {
            producer.listen(messages::add);
        }

        assertEquals(List.of(), methods());
    }

    @Test
    public void tellsTheSessionTheSizeOfTheMessageItHandles() {
        MessageLimitingInputStream input = input(notification("a", LIMIT));
        List<Integer> sizes = new ArrayList<>();

        try (LimitedMessageProducer producer = new LimitedMessageProducer(input, new MessageJsonHandler(Map.of()),
                session)) {
            producer.listen(message -> sizes.add(session.messageSize()));
        }

        assertEquals(List.of(LIMIT - header(LIMIT).length()), sizes);
        assertEquals(0, session.messageSize());
    }

    @Test
    public void rejectsALargeMessageBeforeReadingItsContent() {
        String content = "x".repeat(LIMIT);
        ByteArrayInputStream stream = stream(header(content.length()) + content);
        MessageLimitingInputStream input = new MessageLimitingInputStream(stream, LIMIT);

        listen(input);

        assertTrue(input.isLimitExceeded());
        assertEquals(content.length(), stream.available());
        assertEquals(List.of(), methods());
    }

    @Test
    public void stopsAtHeadersWithoutAContentLength() {
        listen(input("Content-Type: application/json\r\n\r\n" + notification("b", LIMIT)));

        assertEquals(List.of(), methods());
    }

    @Test
    public void stopsAtAnInvalidContentLength() {
        listen(input("Content-Length: abc\r\n\r\n" + notification("b", LIMIT)));

        assertEquals(List.of(), methods());
    }

    @Test
    public void endsWhenHeadersExceedTheLimit() {
        MessageLimitingInputStream input = input(
                "X-Header: " + "a".repeat(LIMIT) + "\r\n\r\n" + notification("b", LIMIT));

        listen(input);

        assertTrue(input.isLimitExceeded());
        assertEquals(List.of(), methods());
    }

    private void listen(MessageLimitingInputStream input) {
        MessageJsonHandler jsonHandler = new MessageJsonHandler(Map.of());
        try (LimitedMessageProducer producer = new LimitedMessageProducer(input, jsonHandler, session)) {
            producer.listen(messages::add);
        }
    }

    private List<String> methods() {
        return messages.stream().map(message -> ((NotificationMessage) message).getMethod()).toList();
    }

    private static MessageLimitingInputStream input(String text) {
        return new MessageLimitingInputStream(stream(text), LIMIT);
    }

    private static ByteArrayInputStream stream(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Creates a notification whose message including the header has the given size.
     */
    private static String notification(String method, int messageSize) {
        String start = "{\"jsonrpc\":\"2.0\",\"method\":\"" + method + "\",\"params\":\"";
        String end = "\"}";
        int contentLength = messageSize - header(messageSize).length();
        String content = start + "x".repeat(contentLength - start.length() - end.length()) + end;
        return header(content.length()) + content;
    }

    private static String header(int contentLength) {
        return "Content-Length: " + contentLength + "\r\n\r\n";
    }
}
