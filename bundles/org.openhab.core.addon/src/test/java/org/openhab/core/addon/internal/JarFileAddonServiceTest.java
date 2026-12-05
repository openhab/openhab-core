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
package org.openhab.core.addon.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Locale;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.addon.AddonInfoRegistry;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;

/**
 * Tests the add-on types of {@link JarFileAddonService}.
 *
 * @author Christopher Smith - Initial contribution
 */
@NonNullByDefault
public class JarFileAddonServiceTest {

    @Test
    public void offersTheDefaultTypesWithLabelsInOrder() {
        BundleContext context = mock(BundleContext.class);
        when(context.getBundles()).thenReturn(new Bundle[0]);
        JarFileAddonService service = new JarFileAddonService(mock(AddonInfoRegistry.class), context);
        try {
            assertEquals(
                    List.of("automation=Automation", "binding=Bindings", "misc=Misc", "persistence=Persistence",
                            "transformation=Transformations", "ui=User Interfaces", "voice=Voice"),
                    service.getTypes(Locale.ENGLISH).stream().map(type -> type.getId() + "=" + type.getLabel())
                            .toList());
        } finally {
            service.deactivate();
        }
    }
}
