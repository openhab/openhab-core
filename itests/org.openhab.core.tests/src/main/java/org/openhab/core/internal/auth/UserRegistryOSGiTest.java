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
package org.openhab.core.internal.auth;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.openhab.core.auth.UserRegistry;
import org.openhab.core.test.java.JavaOSGiTest;
import org.osgi.service.component.runtime.ServiceComponentRuntime;
import org.osgi.service.component.runtime.dto.ComponentDescriptionDTO;

/**
 * Tests that the {@link UserRegistry} is only available together with the stored users.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class UserRegistryOSGiTest extends JavaOSGiTest {

    @BeforeEach
    public void setUp() {
        registerVolatileStorageService();
    }

    /**
     * Without the stored users the registry looks empty, and the login page would offer to create a new
     * administrator, so the registry has to go away with them.
     */
    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void registryIsOnlyAvailableWithTheStoredUsers() throws Exception {
        ServiceComponentRuntime scr = requireNonNull(getService(ServiceComponentRuntime.class));
        ComponentDescriptionDTO storedUsers = requireNonNull(
                scr.getComponentDescriptionDTO(getBundleContext().getBundle(), ManagedUserProvider.class.getName()));
        waitForAssert(() -> assertNotNull(getService(UserRegistry.class)));

        try {
            scr.disableComponent(storedUsers).getValue();
            waitForAssert(() -> assertNull(getService(UserRegistry.class)));
        } finally {
            scr.enableComponent(storedUsers).getValue();
        }
        waitForAssert(() -> assertNotNull(getService(UserRegistry.class)));
    }
}
