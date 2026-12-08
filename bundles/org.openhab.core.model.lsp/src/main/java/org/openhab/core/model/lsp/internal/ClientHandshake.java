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
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.jsonrpc.messages.Message;
import org.eclipse.lsp4j.jsonrpc.messages.NotificationMessage;
import org.eclipse.lsp4j.jsonrpc.messages.RequestMessage;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseMessage;

/**
 * Follows the handshake of one client, which ends when the client sends the initialized notification. Until then only
 * the messages of the handshake are let through, and the client has a limited time to send initialize and, once it
 * has the answer, initialized. Xtext keeps the diagnostics of every build until the client has sent initialized. The
 * server sends the client no requests before initialized, so a response from the client is not part of the handshake
 * either.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
class ClientHandshake {

    static final String INITIALIZE_METHOD = "initialize";
    private static final String INITIALIZED_METHOD = "initialized";
    // These make the server do no work, so a client may send them at any time.
    private static final Set<String> OTHER_ALLOWED_METHODS = Set.of("$/cancelRequest", "$/setTrace", "shutdown",
            "exit");

    private enum Step {
        WAITING_FOR_INITIALIZE,
        INITIALIZING,
        WAITING_FOR_INITIALIZED,
        DONE
    }

    private final ScheduledExecutorService scheduler;
    private final Duration timeout;
    private final Runnable onTimeout;

    private Step step = Step.WAITING_FOR_INITIALIZE;
    private @Nullable Either<String, Number> initializeId;
    private @Nullable Future<?> deadline;

    /**
     * @param scheduler the scheduler for the deadlines
     * @param timeout the time the client has for each of its steps
     * @param onTimeout what to do when the client misses a deadline
     */
    ClientHandshake(ScheduledExecutorService scheduler, Duration timeout, Runnable onTimeout) {
        this.scheduler = scheduler;
        this.timeout = timeout;
        this.onTimeout = onTimeout;
    }

    /**
     * Starts the time the client has to send initialize.
     */
    synchronized void start() {
        if (step == Step.WAITING_FOR_INITIALIZE) {
            startDeadline();
        }
    }

    /**
     * Checks a message the client sent.
     *
     * @return false if the client may not send this message before the handshake is done
     */
    synchronized boolean accept(Message message) {
        if (step == Step.DONE) {
            return true;
        }
        if (message instanceof RequestMessage request && INITIALIZE_METHOD.equals(request.getMethod())) {
            if (step != Step.WAITING_FOR_INITIALIZE) {
                return false;
            }
            step = Step.INITIALIZING;
            initializeId = request.getRawId();
            stopDeadline();
            return true;
        }
        if (message instanceof NotificationMessage notification
                && INITIALIZED_METHOD.equals(notification.getMethod())) {
            if (step == Step.WAITING_FOR_INITIALIZE) {
                return false;
            }
            step = Step.DONE;
            stopDeadline();
            return true;
        }
        String method = message instanceof RequestMessage request ? request.getMethod()
                : message instanceof NotificationMessage notification ? notification.getMethod() : null;
        return method != null && OTHER_ALLOWED_METHODS.contains(method);
    }

    /**
     * Checks a message the server is about to send, and starts the time the client has to send initialized once the
     * server answers initialize.
     */
    synchronized void sending(Message message) {
        if (step == Step.INITIALIZING && message instanceof ResponseMessage response
                && Objects.equals(response.getRawId(), initializeId)) {
            step = Step.WAITING_FOR_INITIALIZED;
            startDeadline();
        }
    }

    /**
     * Stops the deadlines when the connection ends.
     */
    synchronized void stop() {
        step = Step.DONE;
        stopDeadline();
    }

    private void startDeadline() {
        stopDeadline();
        deadline = scheduler.schedule(onTimeout, timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void stopDeadline() {
        Future<?> deadline = this.deadline;
        if (deadline != null) {
            deadline.cancel(false);
            this.deadline = null;
        }
    }
}
