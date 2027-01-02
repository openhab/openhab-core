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
package org.openhab.core.assistant.security;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.items.Item;
import org.openhab.core.library.items.SwitchItem;

/**
 * Tests for the default methods of {@link ItemPermissionResolver}.
 *
 * @author Florian Hotze - Initial contribution
 */
@NonNullByDefault
public class ItemPermissionResolverTest {

    @Test
    public void isAccessibleIsFalseOnlyForNoAccess() {
        Item readWrite = new SwitchItem("ReadWrite");
        Item noAccess = new SwitchItem("NoAccess");
        Item readOnly = new SwitchItem("ReadOnly");
        ItemPermissionResolver resolver = mock(ItemPermissionResolver.class, CALLS_REAL_METHODS);
        doReturn(ItemPermission.READ_WRITE).when(resolver).getPermission(readWrite);
        doReturn(ItemPermission.NO_ACCESS).when(resolver).getPermission(noAccess);
        doReturn(ItemPermission.READ_ONLY).when(resolver).getPermission(readOnly);

        assertTrue(resolver.isAccessible(readWrite));
        assertFalse(resolver.isAccessible(noAccess));
        assertTrue(resolver.isAccessible(readOnly));
    }
}
