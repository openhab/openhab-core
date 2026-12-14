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
package org.openhab.core.io.websocket.audio.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jetty.websocket.api.Session;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.openhab.core.audio.AudioDialogProvider;
import org.openhab.core.audio.AudioManager;
import org.openhab.core.audio.AudioSource;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;

/**
 * Tests for {@link PCMWebSocketConnection}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class PCMWebSocketConnectionTest {
    private static final String INITIALIZE = "{\"cmd\":\"INITIALIZE\",\"args\":{\"id\":\"ui-1\",\"startDialog\":true}}";

    private final List<String> events = new ArrayList<>();
    // the abort callbacks of the running dialogs
    private final List<Runnable> dialogAborts = new ArrayList<>();
    private final BundleContext bundleContext = mock(BundleContext.class);
    private final AudioDialogProvider dialogProvider = mock(AudioDialogProvider.class);
    private final ScheduledExecutorService executor = mock(ScheduledExecutorService.class);
    private @NonNullByDefault({}) PCMWebSocketAdapter adapter;

    @BeforeEach
    public void setUp() {
        when(dialogProvider.startDialog(any(), any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            dialogAborts.add(invocation.getArgument(4));
            return mock(Runnable.class);
        });
        when(bundleContext.registerService(anyString(), any(), any())).thenAnswer(invocation -> {
            events.add("register");
            boolean source = AudioSource.class.getName().equals(invocation.getArgument(0));
            ServiceRegistration<?> registration = mock(ServiceRegistration.class);
            doAnswer(unregister -> {
                events.add("unregister");
                // like the dialog manager, which stops the dialog of a source that goes away
                if (source && !dialogAborts.isEmpty()) {
                    dialogAborts.removeFirst().run();
                }
                return null;
            }).when(registration).unregister();
            return registration;
        });
        adapter = new PCMWebSocketAdapter(bundleContext, mock(AudioManager.class), dialogProvider);
    }

    @AfterEach
    public void tearDown() {
        adapter.deactivate();
    }

    @Test
    public void reconnectReplacesThePreviousConnection() {
        Session oldSession = mock(Session.class);
        PCMWebSocketConnection oldConnection = connect(oldSession);
        Session newSession = mock(Session.class);
        PCMWebSocketConnection newConnection = connect(newSession);

        assertEquals(List.of("register", "register", "unregister", "unregister", "register", "register"), events);
        // the aborted dialog doesn't close it first, so the client gets the close code that stops its reconnects
        verify(oldSession, never()).close();
        verify(oldSession).close(eq(PCMWebSocketConnection.CLOSE_REPLACED), anyString(), any());
        verifyNotClosed(newSession);
        assertSame(newConnection, adapter.getSpeakerConnection("ui-1"));

        // the old connection closing later leaves the new one alone
        oldConnection.onWebSocketClose(1000, null);
        assertEquals(6, events.size());
        assertSame(newConnection, adapter.getSpeakerConnection("ui-1"));
    }

    @Test
    public void replacedConnectionDoesNotTakeBackTheId() {
        Session oldSession = mock(Session.class);
        PCMWebSocketConnection oldConnection = connect(oldSession);
        Session newSession = mock(Session.class);
        PCMWebSocketConnection newConnection = connect(newSession);

        oldConnection.onWebSocketText(INITIALIZE);

        assertEquals(6, events.size());
        verifyNotClosed(newSession);
        assertSame(newConnection, adapter.getSpeakerConnection("ui-1"));
    }

    @Test
    public void repeatedInitializeReplacesTheOwnComponents() {
        Session session = mock(Session.class);
        PCMWebSocketConnection connection = connect(session);
        connection.onWebSocketText(INITIALIZE);

        assertEquals(List.of("register", "register", "unregister", "unregister", "register", "register"), events);
        verifyNotClosed(session);

        connection.onWebSocketClose(1000, null);
        assertEquals(List.of("register", "register", "unregister", "unregister", "register", "register", "unregister",
                "unregister"), events);
    }

    // repeated, as the order in which the adapter finds the connections varies between runs
    @RepeatedTest(10)
    public void repeatedInitializeWithTheIdOfAnotherConnectionReplacesIt() {
        Session session = mock(Session.class);
        PCMWebSocketConnection connection = connect(session);
        Session otherSession = mock(Session.class);
        PCMWebSocketConnection otherConnection = new PCMWebSocketConnection(adapter, executor);
        otherConnection.onWebSocketOpen(otherSession);
        otherConnection.onWebSocketText(INITIALIZE.replace("ui-1", "ui-2"));

        connection.onWebSocketText(INITIALIZE.replace("ui-1", "ui-2"));

        verify(otherSession).close(eq(PCMWebSocketConnection.CLOSE_REPLACED), anyString(), any());
        verifyNotClosed(session);
        assertSame(connection, adapter.getSpeakerConnection("ui-2"));
    }

    @Test
    public void repeatedInitializeKeepsTheOldIdWhileWaitingForTheAdapter() throws InterruptedException {
        PCMWebSocketConnection connection = connect(mock(Session.class));
        Thread initialize = new Thread(() -> connection.onWebSocketText(INITIALIZE.replace("ui-1", "ui-2")));
        // so a thread that never finishes can't keep the JVM alive
        initialize.setDaemon(true);
        synchronized (adapter) {
            initialize.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (initialize.getState() != Thread.State.BLOCKED) {
                if (initialize.getState() == Thread.State.TERMINATED || System.nanoTime() > deadline) {
                    fail("INITIALIZE didn't wait for the adapter");
                }
                Thread.onSpinWait();
            }
            // a connection with the old id that gets the adapter first still finds and replaces this one
            assertSame(connection, adapter.getSpeakerConnection("ui-1"));
            assertNull(adapter.getSpeakerConnection("ui-2"));
        }
        initialize.join(5000);
        assertFalse(initialize.isAlive());
        assertSame(connection, adapter.getSpeakerConnection("ui-2"));
    }

    @Test
    public void dialogAbortClosesTheConnection() {
        Session session = mock(Session.class);
        connect(session);

        // the dialog manager stops the dialog, for example because its speech-to-text service went away
        dialogAborts.removeFirst().run();

        verify(session).close();
    }

    private static void verifyNotClosed(Session session) {
        verify(session, never()).close();
        verify(session, never()).close(anyInt(), any(), any());
    }

    private PCMWebSocketConnection connect(Session session) {
        PCMWebSocketConnection connection = new PCMWebSocketConnection(adapter, executor);
        connection.onWebSocketOpen(session);
        connection.onWebSocketText(INITIALIZE);
        return connection;
    }
}
