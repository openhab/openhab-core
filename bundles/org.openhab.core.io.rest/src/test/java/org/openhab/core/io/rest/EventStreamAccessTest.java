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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openhab.core.events.AbstractEvent;
import org.openhab.core.events.Event;

/**
 * Tests {@link EventStreamAccess}. The allowed event types are grouped by the client that needs them, so a test that
 * fails names what would break.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class EventStreamAccessTest {

    @ParameterizedTest
    @ValueSource(strings = { "ItemCommandEvent", "PlayURLEvent" })
    public void userReceivesEventsMainUiNeedsOnEveryPage(String eventType) {
        assertReceivedByEveryone(eventType);
    }

    @ParameterizedTest
    @ValueSource(strings = { "ConversationCreatedEvent", "ConversationRemovedEvent", "ConversationMessageAddedEvent",
            "ConversationMessagesRemovedEvent" })
    public void onlyOwnerAndAdminReceiveEventsOfConversation(String eventType) {
        Event event = event(eventType, "{\"conversationId\":\"chat\",\"owner\":\"user:alice\",\"text\":\"secret\"}");

        assertTrue(EventStreamAccess.mayReceive(event, false, "alice"));
        assertFalse(EventStreamAccess.mayReceive(event, false, "bob"));
        assertFalse(EventStreamAccess.mayReceive(event, false, null));
        assertTrue(EventStreamAccess.mayReceive(event, true, "admin"));
    }

    @ParameterizedTest
    @ValueSource(strings = { "ConversationCreatedEvent", "ConversationRemovedEvent", "ConversationMessageAddedEvent",
            "ConversationMessagesRemovedEvent" })
    public void everyClientReceivesEventsOfConversationOfClientsWithoutCredentials(String eventType) {
        Event event = event(eventType, "{\"conversationId\":\"chat\",\"owner\":\"anonymous\",\"text\":\"hello\"}");

        assertTrue(EventStreamAccess.mayReceive(event, false, null));
        assertTrue(EventStreamAccess.mayReceive(event, false, "alice"));
        assertTrue(EventStreamAccess.mayReceive(event, true, "admin"));
    }

    @ParameterizedTest
    @ValueSource(strings = { "user:anonymous", "user:none", "user:a:b" })
    public void userWithNameOfOtherOwnerFormReceivesOnlyOwnConversation(String owner) {
        Event event = event("ConversationMessageAddedEvent", "{\"owner\":\"" + owner + "\"}");

        assertTrue(EventStreamAccess.mayReceive(event, false, owner.substring("user:".length())));
        assertFalse(EventStreamAccess.mayReceive(event, false, "alice"));
        assertFalse(EventStreamAccess.mayReceive(event, false, null));
    }

    @ParameterizedTest
    @ValueSource(strings = { "{\"conversationId\":\"chat\",\"owner\":\"none\",\"text\":\"secret\"}",
            "{\"conversationId\":\"chat\",\"text\":\"secret\"}", "{\"conversationId\":\"chat\",\"owner\":null}",
            "{\"owner\":{\"name\":\"alice\"}}", "{\"owner\":123}", "{\"owner\":true}", "{\"owner\":[\"anonymous\"]}",
            "[\"alice\"]", "not json", "{\"owner\":\"alice\"}", "{\"owner\":\"Anonymous\"}",
            "{\"owner\":\"anonymous \"}", "{\"owner\":\"User:alice\"}", "{\"owner\":\"user:\"}", "{\"anonymous\":true}",
            "{\"owner\":null,\"anonymous\":true}", "[{\"owner\":\"anonymous\"}]" })
    public void onlyAdminReceivesEventsOfConversationWithoutOwner(String payload) {
        Event event = event("ConversationMessageAddedEvent", payload);

        assertFalse(EventStreamAccess.mayReceive(event, false, "alice"));
        assertFalse(EventStreamAccess.mayReceive(event, false, "none"));
        assertFalse(EventStreamAccess.mayReceive(event, false, "123"));
        assertFalse(EventStreamAccess.mayReceive(event, false, "true"));
        assertFalse(EventStreamAccess.mayReceive(event, false, null));
        assertTrue(EventStreamAccess.mayReceive(event, true, "admin"));
    }

    @ParameterizedTest
    @ValueSource(strings = { "PlayURLEvent" })
    public void userReceivesEventsBasicUiNeeds(String eventType) {
        assertReceivedByEveryone(eventType);
    }

    @ParameterizedTest
    @ValueSource(strings = { "ItemStateChangedEvent", "GroupItemStateChangedEvent", "PlayURLEvent" })
    public void userReceivesEventsHabpanelNeeds(String eventType) {
        assertReceivedByEveryone(eventType);
    }

    @ParameterizedTest
    @ValueSource(strings = { "ItemAddedEvent", "ItemUpdatedEvent", "ItemRemovedEvent", "ItemStateChangedEvent",
            "GroupItemStateChangedEvent" })
    public void userReceivesEventsHabotNeeds(String eventType) {
        assertReceivedByEveryone(eventType);
    }

    @ParameterizedTest
    @ValueSource(strings = { "ItemCommandEvent" })
    public void userReceivesEventsAndroidAppNeeds(String eventType) {
        assertReceivedByEveryone(eventType);
    }

    @ParameterizedTest
    @ValueSource(strings = { "ItemStateEvent", "ItemStatePredictedEvent", "ItemStateUpdatedEvent",
            "GroupStateUpdatedEvent", "ItemTimeSeriesEvent", "ItemTimeSeriesUpdatedEvent" })
    public void userReceivesOtherItemEventsLikeTheRestApiGives(String eventType) {
        assertReceivedByEveryone(eventType);
    }

    /**
     * Automation tools outside openHAB, such as other rules engines, listen for button presses. The event carries no
     * configuration.
     */
    @ParameterizedTest
    @ValueSource(strings = { "ChannelTriggeredEvent" })
    public void userReceivesChannelTriggersAutomationToolsNeed(String eventType) {
        assertReceivedByEveryone(eventType);
    }

    @ParameterizedTest
    @ValueSource(strings = { "ThingAddedEvent", "ThingUpdatedEvent", "ThingRemovedEvent", "ThingStatusInfoEvent",
            "ThingStatusInfoChangedEvent", "RuleAddedEvent", "RuleUpdatedEvent", "InboxAddedEvent",
            "ItemChannelLinkAddedEvent", "ConfigStatusInfoEvent", "ChannelDescriptionChangedEvent", "AddonEvent",
            "SomeFutureEvent" })
    public void onlyAdminReceivesOtherEvents(String eventType) {
        Event event = event(eventType, "{}");

        assertFalse(EventStreamAccess.mayReceive(event, false, "alice"));
        assertTrue(EventStreamAccess.mayReceive(event, true, "admin"));
    }

    private void assertReceivedByEveryone(String eventType) {
        Event event = event(eventType, "{}");

        assertTrue(EventStreamAccess.mayReceive(event, false, null));
        assertTrue(EventStreamAccess.mayReceive(event, false, "alice"));
        assertTrue(EventStreamAccess.mayReceive(event, true, "admin"));
    }

    private static Event event(String type, String payload) {
        return new AbstractEvent("openhab/test", payload, null) {
            @Override
            public String getType() {
                return type;
            }
        };
    }
}
