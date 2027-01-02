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

import static org.junit.jupiter.api.Assertions.*;

import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.config.core.variable.VariableContext;
import org.openhab.core.config.core.variable.VariableResolutionException;
import org.openhab.core.config.core.variable.VariableResolutionException.Reason;

/**
 * Tests for {@link EnvVariableResolver}.
 *
 * @author Christopher Smith - Initial contribution
 */
@NonNullByDefault
public class EnvVariableResolverTest {

    private static final VariableContext CONTEXT = new VariableContext("binding:type:thing", "host");

    private final EnvVariableResolver resolver = new EnvVariableResolver(Map.of("HOST", "example.org")::get);

    @Test
    public void usesEnvNamespace() {
        assertEquals("ENV", resolver.getNamespace());
    }

    @Test
    public void resolvesDefinedVariable() {
        assertEquals("example.org", resolver.resolve("HOST", CONTEXT));
    }

    @Test
    public void throwsNotFoundForUndefinedVariable() {
        VariableResolutionException e = assertThrows(VariableResolutionException.class,
                () -> resolver.resolve("MISSING", CONTEXT));

        assertEquals(Reason.NOT_FOUND, e.getReason());
        assertEquals("${ENV:MISSING}", e.getReference());
        assertEquals("host", e.getParameterName());
    }
}
