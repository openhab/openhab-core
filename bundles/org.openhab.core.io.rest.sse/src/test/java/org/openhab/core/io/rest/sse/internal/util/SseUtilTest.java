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

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.List;
import java.util.Random;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.io.rest.sse.internal.SseSinkTopicInfo;

/**
 * @author Dennis Nobel - Initial contribution
 * @author Wouter Born - Migrate tests from Groovy to Java
 * @author Kai Kreuzer - Add tests for expensive topic filters
 */
@NonNullByDefault
public class SseUtilTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @Test
    public void testValidInvalidFilters() {
        // invalid
        assertThat(SseUtil.isValidTopicFilter("openhab/.*"), is(false));
        assertThat(SseUtil.isValidTopicFilter("openhab/\\w*/"), is(false));
        assertThat(SseUtil.isValidTopicFilter("sm.*/test/"), is(false));
        assertThat(SseUtil.isValidTopicFilter("openhab.*"), is(false));

        // valid
        assertThat(SseUtil.isValidTopicFilter("openhab"), is(true));
        assertThat(SseUtil.isValidTopicFilter(""), is(true));
        assertThat(SseUtil.isValidTopicFilter(", openhab/*"), is(true));
        assertThat(SseUtil.isValidTopicFilter("openhab,qivicon"), is(true));
        assertThat(SseUtil.isValidTopicFilter("openhab , qivicon"), is(true));
        assertThat(SseUtil.isValidTopicFilter("openhab,    qivicon"), is(true));
        assertThat(SseUtil.isValidTopicFilter("openhab/test"), is(true));
        assertThat(SseUtil.isValidTopicFilter("openhab/test/test/test/test/test"), is(true));
        assertThat(SseUtil.isValidTopicFilter("openhab/test/test/test/test/test,    openhab/test/test/test/test/test"),
                is(true));
        assertThat(
                SseUtil.isValidTopicFilter(
                        "openhab/test/test/test/test/test,    openhab/test/test/test/test/test, openhab,qivicon"),
                is(true));
        assertThat(SseUtil.isValidTopicFilter("////////////"), is(true));
        assertThat(SseUtil.isValidTopicFilter("*/added"), is(true));
        assertThat(SseUtil.isValidTopicFilter("*added"), is(true));
        assertThat(SseUtil.isValidTopicFilter("openhab/test/test:test:123/test"), is(true));
        assertThat(SseUtil.isValidTopicFilter("openhab/test/test-test-123-test:test:123/test"), is(true));
    }

    @Test
    public void testLongFiltersAreValidatedInLinearTime() {
        assertTimeoutPreemptively(TIMEOUT, () -> {
            assertThat(SseUtil.isValidTopicFilter("a".repeat(65000) + "!"), is(false));
            assertThat(SseUtil.isValidTopicFilter("a/".repeat(32500)), is(true));
        });
    }

    @Test
    public void testSplitTopicFilter() {
        assertThat(SseUtil.splitTopicFilter(null), is(List.of("*")));
        assertThat(SseUtil.splitTopicFilter(""), is(List.of("*")));
        assertThat(SseUtil.splitTopicFilter(","), is(List.of()));
        assertThat(SseUtil.splitTopicFilter(" "), is(List.of("")));
        assertThat(SseUtil.splitTopicFilter(",    *, openhab/items/*/added,,openhab/items/*/* "),
                is(List.of("*", "openhab/items/*/added", "openhab/items/*/*")));
    }

    @Test
    public void testFilterMatchers() {
        List<String> filters = SseUtil.splitTopicFilter(
                "openhab/*/test/test/test/test,    openhab/test/*/test/test/test, openhab/*,qivicon/*");

        assertThat(SseUtil.matchesTopicFilter(filters.getFirst(), "openhab/test/test/test/test/test"), is(true));
        assertThat(SseUtil.matchesTopicFilter(filters.getFirst(), "openhab/asdf/test/test/test/test"), is(true));
        assertThat(SseUtil.matchesTopicFilter(filters.getFirst(), "openhab/asdf/ASDF/test/test/test"), is(false));

        assertThat(SseUtil.matchesTopicFilter(filters.get(1), "openhab/test/test/test/test/test"), is(true));
        assertThat(SseUtil.matchesTopicFilter(filters.get(1), "openhab/asdf/test/test/test/test"), is(false));
        assertThat(SseUtil.matchesTopicFilter(filters.get(1), "openhab/asdf/ASDF/test/test/test"), is(false));

        assertThat(SseUtil.matchesTopicFilter(filters.get(2), "openhab/test/test/test/test/test"), is(true));
        assertThat(SseUtil.matchesTopicFilter(filters.get(2), "openhab/asdf/test/test/test/test"), is(true));
        assertThat(SseUtil.matchesTopicFilter(filters.get(2), "openhab/asdf/ASDF/test/test/test"), is(true));

        assertThat(SseUtil.matchesTopicFilter(filters.get(3), "openhab/test/test/test/test/test"), is(false));
        assertThat(SseUtil.matchesTopicFilter(filters.get(3), "openhab/asdf/test/test/test/test"), is(false));
        assertThat(SseUtil.matchesTopicFilter(filters.get(3), "qivicon/asdf/ASDF/test/test/test"), is(true));
    }

    @Test
    public void testMoreFilterMatchers() {
        List<String> filters = SseUtil.splitTopicFilter(",    *, openhab/items/*/added, openhab/items/*/*");

        assertThat(SseUtil.matchesTopicFilter(filters.getFirst(), "openhab/test/test/test/test/test"), is(true));
        assertThat(SseUtil.matchesTopicFilter(filters.getFirst(), "openhab/asdf/test/test/test/test"), is(true));
        assertThat(SseUtil.matchesTopicFilter(filters.getFirst(), "openhab/asdf/ASDF/test/test/test"), is(true));

        assertThat(SseUtil.matchesTopicFilter(filters.get(1), "openhab/test/test/test/test/test"), is(false));
        assertThat(SseUtil.matchesTopicFilter(filters.get(1), "openhab/items/anyitem/added"), is(true));
        assertThat(SseUtil.matchesTopicFilter(filters.get(1), "openhab/items/anyitem/removed"), is(false));

        assertThat(SseUtil.matchesTopicFilter(filters.get(2), "openhab/items/anyitem/added"), is(true));
        assertThat(SseUtil.matchesTopicFilter(filters.get(2), "openhab/items/anyitem/removed"), is(true));
        assertThat(SseUtil.matchesTopicFilter(filters.get(2), "openhab/items/anyitem/updated"), is(true));
        assertThat(SseUtil.matchesTopicFilter(filters.get(2), "openhab/things/anything/updated"), is(false));
    }

    @Test
    public void testEvenMoreFilterMatchers() {
        List<String> filters = SseUtil.splitTopicFilter("");

        assertThat(SseUtil.matchesTopicFilter(filters.getFirst(), "openhab/test/test/test/test/test"), is(true));
        assertThat(SseUtil.matchesTopicFilter(filters.getFirst(), "openhab/asdf/test/test/test/test"), is(true));
        assertThat(SseUtil.matchesTopicFilter(filters.getFirst(), "openhab/asdf/ASDF/test/test/test"), is(true));

        filters = SseUtil.splitTopicFilter("*/added");
        assertThat(SseUtil.matchesTopicFilter(filters.getFirst(), "openhab/items/anyitem/added"), is(true));
        assertThat(SseUtil.matchesTopicFilter(filters.getFirst(), "openhab/items/anyitem/removed"), is(false));

        filters = SseUtil.splitTopicFilter("*added");
        assertThat(SseUtil.matchesTopicFilter(filters.getFirst(), "openhab/items/anyitem/added"), is(true));
        assertThat(SseUtil.matchesTopicFilter(filters.getFirst(), "openhab/items/anyitem/removed"), is(false));

        filters = SseUtil.splitTopicFilter("openhab/items/*/state");
        assertThat(SseUtil.matchesTopicFilter(filters.getFirst(), "openhab/items/anyitem/state"), is(true));
        assertThat(SseUtil.matchesTopicFilter(filters.getFirst(), "openhab/items/anyitem/statechanged"), is(false));
    }

    @Test
    public void testFilterMatchersLikeRegularExpressions() {
        // compares with the conversion of filters to regular expressions used before
        String filterCharacters = "ab/:-_ *";
        String topicCharacters = "ab/:-_ ";
        Random random = new Random(4711);
        for (int i = 0; i < 50000; i++) {
            String filter = randomString(random, filterCharacters, 8);
            String topic = randomString(random, topicCharacters, 12);
            assertEquals(topic.matches(filter.replace("*", ".*") + "$"), SseUtil.matchesTopicFilter(filter, topic),
                    () -> "'" + filter + "' on '" + topic + "'");
        }
    }

    @Test
    public void testFilterWithManyWildcards() {
        String topicFilter = "*".repeat(32) + "-, openhab/items/*/state";
        assertThat(SseUtil.isValidTopicFilter(topicFilter), is(true));

        SseSinkTopicInfo info = new SseSinkTopicInfo(topicFilter, false, null);
        assertTimeoutPreemptively(TIMEOUT, () -> {
            assertThat(SseSinkTopicInfo.matchesTopic("openhab/items/Kitchen_Light/state").test(info), is(true));
            assertThat(SseSinkTopicInfo.matchesTopic("openhab/items/Kitchen_Light/statechanged").test(info), is(false));
            assertThat(SseUtil.matchesTopicFilter("*a".repeat(1000) + "-", "a".repeat(1000)), is(false));
        });
    }

    private static String randomString(Random random, String characters, int maxLength) {
        StringBuilder string = new StringBuilder();
        for (int length = random.nextInt(maxLength + 1); length > 0; length--) {
            string.append(characters.charAt(random.nextInt(characters.length())));
        }
        return string.toString();
    }
}
