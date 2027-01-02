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
package org.openhab.core.io.rest.sse;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatcher;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.auth.GenericUser;
import org.openhab.core.auth.Role;
import org.openhab.core.events.AbstractEvent;
import org.openhab.core.events.Event;
import org.openhab.core.io.rest.sse.internal.SseItemStatesEventBuilder;
import org.openhab.core.io.rest.sse.internal.dto.EventDTO;
import org.openhab.core.items.events.ItemEventFactory;
import org.openhab.core.items.events.ItemStateChangedEvent;
import org.openhab.core.items.events.ItemStateEvent;
import org.openhab.core.library.types.DecimalType;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.sse.OutboundSseEvent;
import jakarta.ws.rs.sse.Sse;
import jakarta.ws.rs.sse.SseEventSink;

/**
 * Tests which events {@link SseResource} sends to clients of {@code /rest/events}.
 *
 * @author Dan Cunningham - Initial contribution
 * @author Kai Kreuzer - Add test for topic filters with many wildcards
 * @author Holger Friedrich - Add tests for the response not being committed by the resource
 */
@NonNullByDefault
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
public class SseResourceTest {

    private static final long TIMEOUT_MILLIS = 10000;
    private static final String THING_ADDED_EVENT = "ThingAddedEvent";
    private static final String MESSAGE_ADDED_EVENT = "ConversationMessageAddedEvent";

    private @Mock @NonNullByDefault({}) SseItemStatesEventBuilder itemStatesEventBuilder;
    private @Mock @NonNullByDefault({}) Sse sse;
    private @Mock @NonNullByDefault({}) HttpServletRequest request;
    private @Mock @NonNullByDefault({}) HttpServletResponse response;
    private @Mock @NonNullByDefault({}) SecurityContext securityContext;
    private @Mock @NonNullByDefault({}) SseEventSink sink;
    private @Mock @NonNullByDefault({}) SseEventSink otherSink;

    private @NonNullByDefault({}) SseResource sseResource;

    @BeforeEach
    public void setup() throws ReflectiveOperationException {
        when(sse.newEventBuilder()).thenAnswer(invocation -> newEventBuilder());
        when(sink.send(any())).thenReturn(CompletableFuture.completedFuture(null));

        sseResource = new SseResource(itemStatesEventBuilder);
        // Jersey sets this field, and the resource has no other way to set it.
        Field sseField = SseResource.class.getDeclaredField("sse");
        sseField.setAccessible(true);
        sseField.set(sseResource, sse);
    }

    @AfterEach
    public void tearDown() {
        sseResource.deactivate();
    }

    @Test
    public void listenSendsCommentInsteadOfCommittingResponse() throws IOException {
        listen(false);

        // Committing the response from the resource method would drop headers added later by response filters (CORS).
        verify(response, never()).flushBuffer();
        verify(sink).send(argThat(event -> event.getComment() != null));
    }

    @Test
    public void getStateEventsDoesNotCommitResponse() throws IOException {
        sseResource.getStateEvents(sink, request, response);

        verify(response, never()).flushBuffer();
        verify(sink, timeout(TIMEOUT_MILLIS)).send(any());
    }

    @Test
    public void userDoesNotReceiveThingConfiguration() {
        listen(false);

        sseResource.broadcast(event(THING_ADDED_EVENT, "openhab/things/test:thing:1/added",
                "{\"configuration\":{\"password\":\"secret\"}}"));
        sseResource.broadcast(ItemEventFactory.createStateEvent("item", DecimalType.ZERO, null));

        // Events are sent one after the other, so the Thing event was handled once the state event is sent.
        verify(sink, timeout(TIMEOUT_MILLIS)).send(argThat(hasType(ItemStateEvent.TYPE)));
        verify(sink, never()).send(argThat(hasType(THING_ADDED_EVENT)));
    }

    @Test
    public void userDoesNotReceiveUnknownEventTypes() {
        listen(false);

        sseResource.broadcast(event("SomeFutureEvent", "openhab/future/1/added", "{}"));
        sseResource.broadcast(ItemEventFactory.createStateEvent("item", DecimalType.ZERO, null));

        verify(sink, timeout(TIMEOUT_MILLIS)).send(argThat(hasType(ItemStateEvent.TYPE)));
        verify(sink, never()).send(argThat(hasType("SomeFutureEvent")));
    }

    @Test
    public void userReceivesOnlyEventsOfOwnConversation() {
        listen(false, "alice");

        sseResource.broadcast(event(MESSAGE_ADDED_EVENT, "openhab/conversations/bob-chat/messageadded",
                "{\"conversationId\":\"bob-chat\",\"owner\":\"user:bob\",\"text\":\"secret\"}"));
        sseResource.broadcast(event(MESSAGE_ADDED_EVENT, "openhab/conversations/alice-chat/messageadded",
                "{\"conversationId\":\"alice-chat\",\"owner\":\"user:alice\",\"text\":\"hello\"}"));

        verify(sink, timeout(TIMEOUT_MILLIS)).send(argThat(hasTopic("openhab/conversations/alice-chat/messageadded")));
        verify(sink, never()).send(argThat(hasTopic("openhab/conversations/bob-chat/messageadded")));
    }

    @Test
    public void clientWithoutCredentialsReceivesOnlyEventsOfConversationsWithoutCredentials() {
        listen(false, null);

        sseResource.broadcast(event(MESSAGE_ADDED_EVENT, "openhab/conversations/alice-chat/messageadded",
                "{\"conversationId\":\"alice-chat\",\"owner\":\"user:alice\",\"text\":\"secret\"}"));
        sseResource.broadcast(event(MESSAGE_ADDED_EVENT, "openhab/conversations/visitor-chat/messageadded",
                "{\"conversationId\":\"visitor-chat\",\"owner\":\"anonymous\",\"text\":\"hello\"}"));

        verify(sink, timeout(TIMEOUT_MILLIS))
                .send(argThat(hasTopic("openhab/conversations/visitor-chat/messageadded")));
        verify(sink, never()).send(argThat(hasTopic("openhab/conversations/alice-chat/messageadded")));
    }

    @Test
    public void adminReceivesThingConfiguration() {
        listen(true);

        sseResource.broadcast(event(THING_ADDED_EVENT, "openhab/things/test:thing:1/added",
                "{\"configuration\":{\"password\":\"secret\"}}"));

        verify(sink, timeout(TIMEOUT_MILLIS)).send(argThat(hasType(THING_ADDED_EVENT)));
    }

    @Test
    public void topicFilterWithManyWildcardsDoesNotHoldUpOtherClients() {
        when(otherSink.send(any())).thenReturn(CompletableFuture.completedFuture(null));
        // a regular expression converted from this filter would take practically forever to fail on any topic
        sseResource.listen(sink, request, response, securityContext, "*".repeat(28) + "-");
        sseResource.listen(otherSink, request, response, securityContext, "openhab/items/*/statechanged");

        sseResource.broadcast(ItemEventFactory.createStateEvent("Kitchen_Light", DecimalType.ZERO, null));
        sseResource.broadcast(ItemEventFactory.createStateChangedEvent("Kitchen_Light", DecimalType.ZERO,
                new DecimalType(1), null, null));

        // Events are sent one after the other, so the first event was handled once the second one is sent.
        verify(otherSink, timeout(TIMEOUT_MILLIS)).send(argThat(hasType(ItemStateChangedEvent.TYPE)));
        verify(sink, never()).send(argThat(hasType(ItemStateEvent.TYPE)));
        verify(sink, never()).send(argThat(hasType(ItemStateChangedEvent.TYPE)));
    }

    private void listen(boolean admin) {
        listen(admin, null);
    }

    private void listen(boolean admin, @Nullable String userName) {
        when(securityContext.isUserInRole(Role.ADMIN)).thenReturn(admin);
        when(securityContext.getUserPrincipal()).thenReturn(userName != null ? new GenericUser(userName) : null);
        sseResource.listen(sink, request, response, securityContext, "openhab/*");
    }

    private static Event event(String type, String topic, String payload) {
        return new AbstractEvent(topic, payload, null) {
            @Override
            public String getType() {
                return type;
            }
        };
    }

    private static ArgumentMatcher<OutboundSseEvent> hasType(String type) {
        return event -> event.getData() instanceof EventDTO eventDTO && type.equals(eventDTO.type);
    }

    private static ArgumentMatcher<OutboundSseEvent> hasTopic(String topic) {
        return event -> event.getData() instanceof EventDTO eventDTO && topic.equals(eventDTO.topic);
    }

    /**
     * Returns a builder whose events only carry their data and comment. It is called from the threads of the resource,
     * so it uses default answers instead of stubbing.
     */
    private static OutboundSseEvent.Builder newEventBuilder() {
        AtomicReference<@Nullable Object> data = new AtomicReference<>();
        AtomicReference<@Nullable Object> comment = new AtomicReference<>();
        OutboundSseEvent event = mock(OutboundSseEvent.class, invocation -> switch (invocation.getMethod().getName()) {
            case "getData" -> data.get();
            case "getComment" -> comment.get();
            default -> RETURNS_DEFAULTS.answer(invocation);
        });
        return mock(OutboundSseEvent.Builder.class, invocation -> {
            String method = invocation.getMethod().getName();
            Object[] arguments = invocation.getArguments();
            if ("data".equals(method)) {
                data.set(arguments[arguments.length - 1]);
            } else if ("comment".equals(method)) {
                comment.set(arguments[0]);
            }
            return "build".equals(method) ? event : invocation.getMock();
        });
    }
}
