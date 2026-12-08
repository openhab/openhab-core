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

import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.events.Event;
import org.openhab.core.items.events.GroupItemStateChangedEvent;
import org.openhab.core.items.events.GroupStateUpdatedEvent;
import org.openhab.core.items.events.ItemAddedEvent;
import org.openhab.core.items.events.ItemCommandEvent;
import org.openhab.core.items.events.ItemRemovedEvent;
import org.openhab.core.items.events.ItemStateChangedEvent;
import org.openhab.core.items.events.ItemStateEvent;
import org.openhab.core.items.events.ItemStatePredictedEvent;
import org.openhab.core.items.events.ItemStateUpdatedEvent;
import org.openhab.core.items.events.ItemTimeSeriesEvent;
import org.openhab.core.items.events.ItemTimeSeriesUpdatedEvent;
import org.openhab.core.items.events.ItemUpdatedEvent;

/**
 * Decides which events the event streams, SSE and the event WebSocket, send to a client.
 * <p>
 * Administrators receive every event. Other clients only receive the event types listed here. Many events carry data
 * that the REST API only gives to administrators, such as the configuration of Things or the scripts of rules, so event
 * types that are not listed, including new ones and those of add-ons, are not sent to them.
 * <p>
 * The list may change between releases, so call {@link #mayReceive(String, boolean)} instead of copying it.
 *
 * @author Dan Cunningham - Initial contribution
 * @since 5.3.0
 */
@NonNullByDefault
public final class EventStreamAccess {

    private static final Set<String> USER_EVENT_TYPES = Set.of( //
            ItemAddedEvent.TYPE, ItemRemovedEvent.TYPE, ItemUpdatedEvent.TYPE, //
            ItemCommandEvent.TYPE, ItemStateEvent.TYPE, ItemStatePredictedEvent.TYPE, ItemStateUpdatedEvent.TYPE,
            ItemStateChangedEvent.TYPE, GroupItemStateChangedEvent.TYPE, GroupStateUpdatedEvent.TYPE,
            ItemTimeSeriesEvent.TYPE, ItemTimeSeriesUpdatedEvent.TYPE, //
            // The UIs play web audio for every user, and the Main UI chat is open to every user, as are conversations
            // in the REST API. These event classes are in bundles that this one does not depend on.
            "PlayURLEvent", "ConversationCreatedEvent", "ConversationRemovedEvent", "ConversationMessageAddedEvent",
            "ConversationMessagesRemovedEvent", //
            // Automation tools outside openHAB listen for button presses, and the event carries no configuration.
            "ChannelTriggeredEvent");

    private EventStreamAccess() {
    }

    /**
     * Checks whether a client may receive events of the given type.
     *
     * @param eventType the type of the event, see {@link Event#getType()}
     * @param admin whether the client has the administrator role
     * @return true if the event may be sent to the client
     */
    public static boolean mayReceive(String eventType, boolean admin) {
        return admin || USER_EVENT_TYPES.contains(eventType);
    }
}
