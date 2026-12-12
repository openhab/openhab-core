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

import java.util.function.Consumer;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.config.core.Configuration;

/**
 * Resolves the variable references in a configuration with the registered {@link VariableResolver} services.
 *
 * <p>
 * The raw configuration is not changed. Callers must not store or persist the resolved configuration.
 *
 * @author Christopher Smith - Initial contribution
 */
@NonNullByDefault
public interface ConfigurationResolver {

    /**
     * Returns a copy of the configuration in which each reference is replaced by its value. String values and the
     * string elements of collections are resolved. Values are resolved in one pass: a resolved value that contains
     * a reference is not resolved again. A reference inside another reference, such as
     * <code>${SECRET:${ENV:NAME}}</code>, is not supported and fails with
     * {@link VariableResolutionException.Reason#MALFORMED}. The resolved values are not normalized against a config
     * description.
     *
     * @param raw the configuration with references
     * @param targetUID the UID of the configured entity, for example a Thing UID or a channel UID
     * @return a new configuration with resolved values
     * @throws VariableResolutionException if a reference cannot be resolved
     */
    Configuration resolve(Configuration raw, String targetUID) throws VariableResolutionException;

    /**
     * Adds a listener that is called with the namespace when the resolved values of that namespace may have changed,
     * for example when a resolver was added or removed.
     *
     * <p>
     * The listener can be called from any thread, also from several threads at the same time. It must return quickly
     * and must not block.
     *
     * @param listener the listener to add
     */
    void addChangeListener(Consumer<String> listener);

    /**
     * Removes a listener added with {@link #addChangeListener(Consumer)}.
     *
     * @param listener the listener to remove
     */
    void removeChangeListener(Consumer<String> listener);
}
