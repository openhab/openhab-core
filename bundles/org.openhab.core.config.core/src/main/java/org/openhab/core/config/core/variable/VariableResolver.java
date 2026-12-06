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

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Resolves the variable references of one namespace in configuration values, for example
 * <code>${ENV:NAME}</code>.
 *
 * <p>
 * Implementations are registered as OSGi services. The framework recognizes only the namespaces in
 * {@link VariableReferences#NAMESPACES}. A service for another namespace is ignored, and references to other
 * namespaces stay literal text. If several services register the same namespace, the one with the highest
 * <code>service.ranking</code> is used.
 *
 * <p>
 * Implementations can be called from any thread and must be thread-safe. They must not log resolved values or put
 * them into exception messages.
 *
 * @author Christopher Smith - Initial contribution
 */
@NonNullByDefault
public interface VariableResolver {

    /**
     * Returns the namespace that this resolver handles, for example <code>ENV</code>.
     *
     * @return the namespace in upper case
     */
    String getNamespace();

    /**
     * Resolves one reference.
     *
     * @param expression the text between <code>${NAMESPACE:</code> and <code>}</code>
     * @param context the configuration parameter that contains the reference
     * @return the resolved value, never <code>null</code>
     * @throws VariableResolutionException if the reference cannot be resolved
     */
    String resolve(String expression, VariableContext context) throws VariableResolutionException;

    /**
     * Adds a listener that is called when values of this namespace may have changed, for example when a backing
     * store became available. The default implementation never calls the listener.
     *
     * <p>
     * The resolver can call the listener from any thread. The listener can call {@link #resolve} before it returns,
     * so the resolver must not hold a lock that {@link #resolve} needs while it calls the listener.
     *
     * <p>
     * An implementation that overrides this method and keeps the listener must also override
     * {@link #removeChangeListener(Runnable)}. Otherwise the listener stays registered after its removal.
     *
     * @param listener the listener to add
     */
    default void addChangeListener(Runnable listener) {
    }

    /**
     * Removes a listener added with {@link #addChangeListener(Runnable)}. The default implementation does nothing,
     * which is correct only together with the default {@link #addChangeListener(Runnable)}.
     *
     * @param listener the listener to remove
     */
    default void removeChangeListener(Runnable listener) {
    }
}
