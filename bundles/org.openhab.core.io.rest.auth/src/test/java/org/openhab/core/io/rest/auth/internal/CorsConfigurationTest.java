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
package org.openhab.core.io.rest.auth.internal;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

/**
 * Tests {@link CorsConfiguration}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class CorsConfigurationTest {

    @Test
    public void settingIsReadAtActivation() {
        assertTrue(new CorsConfiguration(Map.of("enable", "true")).isEnabled());
        assertTrue(new CorsConfiguration(Map.of("enable", "TRUE")).isEnabled());
        assertTrue(new CorsConfiguration(Map.of("enable", true)).isEnabled());
        assertFalse(new CorsConfiguration(Map.of("enable", "false")).isEnabled());
        assertFalse(new CorsConfiguration(Map.of("enable", "yes")).isEnabled());
        assertFalse(new CorsConfiguration(Map.of()).isEnabled());
    }

    @Test
    public void changesAreFollowed() {
        CorsConfiguration configuration = new CorsConfiguration(Map.of());

        configuration.modified(Map.of("enable", "true"));
        assertTrue(configuration.isEnabled());
        configuration.modified(Map.of("enable", "false"));
        assertFalse(configuration.isEnabled());
        configuration.modified(Map.of("enable", "true"));
        assertTrue(configuration.isEnabled());
        // the setting was removed
        configuration.modified(Map.of());
        assertFalse(configuration.isEnabled());
    }
}
