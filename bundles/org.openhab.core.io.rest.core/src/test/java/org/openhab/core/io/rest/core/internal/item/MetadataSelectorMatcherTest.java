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
package org.openhab.core.io.rest.core.internal.item;

import static org.hamcrest.CoreMatchers.*;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.collection.IsCollectionWithSize.hasSize;
import static org.hamcrest.core.IsIterableContaining.hasItem;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.items.Metadata;
import org.openhab.core.items.MetadataKey;
import org.openhab.core.items.MetadataRegistry;

/**
 * Test the {@link MetadataSelectorMatcher}.
 *
 * @author Henning Treu - Initial contribution
 * @author Kai Kreuzer - Test the supported syntax, rejected selectors and internal namespaces
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@NonNullByDefault
public class MetadataSelectorMatcherTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private @NonNullByDefault({}) MetadataSelectorMatcher matcher;

    private @Mock @NonNullByDefault({}) MetadataRegistry metadataRegistryMock;

    @BeforeEach
    public void setup() throws Exception {
        when(metadataRegistryMock.getAll())
                .thenReturn(List.of(new Metadata(new MetadataKey("magic", "test_item"), "test", Map.of()),
                        new Metadata(new MetadataKey("magic2", "test_item"), "test", Map.of()),
                        new Metadata(new MetadataKey("homekit", "test_item"), "test", Map.of()),
                        new Metadata(new MetadataKey("alexa", "test_item"), "test", Map.of())));
        when(metadataRegistryMock.isInternalNamespace(anyString())).thenAnswer(invocation -> invocation
                .<String> getArgument(0).startsWith(MetadataRegistry.INTERNAL_NAMESPACE_PREFIX));

        matcher = new MetadataSelectorMatcher(metadataRegistryMock);
    }

    private void mockNamespaces(String... namespaces) {
        when(metadataRegistryMock.getAll()).thenReturn(Stream.of(namespaces)
                .map(namespace -> new Metadata(new MetadataKey(namespace, "test_item"), "test", Map.of())).toList());
    }

    @Test
    public void nullSelectorShouldReturnEmptySet() {
        assertThat(matcher.filterNamespaces(null, null), is(Set.of()));
    }

    @Test
    public void emptySelectorShouldReturnEmptySet() {
        assertThat(matcher.filterNamespaces("", null), is(Set.of()));
    }

    @Test
    public void specificSelectorShouldReturnSpecificNamespace() {
        assertThat(matcher.filterNamespaces("alexa", null), hasSize(1));
        assertThat(matcher.filterNamespaces("alexa", null), hasItem("alexa"));
        assertThat(matcher.filterNamespaces("magic", null), hasSize(1));
        assertThat(matcher.filterNamespaces("magic", null), hasItem("magic"));
        assertThat(matcher.filterNamespaces("magic2", null), hasSize(1));
        assertThat(matcher.filterNamespaces("magic2", null), hasItem("magic2"));

        assertThat(matcher.filterNamespaces("unknown", null), is(Set.of()));
    }

    @Test
    public void regularExpressionShouldMatchSubset() {
        assertThat(matcher.filterNamespaces(".*", null), hasSize(4));
        assertThat(matcher.filterNamespaces("magic.?", null), hasSize(2));
    }

    @Test
    public void namespacesThatDoNotExistShouldNotBeResult() {
        assertThat(matcher.filterNamespaces("magic, foo, bar", null), is(Set.of("magic")));
    }

    @Test
    public void manyNamesThatDoNotExistShouldNotBeResult() {
        String selector = IntStream.range(0, 5000).mapToObj(i -> "ns" + i).collect(Collectors.joining(","));
        assertThat(matcher.filterNamespaces(selector + ",alexa", null), is(Set.of("alexa")));
    }

    @Test
    public void selectorsUsedByClientsShouldSelectAsBefore() {
        mockNamespaces("semantics", "widget", "listWidget", "widgetOrder", "habot", "stateDescription", "_internal");
        Set<String> all = Set.of("semantics", "widget", "listWidget", "widgetOrder", "habot", "stateDescription");

        assertThat(matcher.filterNamespaces(".*", null), is(all));
        assertThat(matcher.filterNamespaces(".+", null), is(all));
        // the + of an unencoded ?metadata=.+ is decoded to a space
        assertThat(matcher.filterNamespaces(". ", null), is(all));
        assertThat(matcher.filterNamespaces("semantics", null), is(Set.of("semantics")));
        assertThat(matcher.filterNamespaces("habot", null), is(Set.of("habot")));
        assertThat(matcher.filterNamespaces("semantics,widget", null), is(Set.of("semantics", "widget")));
        assertThat(matcher.filterNamespaces("semantics, widget", null), is(Set.of("semantics", "widget")));
        assertThat(matcher.filterNamespaces("semantics,widget,listWidget,widgetOrder", null),
                is(Set.of("semantics", "widget", "listWidget", "widgetOrder")));
        assertThat(matcher.filterNamespaces("semantics,listWidget,widgetOrder", null),
                is(Set.of("semantics", "listWidget", "widgetOrder")));
        assertThat(matcher.filterNamespaces("^$", null), is(Set.of()));
    }

    @Test
    public void wildcardsAnchorsAndAlternativesShouldMatch() {
        assertThat(matcher.filterNamespaces(".+", null), hasSize(4));
        assertThat(matcher.filterNamespaces("magic.+", null), is(Set.of("magic2")));
        assertThat(matcher.filterNamespaces("magic2?", null), is(Set.of("magic", "magic2")));
        assertThat(matcher.filterNamespaces("^.*a.*$", null), is(Set.of("magic", "magic2", "alexa")));
        assertThat(matcher.filterNamespaces("^a.*|home.*", null), is(Set.of("alexa", "homekit")));
        assertThat(matcher.filterNamespaces("magic|alexa", null), is(Set.of("magic", "alexa")));
        assertThat(matcher.filterNamespaces("kit$", null), is(Set.of("homekit")));
        assertThat(matcher.filterNamespaces("^magic$", null), is(Set.of("magic")));
        assertThat(matcher.filterNamespaces("^$", null), is(Set.of()));

        // like a search for the regular expression (expression)$, an expression selects namespaces ending with a match
        assertThat(matcher.filterNamespaces("gic", null), is(Set.of("magic")));
        assertThat(matcher.filterNamespaces("^gic", null), is(Set.of()));
    }

    @Test
    public void supportedExpressionsShouldMatchLikeRegularExpressions() {
        List<String> namespaces = concatenations(List.of("a", "b", "-"), 3).stream().filter(n -> !n.isEmpty()).toList();
        mockNamespaces(namespaces.toArray(String[]::new));
        List<String> atoms = Stream.of("a", "-", ".").flatMap(c -> Stream.of("", "?", "*", "+").map(q -> c + q))
                .toList();

        for (String body : concatenations(atoms, 3)) {
            for (String expression : List.of(body, "^" + body, body + "$", "^" + body + "$")) {
                if (!expression.isEmpty()) {
                    // the selector used to be compiled to this regular expression and searched for in each namespace
                    Pattern pattern = Pattern.compile("(" + expression + ")$");
                    Set<String> expected = namespaces.stream().filter(pattern.asPredicate())
                            .collect(Collectors.toSet());
                    assertEquals(expected, matcher.filterNamespaces(expression, null), expression);
                }
            }
        }
    }

    private static List<String> concatenations(List<String> elements, int maxCount) {
        List<String> result = new ArrayList<>(List.of(""));
        List<String> previous = List.of("");
        for (int count = 1; count <= maxCount; count++) {
            previous = previous.stream().flatMap(prefix -> elements.stream().map(element -> prefix + element)).toList();
            result.addAll(previous);
        }
        return result;
    }

    @Test
    public void longSelectorShouldBeEvaluatedQuickly() {
        String wildcards = ".*".repeat(10_000);

        assertTimeoutPreemptively(TIMEOUT, () -> {
            assertThat(matcher.filterNamespaces(wildcards + "x", null), is(Set.of()));
            assertThat(matcher.filterNamespaces(wildcards + "c", null), is(Set.of("magic")));
        });
    }

    private static Stream<String> unsupportedSelectors() {
        return Stream.of(".*".repeat(100) + "!", "(|)".repeat(30) + "(?!)", "(|)(|)(?!)", "(a*)*", "[", "magic,[",
                "magic|(a*)*", "^?".repeat(100), "a{2}", "\\w+", ".*?", "[a-z]+", "magic homekit", "magic$alexa", "_[");
    }

    @ParameterizedTest
    @MethodSource("unsupportedSelectors")
    public void unsupportedSelectorShouldBeRejected(String selector) {
        assertTimeoutPreemptively(TIMEOUT,
                () -> assertThrows(IllegalArgumentException.class, () -> matcher.filterNamespaces(selector, null)));
    }

    @Test
    public void internalNamespacesShouldNotBeSelected() {
        mockNamespaces("magic", "homekit", "_internal");

        assertThat(matcher.filterNamespaces("_internal", null), not(hasItem("_internal")));
        assertThat(matcher.filterNamespaces(" _internal", null), not(hasItem("_internal")));
        assertThat(matcher.filterNamespaces("\t_internal", null), not(hasItem("_internal")));
        assertThat(matcher.filterNamespaces("magic,_internal", null), is(Set.of("magic")));
        assertThat(matcher.filterNamespaces("magic, _internal", null), is(Set.of("magic")));
        assertThat(matcher.filterNamespaces("magic,\t_internal", null), is(Set.of("magic")));
        assertThat(matcher.filterNamespaces("magic|_internal", null), is(Set.of("magic")));
        assertThat(matcher.filterNamespaces("magic| _internal", null), is(Set.of("magic")));
        assertThat(matcher.filterNamespaces("magic|\t_internal", null), is(Set.of("magic")));
        assertThat(matcher.filterNamespaces("magic,homekit| _internal", null), is(Set.of("magic", "homekit")));
        assertThat(matcher.filterNamespaces(".*", null), is(Set.of("magic", "homekit")));
        assertThat(matcher.filterNamespaces("^_internal$", null), is(Set.of()));
        assertThat(matcher.filterNamespaces(".*internal", null), is(Set.of()));
    }

    @Test
    public void selectorWithoutUsablePartShouldSelectNothing() {
        assertThat(matcher.filterNamespaces(",", null), is(Set.of()));
        assertThat(matcher.filterNamespaces("|", null), is(Set.of()));
        assertThat(matcher.filterNamespaces(" ", null), is(Set.of()));
        assertThat(matcher.filterNamespaces(" , | ", null), is(Set.of()));
        assertThat(matcher.filterNamespaces("_internal", null), is(Set.of()));
        assertThat(matcher.filterNamespaces(" _internal", null), is(Set.of()));
        assertThat(matcher.filterNamespaces("_internal|_other", null), is(Set.of()));
    }

    @Test
    public void emptyPartsShouldBeIgnored() {
        assertThat(matcher.filterNamespaces(",magic", null), is(Set.of("magic")));
        assertThat(matcher.filterNamespaces("magic,", null), is(Set.of("magic")));
        assertThat(matcher.filterNamespaces("|magic", null), is(Set.of("magic")));
        assertThat(matcher.filterNamespaces("magic|", null), is(Set.of("magic")));
        assertThat(matcher.filterNamespaces("magic,,alexa", null), is(Set.of("magic", "alexa")));
        assertThat(matcher.filterNamespaces("magic||alexa", null), is(Set.of("magic", "alexa")));
        assertThat(matcher.filterNamespaces(" magic | alexa ", null), is(Set.of("magic", "alexa")));
    }
}
