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

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.config.core.variable.VariableResolutionException.Reason;
import org.openhab.core.test.java.JavaOSGiTest;

/**
 * Tests that {@link ConfigurationResolver} picks up {@link VariableResolver} services in an OSGi runtime.
 *
 * @author Christopher Smith - Initial contribution
 */
@NonNullByDefault
public class ConfigurationResolverOSGiTest extends JavaOSGiTest {

    private static final String TARGET = "binding:type:thing";
    private static final String UNDEFINED_ENV = "OPENHAB_ITEST_UNDEFINED_VARIABLE_6c1f";

    private @NonNullByDefault({}) ConfigurationResolver configurationResolver;
    private final List<String> notifications = new CopyOnWriteArrayList<>();
    private final Consumer<String> listener = notifications::add;

    @BeforeEach
    public void setUp() {
        configurationResolver = getService(ConfigurationResolver.class);
        assertNotNull(configurationResolver);
        configurationResolver.addChangeListener(listener);
    }

    @AfterEach
    public void tearDown() {
        configurationResolver.removeChangeListener(listener);
    }

    @Test
    public void registersEnvResolver() {
        Configuration raw = new Configuration(Map.of("p", "${ENV:" + UNDEFINED_ENV + "}"));

        VariableResolutionException e = assertThrows(VariableResolutionException.class,
                () -> configurationResolver.resolve(raw, TARGET));

        assertEquals(Reason.NOT_FOUND, e.getReason());
    }

    @Test
    public void usesRegisteredResolverService() {
        Configuration raw = new Configuration(Map.of("password", "${SECRET:pw}"));
        assertEquals(Reason.NO_RESOLVER,
                assertThrows(VariableResolutionException.class, () -> configurationResolver.resolve(raw, TARGET))
                        .getReason());

        registerService(new VariableResolver() {
            @Override
            public String getNamespace() {
                return "SECRET";
            }

            @Override
            public String resolve(String expression, VariableContext context) {
                return expression + "@" + context.encryptionContext();
            }
        }, VariableResolver.class.getName());

        assertEquals("pw@" + TARGET + "/password", configurationResolver.resolve(raw, TARGET).get("password"));
        assertEquals(List.of("SECRET"), notifications);

        unregisterService(VariableResolver.class.getName());

        assertEquals(Reason.NO_RESOLVER,
                assertThrows(VariableResolutionException.class, () -> configurationResolver.resolve(raw, TARGET))
                        .getReason());
        assertEquals(List.of("SECRET", "SECRET"), notifications);
    }
}
