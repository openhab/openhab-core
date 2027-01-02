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
import org.eclipse.jdt.annotation.Nullable;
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

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

/**
 * Decides which events the event streams, SSE and the event WebSocket, send to a client.
 * <p>
 * Administrators receive every event. Other clients only receive the event types listed here. Many events carry data
 * that the REST API only gives to administrators, such as the configuration of Things or the scripts of rules, so event
 * types that are not listed, including new ones and those of add-ons, are not sent to them. Events of a chat
 * conversation are only sent to the user who owns it, or to every client if it belongs to the clients without
 * credentials.
 * <p>
 * The list may change between releases, so call {@link #mayReceive(Event, boolean, String)} instead of copying it.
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
            // The UIs play web audio for every user. This event class is in a bundle that this one does not depend on.
            "PlayURLEvent", //
            // Automation tools outside openHAB listen for button presses, and the event carries no configuration.
            "ChannelTriggeredEvent");

    // The Main UI chat shows the messages of its conversation from these events. Their payload has the owner of the
    // conversation in its "owner" field: "user:" followed by the user name, "anonymous" for the clients without
    // credentials, or "none". These event classes are in a bundle that this one does not depend on.
    private static final Set<String> CONVERSATION_EVENT_TYPES = Set.of("ConversationCreatedEvent",
            "ConversationRemovedEvent", "ConversationMessageAddedEvent", "ConversationMessagesRemovedEvent");
    private static final String ANONYMOUS_OWNER = "anonymous";
    private static final String USER_OWNER_PREFIX = "user:";

    private EventStreamAccess() {
    }

    /**
     * Checks whether a client may receive an event.
     *
     * @param event the event
     * @param admin whether the client has the administrator role
     * @param userName the user name of the client, or null if it sent no credentials
     * @return true if the event may be sent to the client
     */
    public static boolean mayReceive(Event event, boolean admin, @Nullable String userName) {
        if (admin) {
            return true;
        }
        if (CONVERSATION_EVENT_TYPES.contains(event.getType())) {
            JsonObject payload = parseObject(event.getPayload());
            if (payload == null || !(payload.get("owner") instanceof JsonPrimitive owner) || !owner.isString()) {
                return false;
            }
            String text = owner.getAsString();
            return ANONYMOUS_OWNER.equals(text) || userName != null && (USER_OWNER_PREFIX + userName).equals(text);
        }
        return USER_EVENT_TYPES.contains(event.getType());
    }

    private static @Nullable JsonObject parseObject(String payload) {
        try {
            return JsonParser.parseString(payload) instanceof JsonObject object ? object : null;
        } catch (JsonParseException e) {
            // A payload that is not JSON names no owner.
            return null;
        }
    }
}
