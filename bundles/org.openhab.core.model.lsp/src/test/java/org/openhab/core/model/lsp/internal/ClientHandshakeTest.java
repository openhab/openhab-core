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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.lsp4j.jsonrpc.messages.NotificationMessage;
import org.eclipse.lsp4j.jsonrpc.messages.RequestMessage;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link ClientHandshake}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class ClientHandshakeTest {

    private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
    private final List<ScheduledFuture<?>> deadlines = new ArrayList<>();
    private final ClientHandshake handshake = new ClientHandshake(scheduler, Duration.ofSeconds(10), () -> {
    });

    @BeforeEach
    public void setUp() {
        when(scheduler.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class))).thenAnswer(invocation -> {
            ScheduledFuture<?> deadline = mock(ScheduledFuture.class);
            deadlines.add(deadline);
            return deadline;
        });
    }

    @Test
    public void startsTheDeadlineForInitializedOnlyWithTheAnswerToInitialize() {
        handshake.start();
        assertTrue(handshake.accept(request("1", "initialize")));
        assertTrue(handshake.accept(request("2", "shutdown")));

        handshake.sending(response("2"));
        assertEquals(1, deadlines.size());

        handshake.sending(response("1"));
        assertEquals(2, deadlines.size());
    }

    @Test
    public void refusesResponsesBeforeInitialized() {
        handshake.start();
        assertTrue(handshake.accept(request("1", "initialize")));
        assertFalse(handshake.accept(response("7")));

        handshake.sending(response("1"));
        assertFalse(handshake.accept(response("7")));

        assertTrue(handshake.accept(notification("initialized")));
        assertTrue(handshake.accept(response("7")));
    }

    @Test
    public void startsNoDeadlineWhenInitializedComesBeforeTheAnswer() {
        handshake.start();
        assertTrue(handshake.accept(request("1", "initialize")));
        assertTrue(handshake.accept(notification("initialized")));

        handshake.sending(response("1"));

        assertEquals(1, deadlines.size());
    }

    @Test
    public void startsNoDeadlineOnceStopped() {
        handshake.start();
        assertTrue(handshake.accept(request("1", "initialize")));
        handshake.stop();

        handshake.sending(response("1"));

        assertEquals(1, deadlines.size());
    }

    private static RequestMessage request(String id, String method) {
        RequestMessage request = new RequestMessage();
        request.setId(id);
        request.setMethod(method);
        return request;
    }

    private static NotificationMessage notification(String method) {
        NotificationMessage notification = new NotificationMessage();
        notification.setMethod(method);
        return notification;
    }

    private static ResponseMessage response(String id) {
        ResponseMessage response = new ResponseMessage();
        response.setId(id);
        return response;
    }
}
