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

import static org.openhab.core.io.websocket.event.EventWebSocket.WEBSOCKET_EVENT_TYPE;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.events.EventFilter;

/**
 * The {@link TopicFilterMapper} is used for mapping topic filter expression from the topic filter WebSocketEvent to
 * {@link EventFilter}.
 * <p>
 * The expressions come from clients and are matched against every event on the thread that serves all connections, so
 * they are matched with {@code LinearTimePattern}, topics without wildcards are compared as they are, and the number
 * and length of the expressions are limited.
 *
 * @author Florian Hotze - Initial contribution
 * @author Kai Kreuzer - Match expressions in linear time and limit their number and length
 */
@NonNullByDefault
public final class TopicFilterMapper {
    // a plain character class without nested quantifiers, so that checking a topic takes linear time
    private static final Pattern TOPIC_VALIDATE_PATTERN = Pattern.compile("[\\w*/]*");

    // Clients usually send a few short expressions. The limits bound the memory that the filters of a connection take
    // and the work to match them against each event.
    private static final int MAX_EXPRESSIONS = 100;
    private static final int MAX_EXPRESSION_LENGTH = 1000;
    private static final int MAX_TOTAL_LENGTH = 10000;

    // An expression with wildcards, quantifiers or alternations is matched along several paths through the topic at
    // once, which takes time proportional to its length for every character of the topic. The total length of such
    // expressions, as regular expressions, is limited separately, so that matching an event against the filters of a
    // connection takes less than a millisecond for usual topics.
    private static final int MAX_BRANCHING_LENGTH = 1000;

    private static final String INVALID_EXPRESSION = "Invalid topic expression in topic filter " + WEBSOCKET_EVENT_TYPE;

    private TopicFilterMapper() {
    }

    private static String mapTopicToRegEx(String topic) {
        if (TOPIC_VALIDATE_PATTERN.matcher(topic).matches()) {
            // convert to regex: replace any wildcard (*) with the regex pattern (.*)
            return "^" + topic.trim().replace("*", ".*") + "$";
        }
        // assume is already a regex
        return topic;
    }

    private static boolean isTopicWithoutWildcards(String expression) {
        return expression.indexOf('*') < 0 && TOPIC_VALIDATE_PATTERN.matcher(expression).matches();
    }

    private static LinearTimePattern compile(String expression) throws EventProcessingException {
        try {
            return LinearTimePattern.compile(mapTopicToRegEx(expression));
        } catch (PatternSyntaxException e) {
            throw new EventProcessingException(INVALID_EXPRESSION, e);
        }
    }

    private static void checkLimits(List<String> topics) throws EventProcessingException {
        if (topics.size() > MAX_EXPRESSIONS || topics.stream().anyMatch(topic -> topic.length() > MAX_EXPRESSION_LENGTH)
                || topics.stream().mapToInt(String::length).sum() > MAX_TOTAL_LENGTH) {
            throw new EventProcessingException(INVALID_EXPRESSION + ": at most " + MAX_EXPRESSIONS
                    + " expressions with up to " + MAX_EXPRESSION_LENGTH + " characters each and " + MAX_TOTAL_LENGTH
                    + " characters in total are supported");
        }
        int branchingLength = 0;
        for (String topic : topics) {
            String expression = topic.startsWith("!") ? topic.substring(1) : topic;
            if (!isTopicWithoutWildcards(expression) && compile(expression).branches()) {
                branchingLength += mapTopicToRegEx(expression).length();
            }
        }
        if (branchingLength > MAX_BRANCHING_LENGTH) {
            throw new EventProcessingException(INVALID_EXPRESSION
                    + ": expressions with wildcards, quantifiers or alternations are supported with up to "
                    + MAX_BRANCHING_LENGTH + " characters in total, counted as regular expressions");
        }
    }

    private static EventFilter createFilter(List<String> expressions) throws EventProcessingException {
        // a topic without wildcards is compared as it is, which gives the same result as matching it as ^topic$
        Set<String> topics = new HashSet<>();
        List<LinearTimePattern> patterns = new ArrayList<>();
        for (String expression : expressions) {
            if (isTopicWithoutWildcards(expression)) {
                topics.add(expression);
            } else {
                patterns.add(compile(expression));
            }
        }
        return event -> {
            String topic = event.getTopic();
            return topics.contains(topic) || patterns.stream().anyMatch(pattern -> pattern.matches(topic));
        };
    }

    /**
     * Maps the topic expressions to an {@link EventFilter} for event inclusion.
     *
     * @param topics the topic expressions
     * @return the {@link EventFilter} or `null` if there are no inclusions defined
     * @throws EventProcessingException if a topic expression is invalid, i.e. neither a valid topic value, expression
     *             using the * wildcard or regular expression supported by {@code LinearTimePattern}, or if there are
     *             too many or too long topic expressions, also in total, or too long expressions with wildcards,
     *             quantifiers or alternations in total
     */
    public static @Nullable EventFilter mapTopicsToIncludeFilter(List<String> topics) throws EventProcessingException {
        checkLimits(topics);
        List<String> includeTopics = topics.stream() //
                .filter(t -> !t.startsWith("!")) // include topics (expressions) only
                .toList();
        if (includeTopics.isEmpty()) {
            return null;
        }
        return createFilter(includeTopics);
    }

    /**
     * Maps the topic expressions to an {@link EventFilter} for event exclusion.
     *
     * @param topics the topic expressions
     * @return the {@link EventFilter} or `null` if there are no exclusions defined
     * @throws EventProcessingException if a topic expression is invalid, i.e. neither a valid topic value, expression
     *             using the * wildcard or regular expression supported by {@code LinearTimePattern}, or if there are
     *             too many or too long topic expressions, also in total, or too long expressions with wildcards,
     *             quantifiers or alternations in total
     */
    public static @Nullable EventFilter mapTopicsToExcludeFilter(List<String> topics) throws EventProcessingException {
        checkLimits(topics);
        List<String> excludeTopics = topics.stream() //
                .filter(t -> t.startsWith("!")) // exclude topics (expressions) only
                .map(t -> t.substring(1)) // remove the exclamation mark
                .toList();
        if (excludeTopics.isEmpty()) {
            return null;
        }
        return createFilter(excludeTopics);
    }
}
