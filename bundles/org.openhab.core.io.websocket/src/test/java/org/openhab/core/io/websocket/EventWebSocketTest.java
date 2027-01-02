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
package org.openhab.core.io.websocket;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.openhab.core.io.websocket.event.EventWebSocket.WEBSOCKET_EVENT_TYPE;
import static org.openhab.core.io.websocket.event.EventWebSocket.WEBSOCKET_TOPIC_PREFIX;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.StatusCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.events.AbstractEvent;
import org.openhab.core.events.Event;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.io.websocket.event.EventDTO;
import org.openhab.core.io.websocket.event.EventWebSocket;
import org.openhab.core.io.websocket.event.EventWebSocketAdapter;
import org.openhab.core.io.websocket.event.ItemEventUtility;
import org.openhab.core.items.ItemNotFoundException;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.items.events.ItemEventFactory;
import org.openhab.core.library.items.NumberItem;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.types.TimeSeries;

import com.google.gson.Gson;

/**
 * The {@link EventWebSocketTest} contains tests for the {@link EventWebSocket}
 *
 * @author Jan N. Klug - Initial contribution
 * @author Florian Hotze - Add topic filter tests
 * @author Dan Cunningham - Add tests for clients without the administrator role
 * @author Kai Kreuzer - Add tests for expensive, unsupported and too large topic filters
 */
@NonNullByDefault
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
public class EventWebSocketTest {
    private static final String REMOTE_WEBSOCKET_IMPLEMENTATION = "fooWebsocket";

    private static final String TEST_ITEM_NAME = "testItem";
    private static final String REX_TEST_ITEM_NAME = "rexTestItem";
    private static final NumberItem TEST_ITEM = new NumberItem(TEST_ITEM_NAME);
    private static final String THING_ADDED_EVENT = "ThingAddedEvent";
    private static final String THING_ADDED_PAYLOAD = "{\"configuration\":{\"password\":\"secret\"}}";
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final String INVALID_TOPIC_EXPRESSION = "Invalid topic expression in topic filter WebSocketEvent";
    private static final String TOPIC_FILTER_TOO_LARGE = INVALID_TOPIC_EXPRESSION
            + ": at most 100 expressions with up to 1000 characters each and 10000 characters in total are supported";
    private static final String BRANCHING_EXPRESSIONS_TOO_LONG = INVALID_TOPIC_EXPRESSION
            + ": expressions with wildcards, quantifiers or alternations are supported with up to 1000 characters in total, counted as regular expressions";

    private Gson gson = new Gson();

    private @Mock @NonNullByDefault({}) EventWebSocketAdapter servlet;
    private @Mock @NonNullByDefault({}) ItemRegistry itemRegistry;
    private @Mock @NonNullByDefault({}) EventPublisher eventPublisher;
    private @Mock @NonNullByDefault({}) Session session;

    private @NonNullByDefault({}) ItemEventUtility itemEventUtility;
    private @NonNullByDefault({}) EventWebSocket eventWebSocket;

    @BeforeEach
    public void setup() throws ItemNotFoundException {
        itemEventUtility = new ItemEventUtility(gson, itemRegistry);
        eventWebSocket = new EventWebSocket(gson, servlet, itemEventUtility, eventPublisher, false, null);

        when(session.getRemoteSocketAddress()).thenReturn(new InetSocketAddress(47115));

        when(itemRegistry.getItem(eq(TEST_ITEM_NAME))).thenReturn(TEST_ITEM);

        eventWebSocket.onOpen(session);
        verify(servlet).registerListener(eventWebSocket);
    }

    @Test
    public void listenerCorrectlyUnregisteredOnClose() {
        eventWebSocket.onClose(StatusCode.NORMAL, "Normal close.");

        verify(servlet).unregisterListener(eventWebSocket);
    }

    @Test
    public void sessionClosesOnErrorAndOnCloseCalled() {
        eventWebSocket.onError(session, new IllegalStateException());

        verify(session).close();
        verify(servlet).unregisterListener(eventWebSocket);
    }

    @Test
    public void stateEventWithIdFromWebsocketIsPublishedAndConfirmed() throws IOException {
        Event expectedEvent = ItemEventFactory.createStateEvent(TEST_ITEM_NAME, DecimalType.ZERO,
                REMOTE_WEBSOCKET_IMPLEMENTATION);
        EventDTO eventDTO = new EventDTO(expectedEvent);
        eventDTO.eventId = "id-1";
        EventDTO expectedResponse = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "response/success", "",
                null, eventDTO.eventId);

        assertEventProcessing(eventDTO, expectedEvent, expectedResponse);
    }

    @Test
    public void stateEventWithoutIdFromWebsocketIsPublished() throws IOException {
        Event expectedEvent = ItemEventFactory.createStateEvent(TEST_ITEM_NAME, DecimalType.ZERO,
                REMOTE_WEBSOCKET_IMPLEMENTATION);
        EventDTO eventDTO = new EventDTO(expectedEvent);

        assertEventProcessing(eventDTO, expectedEvent, null);
    }

    @Test
    public void commandEventWithIdFromWebsocketIsPublishedAndConfirmed() throws IOException {
        Event expectedEvent = ItemEventFactory.createCommandEvent(TEST_ITEM_NAME, DecimalType.ZERO,
                REMOTE_WEBSOCKET_IMPLEMENTATION);

        EventDTO eventDTO = new EventDTO(expectedEvent);
        eventDTO.eventId = "id-1";
        EventDTO expectedResponse = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "response/success", "",
                null, eventDTO.eventId);

        assertEventProcessing(eventDTO, expectedEvent, expectedResponse);
    }

    @Test
    public void commandEventWithoutIdFromWebsocketIsPublished() throws IOException {
        Event expectedEvent = ItemEventFactory.createCommandEvent(TEST_ITEM_NAME, DecimalType.ZERO,
                REMOTE_WEBSOCKET_IMPLEMENTATION);

        EventDTO eventDTO = new EventDTO(expectedEvent);
        assertEventProcessing(eventDTO, expectedEvent, null);
    }

    @Test
    public void timeSeriesEventFromUserNotPublishedAndResponseSent() throws IOException {
        Event timeSeriesEvent = ItemEventFactory.createTimeSeriesEvent(TEST_ITEM_NAME, createTimeSeries(),
                REMOTE_WEBSOCKET_IMPLEMENTATION);
        EventDTO eventDTO = new EventDTO(timeSeriesEvent);
        eventDTO.eventId = "id-1";
        EventDTO expectedResponse = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "response/failed",
                "Processing error: ItemTimeSeriesEvent requires the administrator role.", null, eventDTO.eventId);

        assertEventProcessing(eventDTO, null, expectedResponse);
    }

    @Test
    public void timeSeriesEventFromAdminIsPublishedAndConfirmed() throws IOException {
        eventWebSocket = openWebSocket(true);
        Event expectedEvent = ItemEventFactory.createTimeSeriesEvent(TEST_ITEM_NAME, createTimeSeries(),
                REMOTE_WEBSOCKET_IMPLEMENTATION);
        EventDTO eventDTO = new EventDTO(expectedEvent);
        eventDTO.eventId = "id-1";
        EventDTO expectedResponse = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "response/success", "",
                null, eventDTO.eventId);

        assertEventProcessing(eventDTO, expectedEvent, expectedResponse);
    }

    @Test
    public void illegalStateEventNotPublishedAndResponseSent() throws IOException {
        Event expectedEvent = ItemEventFactory.createStateEvent(TEST_ITEM_NAME, DecimalType.ZERO,
                REMOTE_WEBSOCKET_IMPLEMENTATION);

        EventDTO eventDTO = new EventDTO(expectedEvent);
        eventDTO.payload = "";

        EventDTO expectedResponse = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "response/failed",
                "Processing error: Failed to deserialize payload \u0027\u0027.", null, null);

        assertEventProcessing(eventDTO, null, expectedResponse);
    }

    @Test
    public void illegalCommandEventNotPublishedAndResponseSent() throws IOException {
        Event expectedEvent = ItemEventFactory.createCommandEvent(TEST_ITEM_NAME, DecimalType.ZERO,
                REMOTE_WEBSOCKET_IMPLEMENTATION);

        EventDTO eventDTO = new EventDTO(expectedEvent);
        eventDTO.eventId = "id-1";
        eventDTO.topic = "";

        EventDTO expectedResponse = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "response/failed",
                "Processing error: Topic must follow the format {namespace}/{entityType}/{entity}/{action}.", null,
                eventDTO.eventId);

        assertEventProcessing(eventDTO, null, expectedResponse);
    }

    @Test
    public void heartBeat() throws IOException {
        EventDTO eventDTO = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "heartbeat", "PING", null,
                null);
        EventDTO expectedResponse = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "heartbeat", "PONG",
                null, null);

        assertEventProcessing(eventDTO, null, expectedResponse);
    }

    @Test
    public void eventFromBusSent() throws IOException {
        Event event = ItemEventFactory.createCommandEvent(TEST_ITEM_NAME, DecimalType.ZERO,
                REMOTE_WEBSOCKET_IMPLEMENTATION);

        eventWebSocket.processEvent(event);
        EventDTO eventDTO = new EventDTO(event);

        verify(session).sendText(eq(gson.toJson(eventDTO)), any());
    }

    @Test
    public void thingAndUnknownEventsFromBusNotSentToUser() throws IOException {
        eventWebSocket
                .processEvent(createEvent(THING_ADDED_EVENT, "openhab/things/test:thing:1/added", THING_ADDED_PAYLOAD));
        eventWebSocket.processEvent(createEvent("SomeFutureEvent", "openhab/future/1/added", "{}"));

        verify(session, never()).sendText(any(), any());
    }

    @Test
    public void thingEventFromBusSentToAdmin() throws IOException {
        EventWebSocket adminWebSocket = openWebSocket(true);
        Event event = createEvent(THING_ADDED_EVENT, "openhab/things/test:thing:1/added", THING_ADDED_PAYLOAD);

        adminWebSocket.processEvent(event);

        verify(session).sendText(eq(gson.toJson(new EventDTO(event))), any());
    }

    @Test
    public void actorsRemovedFromSourceForUser() throws IOException {
        Event event = ItemEventFactory.createCommandEvent(TEST_ITEM_NAME, DecimalType.ZERO,
                "org.openhab.ui=>org.openhab.core.io.rest$alice=>org.openhab.core.thing$binding:type:id:channel");
        EventDTO expectedEventDTO = new EventDTO(event);
        expectedEventDTO.source = "org.openhab.ui=>org.openhab.core.io.rest=>org.openhab.core.thing";

        eventWebSocket.processEvent(event);

        verify(session).sendText(eq(gson.toJson(expectedEventDTO)), any());
    }

    @Test
    public void actorsKeptInSourceForAdmin() throws IOException {
        EventWebSocket adminWebSocket = openWebSocket(true);
        Event event = ItemEventFactory.createCommandEvent(TEST_ITEM_NAME, DecimalType.ZERO,
                "org.openhab.core.io.rest$alice");

        adminWebSocket.processEvent(event);

        verify(session).sendText(eq(gson.toJson(new EventDTO(event))), any());
    }

    @Test
    public void sourceFilterOfUserStillHidesOwnEventsWithActor() throws IOException {
        String source = REMOTE_WEBSOCKET_IMPLEMENTATION + "$abc";
        setSourceFilter(eventWebSocket, source);

        eventWebSocket.processEvent(ItemEventFactory.createStateEvent(TEST_ITEM_NAME, DecimalType.ZERO, source));

        verify(session, never()).sendText(any(), any());
    }

    @Test
    public void sourceFilterOfUserIgnoresActors() throws IOException {
        setSourceFilter(eventWebSocket, "org.openhab.core.io.rest$alice");

        eventWebSocket.processEvent(ItemEventFactory.createCommandEvent(TEST_ITEM_NAME, DecimalType.ZERO,
                "org.openhab.core.io.rest$alice"));
        eventWebSocket.processEvent(ItemEventFactory.createCommandEvent(TEST_ITEM_NAME, new DecimalType(1),
                "org.openhab.core.io.rest$bob"));

        verify(session, never()).sendText(any(), any());
    }

    @Test
    public void sourceFilterOfAdminComparesFullSource() throws IOException {
        EventWebSocket adminWebSocket = openWebSocket(true);
        setSourceFilter(adminWebSocket, "org.openhab.core.io.rest$alice");

        adminWebSocket.processEvent(ItemEventFactory.createCommandEvent(TEST_ITEM_NAME, DecimalType.ZERO,
                "org.openhab.core.io.rest$alice"));
        Event fromBob = ItemEventFactory.createCommandEvent(TEST_ITEM_NAME, new DecimalType(1),
                "org.openhab.core.io.rest$bob");
        adminWebSocket.processEvent(fromBob);

        verify(session).sendText(any(), any());
        verify(session).sendText(eq(gson.toJson(new EventDTO(fromBob))), any());
    }

    @Test
    public void eventFromBusFilterType() throws IOException {
        EventDTO eventDTO = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "filter/type",
                "[\"ItemCommandEvent\"]", null, null);
        EventDTO responseEventDTO = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "filter/type",
                eventDTO.payload, null, null);
        eventWebSocket.onText(gson.toJson(eventDTO));
        verify(session).sendText(eq(gson.toJson(responseEventDTO)), any());

        // subscribed type is sent
        Event event = ItemEventFactory.createCommandEvent(TEST_ITEM_NAME, DecimalType.ZERO,
                REMOTE_WEBSOCKET_IMPLEMENTATION);
        eventWebSocket.processEvent(event);
        verify(session).sendText(eq(gson.toJson(new EventDTO(event))), any());

        // not subscribed event not sent
        event = ItemEventFactory.createStateEvent(TEST_ITEM_NAME, DecimalType.ZERO, REMOTE_WEBSOCKET_IMPLEMENTATION);
        eventWebSocket.processEvent(event);
        verify(session, times(2)).sendText(any(), any());
    }

    @Test
    public void eventFromBusFilterSource() throws IOException {
        EventDTO eventDTO = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "filter/source",
                "[\"" + REMOTE_WEBSOCKET_IMPLEMENTATION + "\"]", null, null);
        EventDTO responseEventDTO = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "filter/source",
                eventDTO.payload, null, null);
        eventWebSocket.onText(gson.toJson(eventDTO));
        verify(session).sendText(eq(gson.toJson(responseEventDTO)), any());

        // non-matching is sent
        Event event = ItemEventFactory.createCommandEvent(TEST_ITEM_NAME, DecimalType.ZERO);
        eventWebSocket.processEvent(event);
        verify(session).sendText(eq(gson.toJson(new EventDTO(event))), any());

        // matching is not sent
        event = ItemEventFactory.createStateEvent(TEST_ITEM_NAME, DecimalType.ZERO, REMOTE_WEBSOCKET_IMPLEMENTATION);
        eventWebSocket.processEvent(event);
        verify(session, times(2)).sendText(any(), any());
    }

    @Test
    public void eventFromBusFilterIncludeTopic() throws IOException {
        EventDTO eventDTO = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "filter/topic",
                // topic filters defined:
                // - openhab/items/{TEST_ITEM_NAME}/command => a single topic
                // - openhab/items/*/statechanged => wildcard => matches ItemStateChangedEvent &
                // GroupItemStateChangedEvent for all Items
                // - openhab/items/rex[^/]*/state => RegEx => matches ItemStateEvent for all Items starting with "rex"
                "[\"openhab/items/" + TEST_ITEM_NAME + "/command\", " + //
                        "\"openhab/items/*/statechanged\", " + //
                        "\"openhab/items/rex[^/]*/state\"]",
                null, null);
        EventDTO responseEventDTO = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "filter/topic",
                eventDTO.payload, null, null);
        eventWebSocket.onText(gson.toJson(eventDTO));
        verify(session).sendText(eq(gson.toJson(responseEventDTO)), any());
        clearInvocations(session);

        // subscribed topics are sent
        Event event = ItemEventFactory.createCommandEvent(TEST_ITEM_NAME, DecimalType.ZERO,
                REMOTE_WEBSOCKET_IMPLEMENTATION);
        eventWebSocket.processEvent(event);
        verify(session).sendText(eq(gson.toJson(new EventDTO(event))), any());

        event = ItemEventFactory.createStateChangedEvent(TEST_ITEM_NAME, DecimalType.ZERO, DecimalType.ZERO, null,
                null);
        eventWebSocket.processEvent(event);
        verify(session).sendText(eq(gson.toJson(new EventDTO(event))), any());

        event = ItemEventFactory.createStateEvent(REX_TEST_ITEM_NAME, DecimalType.ZERO,
                REMOTE_WEBSOCKET_IMPLEMENTATION);
        eventWebSocket.processEvent(event);
        verify(session).sendText(eq(gson.toJson(new EventDTO(event))), any());

        clearInvocations(session);

        // not subscribed topics are not sent
        event = ItemEventFactory.createCommandEvent(REX_TEST_ITEM_NAME, DecimalType.ZERO,
                REMOTE_WEBSOCKET_IMPLEMENTATION);
        eventWebSocket.processEvent(event);
        verify(session, never()).sendText(any(), any());

        event = ItemEventFactory.createStateEvent(TEST_ITEM_NAME, DecimalType.ZERO, REMOTE_WEBSOCKET_IMPLEMENTATION);
        eventWebSocket.processEvent(event);
        verify(session, never()).sendText(any(), any());
    }

    @Test
    public void eventFromBusFilterExcludeTopic() throws IOException {
        EventDTO eventDTO = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "filter/topic",
                // topic filters defined:
                // - !openhab/items/{TEST_ITEM_NAME}/command => a single topic
                // - !openhab/items/rex[^/]*/state => RegEx => matches ItemStateEvent for all Items starting with "rex"
                "[\"!openhab/items/" + TEST_ITEM_NAME + "/command\", \"!openhab/items/rex[^/]*/state\"]", null, null);
        EventDTO responseEventDTO = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "filter/topic",
                eventDTO.payload, null, null);
        eventWebSocket.onText(gson.toJson(eventDTO));
        verify(session).sendText(eq(gson.toJson(responseEventDTO)), any());
        clearInvocations(session);

        // excluded topics are not sent
        Event event = ItemEventFactory.createCommandEvent(TEST_ITEM_NAME, DecimalType.ZERO,
                REMOTE_WEBSOCKET_IMPLEMENTATION);
        eventWebSocket.processEvent(event);
        verify(session, never()).sendText(any(), any());

        event = ItemEventFactory.createStateEvent(REX_TEST_ITEM_NAME, DecimalType.ZERO,
                REMOTE_WEBSOCKET_IMPLEMENTATION);
        eventWebSocket.processEvent(event);
        verify(session, never()).sendText(any(), any());

        // not excluded topics are sent
        event = ItemEventFactory.createCommandEvent(REX_TEST_ITEM_NAME, DecimalType.ZERO,
                REMOTE_WEBSOCKET_IMPLEMENTATION);
        eventWebSocket.processEvent(event);
        verify(session).sendText(eq(gson.toJson(new EventDTO(event))), any());

        event = ItemEventFactory.createStateChangedEvent(TEST_ITEM_NAME, DecimalType.ZERO, DecimalType.ZERO, null,
                null);
        eventWebSocket.processEvent(event);
        verify(session).sendText(eq(gson.toJson(new EventDTO(event))), any());

        event = ItemEventFactory.createStateEvent(TEST_ITEM_NAME, DecimalType.ZERO, REMOTE_WEBSOCKET_IMPLEMENTATION);
        eventWebSocket.processEvent(event);
        verify(session).sendText(eq(gson.toJson(new EventDTO(event))), any());

        event = ItemEventFactory.createStateEvent("anotherItem", DecimalType.ZERO, REMOTE_WEBSOCKET_IMPLEMENTATION);
        eventWebSocket.processEvent(event);
        verify(session).sendText(eq(gson.toJson(new EventDTO(event))), any());
    }

    @Test
    public void eventFromBusFilterIncludeAndExcludeTopic() throws IOException {
        EventDTO eventDTO = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "filter/topic",
                "[\"openhab/items/*/*\", \"!openhab/items/*/command\"]", null, null);
        EventDTO responseEventDTO = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "filter/topic",
                eventDTO.payload, null, null);
        eventWebSocket.onText(gson.toJson(eventDTO));
        verify(session).sendText(eq(gson.toJson(responseEventDTO)), any());
        clearInvocations(session);

        // included topics are sent
        Event event = ItemEventFactory.createStateChangedEvent(TEST_ITEM_NAME, DecimalType.ZERO, DecimalType.ZERO, null,
                null);
        eventWebSocket.processEvent(event);
        verify(session).sendText(eq(gson.toJson(new EventDTO(event))), any());

        event = ItemEventFactory.createStateEvent(TEST_ITEM_NAME, DecimalType.ZERO, REMOTE_WEBSOCKET_IMPLEMENTATION);
        eventWebSocket.processEvent(event);
        verify(session).sendText(eq(gson.toJson(new EventDTO(event))), any());

        // excluded sub-topics are not sent
        event = ItemEventFactory.createCommandEvent(TEST_ITEM_NAME, DecimalType.ZERO, REMOTE_WEBSOCKET_IMPLEMENTATION);
        eventWebSocket.processEvent(event);
        verify(session, times(2)).sendText(any(), any());
    }

    @Test
    public void eventFromBusFilterTopicWithExpensiveExpressions() {
        // java.util.regex would try a practically unlimited number of ways to match these expressions before failing:
        // a regular expression and an expression with wildcards, which is converted to a regular expression
        String expensiveRegEx = ".*".repeat(32) + "-$";
        String expensiveWildcards = "*".repeat(32) + "x";
        assertTopicFilterAccepted(gson.toJson(List.of(expensiveRegEx, expensiveWildcards)));

        Event event = ItemEventFactory.createStateChangedEvent(TEST_ITEM_NAME, DecimalType.ZERO, DecimalType.ZERO, null,
                null);
        assertTimeoutPreemptively(TIMEOUT, () -> eventWebSocket.processEvent(event));
        verify(session, never()).sendText(any(), any());

        // the same expressions as exclusions
        assertTopicFilterAccepted(
                gson.toJson(List.of("openhab/items/*/statechanged", "!" + expensiveRegEx, "!" + expensiveWildcards)));

        assertTimeoutPreemptively(TIMEOUT, () -> eventWebSocket.processEvent(event));
        verify(session).sendText(eq(gson.toJson(new EventDTO(event))), any());
    }

    @Test
    public void topicFilterWithUnsupportedExpressionIsRejected() {
        // expressions with constructs that cannot be matched in linear time, e.g. lookahead, counted repetition or
        // flags
        for (String expression : List.of("(|)".repeat(30) + "(?!)", "(?:^{2000000000}){2000000000}.*",
                "openhab/items/[a-z]{3}/state", "(?i)openhab/items/.*/state", "!openhab/items/(?=a).*/state")) {
            assertTopicFilterRejected(gson.toJson(List.of(expression)), INVALID_TOPIC_EXPRESSION);
        }
    }

    @Test
    public void topicFilterWithTooManyExpressionsIsRejected() {
        String topic = "openhab/items/" + TEST_ITEM_NAME + "/state";
        assertTopicFilterAccepted(gson.toJson(Collections.nCopies(100, topic)));
        assertTopicFilterRejected(gson.toJson(Collections.nCopies(101, topic)), TOPIC_FILTER_TOO_LARGE);

        List<String> topics = new ArrayList<>(Collections.nCopies(100, topic));
        topics.add("!" + topic);
        assertTopicFilterRejected(gson.toJson(topics), TOPIC_FILTER_TOO_LARGE);
    }

    @Test
    public void topicFilterWithTooLongExpressionIsRejected() {
        // "openhab/items/" and "/state" have 20 characters
        assertTopicFilterAccepted(gson.toJson(List.of("openhab/items/" + "a".repeat(980) + "/state")));
        assertTopicFilterRejected(gson.toJson(List.of("openhab/items/" + "a".repeat(981) + "/state")),
                TOPIC_FILTER_TOO_LARGE);
        assertTopicFilterAccepted(gson.toJson(List.of("!openhab/items/" + "a".repeat(979) + "/state")));
        assertTopicFilterRejected(gson.toJson(List.of("!openhab/items/" + "a".repeat(980) + "/state")),
                TOPIC_FILTER_TOO_LARGE);
    }

    @Test
    public void topicFilterWithTooLongExpressionsIsRejected() {
        List<String> topics = new ArrayList<>(Collections.nCopies(10, "openhab/items/" + "a".repeat(980) + "/state"));
        assertTopicFilterAccepted(gson.toJson(topics));
        topics.add("a");
        assertTopicFilterRejected(gson.toJson(topics), TOPIC_FILTER_TOO_LARGE);
    }

    @Test
    public void topicFilterWithTooLongBranchingExpressionsIsRejected() {
        // as a regular expression, *a...a becomes ^.*a...a$, which is three characters longer
        assertTopicFilterAccepted(gson.toJson(List.of("*" + "a".repeat(996))));
        assertTopicFilterRejected(gson.toJson(List.of("*" + "a".repeat(997))), BRANCHING_EXPRESSIONS_TOO_LONG);

        // inclusions and exclusions count together
        String regex = "openhab/items/.*/state" + "a".repeat(478);
        assertTopicFilterAccepted(gson.toJson(List.of(regex, "!" + regex)));
        assertTopicFilterRejected(gson.toJson(List.of(regex, "!" + regex + "a")), BRANCHING_EXPRESSIONS_TOO_LONG);
    }

    @Test
    public void longExpressionsWithoutBranchesAreAccepted() {
        // without wildcards, quantifiers and alternations, an expression is matched along a single path, so only the
        // general limits apply
        List<String> topics = new ArrayList<>(
                Collections.nCopies(9, "openhab/things/mqtt:topic:" + "a".repeat(967) + "/status"));
        topics.add("openhab/items/" + TEST_ITEM_NAME + "/stat.");
        assertTopicFilterAccepted(gson.toJson(topics));

        Event event = ItemEventFactory.createStateEvent(TEST_ITEM_NAME, DecimalType.ZERO, null);
        eventWebSocket.processEvent(event);
        verify(session).sendText(eq(gson.toJson(new EventDTO(event))), any());
    }

    @Test
    public void longTopicsInTopicFilterAreCheckedQuickly() {
        // a topic that would take the validation pattern of the past quadratic time is rejected for its length
        assertTopicFilterRejected(gson.toJson(List.of("a".repeat(65000) + "!")), TOPIC_FILTER_TOO_LARGE);
        // the longest topics allowed: one that is used as a topic and one that is used as a regular expression
        assertTopicFilterAccepted(gson.toJson(List.of("a/".repeat(500))));
        assertTopicFilterAccepted(gson.toJson(List.of("a".repeat(999) + "!")));
    }

    @Test
    public void rejectedTopicFilterKeepsPreviousFilter() {
        assertTopicFilterAccepted(gson.toJson(List.of("openhab/items/*/command")));
        assertTopicFilterRejected(gson.toJson(List.of("openhab/items/.{1,3}/state")), INVALID_TOPIC_EXPRESSION);
        clearInvocations(session);

        Event command = ItemEventFactory.createCommandEvent(TEST_ITEM_NAME, DecimalType.ZERO);
        eventWebSocket.processEvent(command);
        eventWebSocket.processEvent(ItemEventFactory.createStateEvent(TEST_ITEM_NAME, DecimalType.ZERO, null));
        verify(session).sendText(any(), any());
        verify(session).sendText(eq(gson.toJson(new EventDTO(command))), any());
    }

    private EventWebSocket openWebSocket(boolean admin) {
        EventWebSocket webSocket = new EventWebSocket(gson, servlet, itemEventUtility, eventPublisher, admin, null);
        webSocket.onOpen(session);
        return webSocket;
    }

    private void setSourceFilter(EventWebSocket webSocket, String source) {
        EventDTO filter = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "filter/source",
                "[\"" + source + "\"]", null, null);
        webSocket.onText(gson.toJson(filter));
        clearInvocations(session);
    }

    private void assertTopicFilterAccepted(String payload) {
        clearInvocations(session);
        EventDTO eventDTO = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "filter/topic", payload, null,
                null);
        EventDTO responseEventDTO = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "filter/topic", payload,
                null, null);
        assertTimeoutPreemptively(TIMEOUT, () -> eventWebSocket.onText(gson.toJson(eventDTO)));
        verify(session).sendText(eq(gson.toJson(responseEventDTO)), any());
        clearInvocations(session);
    }

    private void assertTopicFilterRejected(String payload, String error) {
        clearInvocations(session);
        EventDTO eventDTO = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "filter/topic", payload, null,
                null);
        EventDTO responseEventDTO = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "response/failed",
                "Processing error: " + error, null, null);
        assertTimeoutPreemptively(TIMEOUT, () -> eventWebSocket.onText(gson.toJson(eventDTO)));
        verify(session).sendText(eq(gson.toJson(responseEventDTO)), any());
        clearInvocations(session);
    }

    private static Event createEvent(String type, String topic, String payload) {
        return new AbstractEvent(topic, payload, null) {
            @Override
            public String getType() {
                return type;
            }
        };
    }

    private static TimeSeries createTimeSeries() {
        TimeSeries timeSeries = new TimeSeries(TimeSeries.Policy.REPLACE);
        timeSeries.add(Instant.parse("2020-01-01T00:00:00Z"), DecimalType.ZERO);
        timeSeries.add(Instant.parse("2030-01-01T00:00:00Z"), new DecimalType(1));
        return timeSeries;
    }

    private void assertEventProcessing(EventDTO incoming, @Nullable Event expectedEvent,
            @Nullable EventDTO expectedResponse) throws IOException {
        eventWebSocket.onText(gson.toJson(incoming));

        if (expectedEvent != null) {
            verify(eventPublisher).post(eq(Objects.requireNonNull(expectedEvent)));
        } else {
            verify(eventPublisher, never()).post(any());
        }

        if (expectedResponse != null) {
            String expectedResponseString = gson.toJson(expectedResponse);
            verify(session).sendText(eq(expectedResponseString), any());
        } else {
            verify(session, never()).sendText(any(), any());
        }
    }
}
