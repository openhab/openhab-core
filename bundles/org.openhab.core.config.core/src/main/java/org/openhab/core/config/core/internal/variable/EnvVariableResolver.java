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
package org.openhab.core.config.core.internal.variable;

import java.util.function.Function;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.config.core.variable.VariableContext;
import org.openhab.core.config.core.variable.VariableResolutionException;
import org.openhab.core.config.core.variable.VariableResolutionException.Reason;
import org.openhab.core.config.core.variable.VariableResolver;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;

/**
 * Resolves <code>${ENV:NAME}</code> references from the environment of the openHAB process.
 *
 * @author Christopher Smith - Initial contribution
 */
@NonNullByDefault
@Component(service = VariableResolver.class)
public class EnvVariableResolver implements VariableResolver {

    static final String NAMESPACE = "ENV";

    private final Function<String, @Nullable String> environment;

    @Activate
    public EnvVariableResolver() {
        this(System::getenv);
    }

    EnvVariableResolver(Function<String, @Nullable String> environment) {
        this.environment = environment;
    }

    @Override
    public String getNamespace() {
        return NAMESPACE;
    }

    @Override
    public String resolve(String expression, VariableContext context) throws VariableResolutionException {
        String value = environment.apply(expression);
        if (value == null) {
            throw new VariableResolutionException(Reason.NOT_FOUND, NAMESPACE, expression, context);
        }
        return value;
    }
}
