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
package org.openhab.core.addon;

import static org.junit.jupiter.api.Assertions.*;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

/**
 * Tests the add-on types that {@link AddonInfo} accepts.
 *
 * @author Christopher Smith - Initial contribution
 */
@NonNullByDefault
public class AddonInfoTest {

    @Test
    public void acceptsEveryDefaultType() {
        for (AddonType type : AddonType.DEFAULT_TYPES) {
            AddonInfo info = AddonInfo.builder("test", type.getId()).withName("Test").withDescription("Test").build();
            assertEquals(type.getId(), info.getType());
        }
    }

    @Test
    public void rejectsUnknownTypeAndListsTheSupportedTypesInOrder() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> AddonInfo.builder("test", "unknown").withName("Test").withDescription("Test").build());
        assertEquals("The type must be one of [automation, binding, misc, persistence, transformation, ui, voice]",
                e.getMessage());
    }
}
