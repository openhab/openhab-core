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
package org.openhab.core.io.rest;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.sse.OutboundSseEvent;
import jakarta.ws.rs.sse.SseEventSink;

/**
 * Tests for {@link SseBroadcaster}.
 *
 * @author Holger Friedrich - Initial contribution
 */
@NonNullByDefault
public class SseBroadcasterTest {

    private final SseBroadcaster<String> broadcaster = new SseBroadcaster<>();
    private final OutboundSseEvent event = mock(OutboundSseEvent.class);

    @Test
    public void sendIfRemovesSinkThatFailsSynchronouslyAndContinues() {
        SseEventSink failingSink = mock(SseEventSink.class);
        when(failingSink.send(event)).thenAnswer(invocation -> {
            throw closedSinkFailure("ServiceLocator has been shut down");
        });
        SseEventSink workingSink = mock(SseEventSink.class);
        when(workingSink.send(event)).thenReturn(CompletableFuture.completedFuture(null));

        @SuppressWarnings("unchecked")
        SseBroadcaster.Listener<String> listener = mock(SseBroadcaster.Listener.class);
        broadcaster.addListener(listener);
        broadcaster.add(failingSink, "failing");
        broadcaster.add(workingSink, "working");

        assertDoesNotThrow(() -> broadcaster.send(event));

        verify(workingSink).send(event);
        verify(failingSink).close();
        verify(listener).sseEventSinkRemoved(failingSink, "failing");
        assertNull(broadcaster.getInfo(failingSink));
        assertEquals("working", broadcaster.getInfo(workingSink));
    }

    @Test
    public void sendIfRemovesSinkThatFailsAsynchronously() {
        SseEventSink failingSink = mock(SseEventSink.class);
        when(failingSink.send(event)).thenReturn(CompletableFuture.failedFuture(closedSinkFailure("closed")));

        broadcaster.add(failingSink, "failing");
        broadcaster.send(event);

        verify(failingSink).close();
        assertNull(broadcaster.getInfo(failingSink));
    }

    @Test
    public void sendToSinkReachesNoOtherSinkWithTheSameInfo() {
        SseEventSink closedSink = mock(SseEventSink.class);
        when(closedSink.isClosed()).thenReturn(true);
        SseEventSink sink = mock(SseEventSink.class);
        when(sink.send(event)).thenReturn(CompletableFuture.completedFuture(null));
        broadcaster.add(closedSink, "shared");
        broadcaster.add(sink, "shared");

        broadcaster.send(sink, event);

        verify(sink).send(event);
        verify(closedSink, never()).send(event);
        assertEquals("shared", broadcaster.getInfo(closedSink));
    }

    @Test
    public void sendToSinkRemovesSinkThatFails() {
        SseEventSink failingSink = mock(SseEventSink.class);
        when(failingSink.send(event)).thenReturn(CompletableFuture.failedFuture(closedSinkFailure("closed")));
        broadcaster.add(failingSink, "failing");

        broadcaster.send(failingSink, event);

        verify(failingSink).close();
        assertNull(broadcaster.getInfo(failingSink));
    }

    @Test
    public void sendToSinkThatWasNotAddedSendsNothing() {
        SseEventSink sink = mock(SseEventSink.class);

        broadcaster.send(sink, event);

        verify(sink, never()).send(event);
    }

    @Test
    public void addWithRequestClosesAndRemovesSinkWhenRequestFails() throws IOException {
        SseEventSink sink = mock(SseEventSink.class);
        @SuppressWarnings("unchecked")
        SseBroadcaster.Listener<String> listener = mock(SseBroadcaster.Listener.class);
        broadcaster.addListener(listener);

        AsyncListener asyncListener = addWithAsyncRequest(sink);
        assertEquals("info", broadcaster.getInfo(sink));

        asyncListener.onError(mock(AsyncEvent.class));

        verify(sink).close();
        verify(listener).sseEventSinkRemoved(sink, "info");
        assertNull(broadcaster.getInfo(sink));

        broadcaster.send(event);
        verify(sink, never()).send(event);
    }

    @Test
    public void addWithRequestClosesAndRemovesSinkWhenRequestTimesOut() throws IOException {
        SseEventSink sink = mock(SseEventSink.class);

        addWithAsyncRequest(sink).onTimeout(mock(AsyncEvent.class));

        verify(sink).close();
        assertNull(broadcaster.getInfo(sink));
    }

    @Test
    public void addWithRequestKeepsSinkWhenRequestCompletes() throws IOException {
        SseEventSink sink = mock(SseEventSink.class);

        addWithAsyncRequest(sink).onComplete(mock(AsyncEvent.class));

        verify(sink, never()).close();
        assertEquals("info", broadcaster.getInfo(sink));
    }

    @Test
    public void addWithRequestThatIsNotAsyncOnlyAddsSink() {
        SseEventSink sink = mock(SseEventSink.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.isAsyncStarted()).thenReturn(false);

        assertNull(broadcaster.add(sink, "info", request));

        verify(request, never()).getAsyncContext();
        assertEquals("info", broadcaster.getInfo(sink));
    }

    private AsyncListener addWithAsyncRequest(SseEventSink sink) {
        AsyncContext asyncContext = mock(AsyncContext.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.isAsyncStarted()).thenReturn(true);
        when(request.getAsyncContext()).thenReturn(asyncContext);

        broadcaster.add(sink, "info", request);

        ArgumentCaptor<AsyncListener> captor = ArgumentCaptor.forClass(AsyncListener.class);
        verify(asyncContext).addListener(captor.capture());
        return captor.getValue();
    }

    private static IllegalStateException closedSinkFailure(String message) {
        IllegalStateException failure = new IllegalStateException(message);
        failure.setStackTrace(new StackTraceElement[0]);
        return failure;
    }
}
