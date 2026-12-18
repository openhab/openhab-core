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

import java.util.BitSet;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.items.MetadataRegistry;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * Matches available metadata namespaces against the given list of namespaces and namespace expressions.
 *
 * @author Henning Treu - Initial contribution
 * @author Kai Kreuzer - Validate the selector and match it without backtracking
 */
@Component(service = MetadataSelectorMatcher.class)
@NonNullByDefault
public class MetadataSelectorMatcher {

    private static final Pattern SEPARATOR_PATTERN = Pattern.compile("[,|]");

    // the possessive quantifier keeps the validation linear and free of recursion for input of any length
    private static final Pattern EXPRESSION_PATTERN = Pattern.compile("\\^?(?:[\\w.-][?*+]?)*+\\$?");

    private final MetadataRegistry metadataRegistry;

    @Activate
    public MetadataSelectorMatcher(final @Reference MetadataRegistry metadataRegistry) {
        this.metadataRegistry = metadataRegistry;
    }

    /**
     * Filter existing metadata namespaces against the given namespaceSelector.
     * <p>
     * The selector is a list of namespace expressions separated by <code>,</code> or <code>|</code>. As the selector
     * is provided by REST clients, an expression may only use the subset of the regular expression syntax that can be
     * evaluated without backtracking: namespace characters and the wildcard <code>.</code>, each optionally followed by
     * one of the quantifiers <code>?</code>, <code>*</code> and <code>+</code>, optionally preceded by <code>^</code>
     * and followed by <code>$</code>. Like the regular expression <code>(expression)$</code>, an expression selects
     * the namespaces that end with a match of it. Whitespace around an expression is ignored, and so are empty
     * expressions and expressions which start with the prefix of internal namespaces.
     *
     * @param namespaceSelector a list of namespaces or namespace expressions, separated by <code>,</code> or
     *            <code>|</code>.
     * @param locale the locale for config descriptions with the scheme "metadata".
     * @return a {@link Set} of the existing namespaces that match the selector.
     * @throws IllegalArgumentException if the namespaceSelector contains an unsupported expression.
     */
    public Set<String> filterNamespaces(@Nullable String namespaceSelector, @Nullable Locale locale) {
        if (namespaceSelector == null || namespaceSelector.isEmpty()) {
            return Set.of();
        } else {
            Set<String> expressions = new HashSet<>();
            for (String part : SEPARATOR_PATTERN.split(namespaceSelector)) {
                String expression = part.trim();
                if (!EXPRESSION_PATTERN.matcher(expression).matches()) {
                    throw new IllegalArgumentException("Unsupported metadata selector expression '" + expression
                            + "': only namespace characters and . ? * + ^ $ are supported");
                }
                if (!expression.isEmpty() && !metadataRegistry.isInternalNamespace(expression)) {
                    expressions.add(expression);
                }
            }

            Set<String> allMetadataNamespaces = metadataRegistry.getAll().stream() //
                    .map(metadata -> metadata.getUID().getNamespace()) //
                    .distinct() //
                    .collect(Collectors.toSet());

            // Only namespaces that exist are returned, so the names in a selector cannot multiply the lookups that
            // are made for every item. A plain name selects its namespace through the match like any expression.
            return allMetadataNamespaces.stream() //
                    .filter(n -> !metadataRegistry.isInternalNamespace(n)) //
                    .filter(n -> expressions.stream().anyMatch(expression -> endsWithMatch(n, expression))) //
                    .collect(Collectors.toSet());
        }
    }

    /**
     * Checks whether the namespace ends with a match of the expression, as {@link java.util.regex.Matcher#find()} does
     * for the regular expression <code>(expression)$</code>. Instead of trying the ways to match one after the other,
     * the positions in the namespace that the expression can reach are tracked for all of them at once, so the effort
     * is bounded by the product of both lengths, whatever the expression looks like. Namespaces are UID segments and
     * contain no line terminators, so <code>.</code> matches any of their characters.
     *
     * @param namespace the namespace.
     * @param expression an expression that matches the {@link #EXPRESSION_PATTERN}.
     * @return true if the namespace ends with a match of the expression.
     */
    private static boolean endsWithMatch(String namespace, String expression) {
        int length = namespace.length();
        int begin = expression.startsWith("^") ? 1 : 0;
        int end = expression.endsWith("$") ? expression.length() - 1 : expression.length();

        // the positions in the namespace at which the rest of the expression can continue to match
        BitSet positions = new BitSet(length + 1);
        positions.set(0, begin == 0 ? length + 1 : 1);

        int i = begin;
        while (i < end && !positions.isEmpty()) {
            char c = expression.charAt(i++);
            char quantifier = i < end ? expression.charAt(i) : 0;
            boolean optional = quantifier == '?' || quantifier == '*';
            boolean repeatable = quantifier == '*' || quantifier == '+';
            if (optional || repeatable) {
                i++;
            }

            BitSet nextPositions = new BitSet(length + 1);
            for (int p = 0; p < length; p++) {
                if ((positions.get(p) || (repeatable && nextPositions.get(p)))
                        && (c == '.' || c == namespace.charAt(p))) {
                    nextPositions.set(p + 1);
                }
            }
            if (optional) {
                nextPositions.or(positions);
            }
            positions = nextPositions;
        }
        return positions.get(length);
    }
}
