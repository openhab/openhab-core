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
package org.openhab.core.io.websocket.event;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.net.InetSocketAddress;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.ee10.websocket.server.JettyServerUpgradeRequest;
import org.eclipse.jetty.ee10.websocket.server.JettyServerUpgradeResponse;
import org.eclipse.jetty.websocket.api.Session;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.auth.GenericUser;
import org.openhab.core.auth.Role;
import org.openhab.core.events.AbstractEvent;
import org.openhab.core.events.Event;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.items.events.ItemEventFactory;
import org.openhab.core.library.types.DecimalType;

import com.google.gson.Gson;

import jakarta.ws.rs.core.SecurityContext;

/**
 * Tests that the {@link EventWebSocketAdapter} gives each WebSocket the role of its client and serves each WebSocket
 * independently of the others.
 *
 * @author Dan Cunningham - Initial contribution
 * @author Kai Kreuzer - Add tests for failures of single connections
 */
@NonNullByDefault
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
public class EventWebSocketAdapterTest {

    private static final Event THING_ADDED_EVENT = new AbstractEvent("openhab/things/test:thing:1/added",
            "{\"configuration\":{\"password\":\"secret\"}}", null) {
        @Override
        public String getType() {
            return "ThingAddedEvent";
        }
    };
    private static final Event STATE_EVENT = ItemEventFactory.createStateEvent("item", DecimalType.ZERO, null);
    private static final Event ALICE_MESSAGE_EVENT = messageAddedEvent("alice-chat", "user:alice");
    private static final Event BOB_MESSAGE_EVENT = messageAddedEvent("bob-chat", "user:bob");
    private static final Event VISITOR_MESSAGE_EVENT = messageAddedEvent("visitor-chat", "anonymous");

    private final Gson gson = new Gson();

    private @Mock @NonNullByDefault({}) EventPublisher eventPublisher;
    private @Mock @NonNullByDefault({}) ItemRegistry itemRegistry;
    private @Mock @NonNullByDefault({}) JettyServerUpgradeRequest request;
    private @Mock @NonNullByDefault({}) JettyServerUpgradeResponse response;
    private @Mock @NonNullByDefault({}) SecurityContext securityContext;
    private @Mock @NonNullByDefault({}) Session session;
    private @Mock @NonNullByDefault({}) Session failingSession;
    private @Mock @NonNullByDefault({}) Session laterSession;

    private @NonNullByDefault({}) EventWebSocketAdapter adapter;

    @BeforeEach
    public void setup() {
        when(session.getRemoteSocketAddress()).thenReturn(new InetSocketAddress(47115));
        adapter = new EventWebSocketAdapter(eventPublisher, itemRegistry);
    }

    @Test
    public void userReceivesItemEventsOnly() {
        openWebSocket(false);

        adapter.receive(THING_ADDED_EVENT);
        verify(session, never()).sendText(any(), any());

        adapter.receive(STATE_EVENT);
        verify(session).sendText(eq(gson.toJson(new EventDTO(STATE_EVENT))), any());
    }

    @Test
    public void adminReceivesThingEvents() {
        openWebSocket(true);

        adapter.receive(THING_ADDED_EVENT);

        verify(session).sendText(eq(gson.toJson(new EventDTO(THING_ADDED_EVENT))), any());
    }

    @Test
    public void runtimeExceptionForOneConnectionDoesNotKeepEventFromOthers() {
        assertFailureOfOneConnectionIsContained(new IllegalStateException("failure"));
    }

    @Test
    public void stackOverflowErrorForOneConnectionDoesNotKeepEventFromOthers() {
        assertFailureOfOneConnectionIsContained(new StackOverflowError());
    }

    @Test
    public void failureToCloseOneConnectionDoesNotKeepEventsFromOthers() {
        when(failingSession.getRemoteSocketAddress()).thenReturn(new InetSocketAddress(47116));
        when(laterSession.getRemoteSocketAddress()).thenReturn(new InetSocketAddress(47117));
        doThrow(new IllegalStateException("failure")).when(failingSession).sendText(any(), any());
        doThrow(new IllegalStateException("broken session")).when(failingSession).close();
        openWebSocket(false);
        openWebSocket(false, failingSession);
        openWebSocket(false, laterSession);
        String stateEvent = gson.toJson(new EventDTO(STATE_EVENT));

        adapter.receive(STATE_EVENT);

        verify(laterSession).sendText(eq(stateEvent), any());
        verify(failingSession).close();

        adapter.receive(STATE_EVENT);

        verify(session, times(2)).sendText(eq(stateEvent), any());
        verify(laterSession, times(2)).sendText(eq(stateEvent), any());
        verify(failingSession).sendText(any(), any());
        verify(failingSession).close();
    }

    private void assertFailureOfOneConnectionIsContained(Throwable failure) {
        when(failingSession.getRemoteSocketAddress()).thenReturn(new InetSocketAddress(47116));
        when(laterSession.getRemoteSocketAddress()).thenReturn(new InetSocketAddress(47117));
        doThrow(failure).when(failingSession).sendText(any(), any());
        // the WebSockets are served in the order in which they were opened
        openWebSocket(false);
        openWebSocket(false, failingSession);
        openWebSocket(false, laterSession);
        String stateEvent = gson.toJson(new EventDTO(STATE_EVENT));

        adapter.receive(STATE_EVENT);

        verify(session).sendText(eq(stateEvent), any());
        verify(laterSession).sendText(eq(stateEvent), any());
        verify(failingSession).close();

        adapter.receive(STATE_EVENT);

        verify(session, times(2)).sendText(eq(stateEvent), any());
        verify(laterSession, times(2)).sendText(eq(stateEvent), any());
        verify(failingSession).sendText(any(), any());
    }

    @Test
    public void userReceivesOnlyEventsOfOwnConversation() {
        openWebSocketAs("alice");

        adapter.receive(BOB_MESSAGE_EVENT);
        verify(session, never()).sendText(any(), any());

        adapter.receive(ALICE_MESSAGE_EVENT);
        verify(session).sendText(eq(gson.toJson(new EventDTO(ALICE_MESSAGE_EVENT))), any());
    }

    @Test
    public void clientWithoutCredentialsReceivesOnlyEventsOfConversationsWithoutCredentials() {
        openWebSocketAs(null);

        adapter.receive(ALICE_MESSAGE_EVENT);
        verify(session, never()).sendText(any(), any());

        adapter.receive(VISITOR_MESSAGE_EVENT);
        verify(session).sendText(eq(gson.toJson(new EventDTO(VISITOR_MESSAGE_EVENT))), any());
    }

    private void openWebSocket(boolean admin) {
        openWebSocket(admin, null, session);
    }

    private void openWebSocket(boolean admin, Session webSocketSession) {
        openWebSocket(admin, null, webSocketSession);
    }

    private void openWebSocketAs(@Nullable String userName) {
        openWebSocket(false, userName, session);
    }

    private void openWebSocket(boolean admin, @Nullable String userName, Session webSocketSession) {
        when(securityContext.isUserInRole(Role.ADMIN)).thenReturn(admin);
        when(securityContext.getUserPrincipal()).thenReturn(userName != null ? new GenericUser(userName) : null);
        EventWebSocket webSocket = (EventWebSocket) Objects
                .requireNonNull(adapter.createWebSocket(request, response, securityContext));
        webSocket.onOpen(webSocketSession);
    }

    private static Event messageAddedEvent(String conversationId, String owner) {
        return new AbstractEvent("openhab/conversations/" + conversationId + "/messageadded",
                "{\"conversationId\":\"" + conversationId + "\",\"owner\":\"" + owner + "\",\"text\":\"secret\"}",
                null) {
            @Override
            public String getType() {
                return "ConversationMessageAddedEvent";
            }
        };
    }
}
