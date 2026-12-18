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
package org.openhab.core.io.rest.sse.internal.util;

import java.util.ArrayList;
import java.util.List;
import java.util.StringTokenizer;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.events.Event;
import org.openhab.core.io.rest.sse.internal.dto.EventDTO;

import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.sse.OutboundSseEvent;

/**
 * Utility class containing helper methods for the SSE implementation.
 *
 * @author Ivan Iliev - Initial contribution
 * @author Dennis Nobel - Changed EventBean
 * @author Markus Rathgeb - Don't depend on specific application but use APIs if possible
 * @author Kai Kreuzer - Match topic filters without regular expressions
 */
@NonNullByDefault
public class SseUtil {
    // a plain character class without nested quantifiers, so that checking a topic filter takes linear time
    static final String TOPIC_VALIDATE_PATTERN = "[\\w*/,:\\-\\s]*";

    public static EventDTO buildDTO(final Event event) {
        EventDTO dto = new EventDTO();
        dto.topic = event.getTopic();
        dto.type = event.getType();
        dto.payload = event.getPayload();
        return dto;
    }

    /**
     * Creates a new {@link OutboundSseEvent} object containing an {@link EventDTO} created for the given {@link Event}.
     *
     * @param eventBuilder the builder that should be used
     * @param event the event data transfer object
     * @return a new OutboundEvent
     */
    public static OutboundSseEvent buildEvent(OutboundSseEvent.Builder eventBuilder, EventDTO event) {
        return eventBuilder.name("message") //
                .mediaType(MediaType.APPLICATION_JSON_TYPE) //
                .data(event) //
                .build();
    }

    /**
     * Validates the given topicFilter
     *
     * @param topicFilter
     * @return true if the given input filter is empty or a valid topic filter string
     *
     */
    public static boolean isValidTopicFilter(@Nullable String topicFilter) {
        return topicFilter == null || topicFilter.isEmpty() || topicFilter.matches(TOPIC_VALIDATE_PATTERN);
    }

    /**
     * Splits the given topicFilter at any commas (",") into the filters for
     * {@link #matchesTopicFilter(String, String)}.
     *
     * @param topicFilter the topic filter
     * @return the trimmed filters, or a filter that matches all topics if the topic filter is null or empty
     */
    public static List<String> splitTopicFilter(@Nullable String topicFilter) {
        if (topicFilter == null || topicFilter.isEmpty()) {
            return List.of("*");
        }
        List<String> filters = new ArrayList<>();
        StringTokenizer tokenizer = new StringTokenizer(topicFilter, ",");
        while (tokenizer.hasMoreElements()) {
            filters.add(tokenizer.nextToken().trim());
        }
        return filters;
    }

    /**
     * Checks whether the given topic matches the given filter, in which any wildcard (*) stands for any sequence of
     * characters.
     * <p>
     * Filters come from clients and are matched against every event on the thread that serves all clients, so they are
     * not converted to regular expressions, which could take practically forever to match. Matching takes at most time
     * proportional to <code>length of the filter * length of the topic</code>.
     *
     * @param filter a filter as returned by {@link #splitTopicFilter(String)}
     * @param topic the topic of an event
     * @return true if the topic matches the filter
     */
    public static boolean matchesTopicFilter(String filter, String topic) {
        int f = 0;
        int t = 0;
        // after a mismatch, let the last wildcard take one more character of the topic and continue after it
        int lastWildcard = -1;
        int retryFrom = 0;
        while (t < topic.length()) {
            if (f < filter.length() && filter.charAt(f) == '*') {
                lastWildcard = f++;
                retryFrom = t;
            } else if (f < filter.length() && filter.charAt(f) == topic.charAt(t)) {
                f++;
                t++;
            } else if (lastWildcard >= 0) {
                f = lastWildcard + 1;
                t = ++retryFrom;
            } else {
                return false;
            }
        }
        while (f < filter.length() && filter.charAt(f) == '*') {
            f++;
        }
        return f == filter.length();
    }
}
