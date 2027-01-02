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
package org.openhab.core.addon.marketplace.karaf.internal.community;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.openhab.core.addon.marketplace.MarketplaceConstants.*;

import java.util.List;

import org.apache.karaf.kar.KarService;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

/**
 * Tests the add-on types that {@link CommunityKarafAddonHandler} supports.
 *
 * @author Christopher Smith - Initial contribution
 */
@NonNullByDefault
public class CommunityKarafAddonHandlerTest {

    private static final List<String> COMMUNITY_TYPES = List.of("automation", "binding", "misc", "persistence",
            "transformation", "ui", "voice");

    private final CommunityKarafAddonHandler handler = new CommunityKarafAddonHandler(mock(KarService.class));

    @Test
    public void supportsTheCommunityTypes() {
        for (String type : COMMUNITY_TYPES) {
            assertTrue(handler.supports(type, KAR_CONTENT_TYPE), type);
            assertFalse(handler.supports(type, JAR_CONTENT_TYPE), type);
        }
    }

    @Test
    public void rejectsOtherTypes() {
        assertFalse(handler.supports("unknown", KAR_CONTENT_TYPE));
        assertFalse(handler.supports("secrets", KAR_CONTENT_TYPE));
    }
}
