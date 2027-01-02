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

import java.lang.reflect.Type;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.StatusCode;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketClose;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketError;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketMessage;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketOpen;
import org.eclipse.jetty.websocket.api.annotations.WebSocket;
import org.openhab.core.events.AbstractEvent;
import org.openhab.core.events.Event;
import org.openhab.core.events.EventFilter;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.io.rest.EventStreamAccess;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;

/**
 * The {@link EventWebSocket} is the WebSocket implementation that extends the event bus
 *
 * @author Jan N. Klug - Initial contribution
 * @author Florian Hotze - Add topic filter
 * @author Dan Cunningham - Limit events, event sources and time series for clients without the administrator role
 */
@WebSocket
@NonNullByDefault
@SuppressWarnings("unused")
public class EventWebSocket implements Callback {
    public static final String WEBSOCKET_EVENT_TYPE = "WebSocketEvent";
    public static final String WEBSOCKET_TOPIC_PREFIX = "openhab/websocket/";

    private static final Type STRING_LIST_TYPE = TypeToken.getParameterized(List.class, String.class).getType();

    private final Logger logger = LoggerFactory.getLogger(EventWebSocket.class);

    private final EventWebSocketAdapter wsAdapter;
    private final Gson gson;
    private final EventPublisher eventPublisher;
    private final ItemEventUtility itemEventUtility;
    private final boolean admin;
    private final @Nullable String userName;

    // All access must be guarded by "this"
    private @Nullable Session session;

    // All access must be guarded by "this"
    private String remoteIdentifier = "<unknown>";

    // All access must be guarded by "this"
    private List<String> typeFilter = List.of();

    // All access must be guarded by "this"
    private List<String> sourceFilter = List.of();

    // All access must be guarded by "this"
    private @Nullable EventFilter topicIncludeFilter = null;

    // All access must be guarded by "this"
    private @Nullable EventFilter topicExcludeFilter = null;

    public EventWebSocket(Gson gson, EventWebSocketAdapter wsAdapter, ItemEventUtility itemEventUtility,
            EventPublisher eventPublisher, boolean admin, @Nullable String userName) {
        this.wsAdapter = wsAdapter;
        this.gson = gson;
        this.itemEventUtility = itemEventUtility;
        this.eventPublisher = eventPublisher;
        this.admin = admin;
        this.userName = userName;
    }

    @OnWebSocketClose
    public void onClose(int statusCode, String reason) {
        this.wsAdapter.unregisterListener(this);
        synchronized (this) {
            remoteIdentifier = "<unknown>";
            this.session = null;
        }
    }

    @OnWebSocketOpen
    public void onOpen(Session session) {
        synchronized (this) {
            this.session = session;
            this.remoteIdentifier = session.getRemoteSocketAddress().toString();
        }
        this.wsAdapter.registerListener(this);
    }

    @OnWebSocketMessage
    public void onText(String message) {
        Session session;
        String remoteIdentifier;
        synchronized (this) {
            session = this.session;
            remoteIdentifier = this.remoteIdentifier;
        }
        if (session == null) {
            // no connection, do nothing - this is possible due to async behavior
            return;
        }

        EventDTO responseEvent;

        try {
            EventDTO eventDTO = gson.fromJson(message, EventDTO.class);
            try {
                if (eventDTO == null) {
                    throw new EventProcessingException("Deserialized event must not be null");
                }
                String type = eventDTO.type;
                if (type == null) {
                    throw new EventProcessingException("Event type must not be null.");
                }

                switch (type) {
                    case "ItemCommandEvent":
                        Event itemCommandEvent = itemEventUtility.createCommandEvent(eventDTO);
                        eventPublisher.post(itemCommandEvent);
                        responseEvent = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "response/success",
                                "", null, eventDTO.eventId);
                        break;
                    case "ItemStateEvent":
                        Event itemStateEvent = itemEventUtility.createStateEvent(eventDTO);
                        eventPublisher.post(itemStateEvent);
                        responseEvent = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "response/success",
                                "", null, eventDTO.eventId);
                        break;
                    case "ItemTimeSeriesEvent":
                        // A time series can replace the stored history of an Item, which the REST API only allows
                        // administrators to change.
                        if (!admin) {
                            throw new EventProcessingException("ItemTimeSeriesEvent requires the administrator role.");
                        }
                        Event itemTimeseriesEvent = itemEventUtility.createTimeSeriesEvent(eventDTO);
                        eventPublisher.post(itemTimeseriesEvent);
                        responseEvent = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "response/success",
                                "", null, eventDTO.eventId);
                        break;
                    case WEBSOCKET_EVENT_TYPE:
                        if ((WEBSOCKET_TOPIC_PREFIX + "heartbeat").equals(eventDTO.topic)
                                && "PING".equals(eventDTO.payload)) {
                            responseEvent = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "heartbeat",
                                    "PONG", null, eventDTO.eventId);
                        } else if ((WEBSOCKET_TOPIC_PREFIX + "filter/type").equals(eventDTO.topic)) {
                            synchronized (this) {
                                typeFilter = Objects.requireNonNullElse(
                                        gson.fromJson(eventDTO.payload, STRING_LIST_TYPE), List.of());
                                if (logger.isDebugEnabled()) {
                                    logger.debug("Setting type filter for connection to {}: {}",
                                            session.getRemoteSocketAddress(), typeFilter);
                                }
                            }
                            responseEvent = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "filter/type",
                                    eventDTO.payload, null, eventDTO.eventId);
                        } else if ((WEBSOCKET_TOPIC_PREFIX + "filter/source").equals(eventDTO.topic)) {
                            List<String> sources = Objects
                                    .requireNonNullElse(gson.fromJson(eventDTO.payload, STRING_LIST_TYPE), List.of());
                            synchronized (this) {
                                // Clients without the administrator role only see sources without actors, so their
                                // filter is compared without actors too. Otherwise it would tell them whether an event
                                // came from a given user.
                                sourceFilter = admin ? sources
                                        : sources.stream().filter(Objects::nonNull).map(EventWebSocket::removeActors)
                                                .toList();
                                if (logger.isDebugEnabled()) {
                                    logger.debug("Setting source filter for connection to {}: {}",
                                            session.getRemoteSocketAddress(), sourceFilter);
                                }
                            }
                            responseEvent = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "filter/source",
                                    eventDTO.payload, null, eventDTO.eventId);
                        } else if ((WEBSOCKET_TOPIC_PREFIX + "filter/topic").equals(eventDTO.topic)) {
                            List<String> topics = Objects
                                    .requireNonNullElse(gson.fromJson(eventDTO.payload, STRING_LIST_TYPE), List.of());
                            EventFilter includeFilter = TopicFilterMapper.mapTopicsToIncludeFilter(topics);
                            EventFilter excludeFilter = TopicFilterMapper.mapTopicsToExcludeFilter(topics);
                            if (includeFilter != null || excludeFilter != null) {
                                synchronized (this) {
                                    topicIncludeFilter = includeFilter;
                                    topicExcludeFilter = excludeFilter;
                                }
                                if (logger.isDebugEnabled()) {
                                    logger.debug("Setting topic filter for connection to {}: {}",
                                            session.getRemoteSocketAddress(), topics);
                                }
                            }
                            responseEvent = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "filter/topic",
                                    eventDTO.payload, null, eventDTO.eventId);
                        } else {
                            throw new EventProcessingException("Invalid topic or payload in WebSocketEvent");
                        }
                        break;
                    default:
                        throw new EventProcessingException("Unknown event type '" + eventDTO.type + "'");
                }
                if (!WEBSOCKET_EVENT_TYPE.equals(type) && responseEvent.eventId == null) {
                    // skip only for successful processing of state/command, always send response if processing failed
                    logger.trace("Not sending response event {}, because no eventId present.", responseEvent);
                    return;
                }
            } catch (EventProcessingException | JsonParseException e) {
                logger.warn("Failed to process deserialized event '{}': {}", message, e.getMessage());
                responseEvent = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "response/failed",
                        "Processing error: " + e.getMessage(), null, eventDTO != null ? eventDTO.eventId : "");
            }
        } catch (JsonParseException e) {
            logger.warn("Could not deserialize '{}'", message);
            responseEvent = new EventDTO(WEBSOCKET_EVENT_TYPE, WEBSOCKET_TOPIC_PREFIX + "response/failed",
                    "Deserialization error: " + e.getMessage(), null, null);
        }

        sendMessage(gson.toJson(responseEvent), session);
    }

    @OnWebSocketError
    public void onError(@Nullable Session session, @Nullable Throwable error) {
        if (session != null) {
            session.close();
        }

        String message = error == null ? "<null>" : Objects.requireNonNullElse(error.getMessage(), "<null>");
        logger.info("WebSocket error: {}", message);
        onClose(StatusCode.NO_CODE, message);
    }

    /**
     * Closes the connection after processing an event for it failed.
     *
     * @param error the cause of the failure
     */
    void close(Throwable error) {
        Session session;
        synchronized (this) {
            session = this.session;
        }
        try {
            if (session != null) {
                session.close();
            }
        } catch (RuntimeException e) {
            logger.debug("Closing the WebSocket session failed: {}", e.toString());
        } finally {
            // the connection must not receive further events, also if its session could not be closed
            onClose(StatusCode.NO_CODE, Objects.requireNonNullElse(error.getMessage(), "<null>"));
        }
    }

    public void processEvent(Event event) {
        List<String> typeFilter;
        List<String> sourceFilter;
        EventFilter topicIncludeFilter;
        EventFilter topicExcludeFilter;
        String remoteIdentifier;
        Session session;
        synchronized (this) {
            typeFilter = this.typeFilter;
            sourceFilter = this.sourceFilter;
            topicIncludeFilter = this.topicIncludeFilter;
            topicExcludeFilter = this.topicExcludeFilter;
            remoteIdentifier = this.remoteIdentifier;
            session = this.session;
        }
        if (session == null) {
            logger.warn("Could not determine session for event '{}'", event);
            return;
        }
        if (!EventStreamAccess.mayReceive(event, admin, userName)) {
            return;
        }
        String source = event.getSource();
        String visibleSource = admin || source == null ? source : removeActors(source);
        if ((visibleSource == null || !sourceFilter.contains(visibleSource))
                && (typeFilter.isEmpty() || typeFilter.contains(event.getType()))
                && (topicIncludeFilter == null || topicIncludeFilter.apply(event))
                && (topicExcludeFilter == null || !topicExcludeFilter.apply(event))) {
            EventDTO eventDTO = new EventDTO(event);
            eventDTO.source = visibleSource;
            sendMessage(gson.toJson(eventDTO), session);
        }
    }

    /**
     * Removes the actors from an event source, for example {@code org.openhab.core.io.rest$alice} becomes
     * {@code org.openhab.core.io.rest}. Actors, such as user names and Channel UIDs, are only shown to administrators.
     */
    private static String removeActors(String source) {
        return Arrays.stream(source.split(AbstractEvent.DELEGATION_SEPARATOR, -1)).map(part -> {
            int actorStart = part.indexOf(AbstractEvent.ACTOR_SEPARATOR);
            return actorStart < 0 ? part : part.substring(0, actorStart);
        }).collect(Collectors.joining(AbstractEvent.DELEGATION_SEPARATOR));
    }

    private void sendMessage(String message, Session session) {
        session.sendText(message, this);
    }

    @Override
    public void fail(@Nullable Throwable x) {
        String remoteIdentifier;
        synchronized (this) {
            remoteIdentifier = this.remoteIdentifier;
        }
        logger.debug("Failed to send websocket message to '{}': {}", remoteIdentifier,
                x == null ? "No information" : x.getMessage());
    }

    @Override
    public void succeed() {
        // Do nothing
    }
}
