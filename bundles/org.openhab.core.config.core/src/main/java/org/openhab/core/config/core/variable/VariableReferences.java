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
package org.openhab.core.config.core.variable;

import java.util.Collection;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.config.core.Configuration;

/**
 * Detects variable references such as <code>${SECRET:name}</code> in configuration values.
 *
 * @author Christopher Smith - Initial contribution
 */
@NonNullByDefault
public final class VariableReferences {

    /**
     * The namespaces that the framework resolves. References to other namespaces are literal text.
     */
    public static final Set<String> NAMESPACES = Set.of("ENV", "SECRET", "ENCRYPTED");

    /**
     * Matches one reference. The group <code>namespace</code> holds the namespace and the group
     * <code>expression</code> holds the text after the colon.
     */
    public static final Pattern REFERENCE_PATTERN = Pattern.compile(
            "\\$\\{(?<namespace>" + NAMESPACES.stream().sorted().map(Pattern::quote).collect(Collectors.joining("|"))
                    + "):(?<expression>[^}]+)}");

    private VariableReferences() {
    }

    /**
     * Checks whether a value is one reference and nothing else, for example <code>${SECRET:name}</code>.
     *
     * @param value the value to check
     * @return <code>true</code> if the value is a string that consists of exactly one reference
     */
    public static boolean isReference(@Nullable Object value) {
        return value instanceof String string && REFERENCE_PATTERN.matcher(string).matches();
    }

    /**
     * Checks whether a value contains a reference. For a collection, each element is checked.
     *
     * @param value the value to check
     * @return <code>true</code> if the value or one of its elements contains a reference
     */
    public static boolean containsReference(@Nullable Object value) {
        if (value instanceof String string) {
            return REFERENCE_PATTERN.matcher(string).find();
        } else if (value instanceof Collection<?> collection) {
            return collection.stream().anyMatch(VariableReferences::containsReference);
        }
        return false;
    }

    /**
     * Checks whether a configuration value contains a reference.
     *
     * @param configuration the configuration to check
     * @return <code>true</code> if one of the values contains a reference
     */
    public static boolean containsReference(Configuration configuration) {
        return configuration.getProperties().values().stream().anyMatch(VariableReferences::containsReference);
    }
}
