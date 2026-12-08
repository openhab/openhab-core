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
 * Tests that the {@link EventWebSocketAdapter} gives each WebSocket the role of its client.
 *
 * @author Dan Cunningham - Initial contribution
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

    private final Gson gson = new Gson();

    private @Mock @NonNullByDefault({}) EventPublisher eventPublisher;
    private @Mock @NonNullByDefault({}) ItemRegistry itemRegistry;
    private @Mock @NonNullByDefault({}) JettyServerUpgradeRequest request;
    private @Mock @NonNullByDefault({}) JettyServerUpgradeResponse response;
    private @Mock @NonNullByDefault({}) SecurityContext securityContext;
    private @Mock @NonNullByDefault({}) Session session;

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

    private void openWebSocket(boolean admin) {
        when(securityContext.isUserInRole(Role.ADMIN)).thenReturn(admin);
        EventWebSocket webSocket = (EventWebSocket) Objects
                .requireNonNull(adapter.createWebSocket(request, response, securityContext));
        webSocket.onOpen(session);
    }
}
