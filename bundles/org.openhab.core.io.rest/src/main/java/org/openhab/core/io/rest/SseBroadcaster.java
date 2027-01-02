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

import java.io.Closeable;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNull;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.sse.OutboundSseEvent;
import jakarta.ws.rs.sse.SseEventSink;

/**
 * We do not use the SseBroadcaster as it seems registered SseEventSinks are not removed if the peer terminates the
 * connection.
 *
 * @author Markus Rathgeb - Initial contribution
 * @author Holger Friedrich - Close sinks when the servlet container reports a failed request
 *
 * @param <I> the type of the SSE event sink specific information
 */
@NonNullByDefault
public class SseBroadcaster<@NonNull I> implements Closeable {

    public interface Listener<I> {
        void sseEventSinkRemoved(final SseEventSink sink, I info);
    }

    private final Logger logger = LoggerFactory.getLogger(SseBroadcaster.class);

    private final List<Listener<I>> listeners = new CopyOnWriteArrayList<>();
    private final Map<SseEventSink, I> sinks = new ConcurrentHashMap<>();

    public void addListener(final Listener<I> listener) {
        listeners.add(listener);
    }

    public void removeListener(final Listener<I> listener) {
        listeners.remove(listener);
    }

    public @Nullable I add(final SseEventSink sink, final I info) {
        return sinks.put(sink, info);
    }

    /**
     * Adds a sink and closes and removes it as soon as the servlet container reports that its request failed or
     * timed out.
     * <p>
     * The container can learn that a client is gone before the next event is sent, e.g. when the client resets an
     * HTTP/2 stream. It then completes the exchange, and a later write to the sink reaches an already completed
     * response. Closing the sink while the container still reports the failure avoids that write.
     *
     * @param sink the SSE event sink
     * @param info the sink specific information
     * @param request the request the sink belongs to, which has to be the one handled by the calling thread
     * @return the information previously associated with the sink, or {@code null} if there was none
     */
    public @Nullable I add(final SseEventSink sink, final I info, final HttpServletRequest request) {
        final @Nullable I previous = add(sink, info);
        if (request.isAsyncStarted()) {
            request.getAsyncContext().addListener(new AsyncListener() {
                @Override
                public void onError(@Nullable AsyncEvent event) {
                    logger.debug("Request of SSE event sink failed");
                    closeAndRemove(sink);
                }

                @Override
                public void onTimeout(@Nullable AsyncEvent event) {
                    logger.debug("Request of SSE event sink timed out");
                    closeAndRemove(sink);
                }

                @Override
                public void onComplete(@Nullable AsyncEvent event) {
                }

                @Override
                public void onStartAsync(@Nullable AsyncEvent event) {
                }
            });
        }
        return previous;
    }

    public @Nullable I remove(final SseEventSink sink) {
        return sinks.remove(sink);
    }

    public @Nullable I getInfo(final SseEventSink sink) {
        return sinks.get(sink);
    }

    public Stream<I> getInfoIf(Predicate<I> predicate) {
        return sinks.values().stream().filter(predicate);
    }

    @Override
    public void close() {
        final Iterator<Entry<SseEventSink, I>> it = sinks.entrySet().iterator();
        while (it.hasNext()) {
            final Entry<SseEventSink, I> entry = it.next();
            it.remove();
            close(entry.getKey());
            notifyAboutRemoval(entry.getKey(), entry.getValue());
        }
    }

    public void send(final OutboundSseEvent event) {
        sendIf(event, info -> true);
    }

    public void sendIf(final OutboundSseEvent event, Predicate<I> predicate) {
        logger.trace("broadcast to potential {} sinks", sinks.size());
        sinks.forEach((sink, info) -> {
            // Check if we should send at all.
            if (predicate.test(info)) {
                sendToSink(sink, event);
            }
        });
    }

    /**
     * Sends an event to a single sink, and closes and removes the sink if sending fails.
     * <p>
     * Unlike {@link #sendIf(OutboundSseEvent, Predicate)}, this reaches no other sink that shares the same
     * information.
     *
     * @param sink the sink to send to; nothing is sent if it has not been added
     * @param event the event to send
     */
    public void send(final SseEventSink sink, final OutboundSseEvent event) {
        if (sinks.containsKey(sink)) {
            sendToSink(sink, event);
        }
    }

    private void sendToSink(final SseEventSink sink, final OutboundSseEvent event) {
        if (sink.isClosed()) {
            // We are using a concurrent collection, so we are allowed to modify the collection asynchronous (we
            // don't know if there is currently an iteration in progress or not, but it does not matter).
            handleRemoval(sink);
            return;
        }

        try {
            sink.send(event).exceptionally(throwable -> {
                handleSendFailure(sink, throwable);
                return null;
            });
        } catch (RuntimeException e) {
            // Jersey fails synchronously if the sink's request scope is gone, e.g. while the application shuts down
            handleSendFailure(sink, e);
        }
    }

    private void handleSendFailure(final SseEventSink sink, final Throwable throwable) {
        logger.debug("Sending event to sink failed", throwable);

        closeAndRemove(sink);
    }

    private void closeAndRemove(final SseEventSink sink) {
        close(sink);

        // We are using a concurrent collection, so we are allowed to modify the collection asynchronous (we
        // don't know if there is currently an iteration in progress or not, but it does not matter).
        handleRemoval(sink);
    }

    public void closeAndRemoveIf(Predicate<I> predicate) {
        sinks.forEach((sink, info) -> {
            if (predicate.test(info)) {
                close(sink);

                // We are using a concurrent collection, so we are allowed to modify the collection asynchronous (we
                // don't know if there is currently an iteration in progress or not, but it does not matter).
                handleRemoval(sink);
            }
        });
    }

    private void close(final SseEventSink sink) {
        if (sink.isClosed()) {
            logger.debug("SSE event sink is already closed");
            return;
        }

        try {
            logger.debug("Closing SSE event sink");
            sink.close();
        } catch (final RuntimeException ex) {
            logger.debug("Closing SSE event sink failed. Nothing we can do here...", ex);
        }
    }

    private void handleRemoval(final SseEventSink sink) {
        final @Nullable I info = sinks.remove(sink);
        if (info != null) {
            notifyAboutRemoval(sink, info);
        }
    }

    private void notifyAboutRemoval(final SseEventSink sink, I info) {
        listeners.forEach(listener -> listener.sseEventSinkRemoved(sink, info));
    }
}
