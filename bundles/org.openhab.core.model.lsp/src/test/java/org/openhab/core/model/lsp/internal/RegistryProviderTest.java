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
package org.openhab.core.model.lsp.internal;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.RETURNS_MOCKS;
import static org.mockito.Mockito.mock;

import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.junit.jupiter.api.Test;
import org.openhab.core.model.script.ScriptServiceUtil;
import org.openhab.core.model.script.engine.ScriptEngine;

/**
 * Tests for {@link RegistryProvider}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class RegistryProviderTest {

    @Test
    public void createsTheLanguagesOnlyOnce() {
        RegistryProvider provider = new RegistryProvider(mock(ScriptServiceUtil.class, RETURNS_MOCKS),
                mock(ScriptEngine.class));

        IResourceServiceProvider.Registry registry = provider.get();
        Object itemsFactory = Resource.Factory.Registry.INSTANCE.getExtensionToFactoryMap().get("items");
        assertNotNull(itemsFactory);

        assertSame(registry, provider.get());
        assertSame(itemsFactory, Resource.Factory.Registry.INSTANCE.getExtensionToFactoryMap().get("items"));
    }
}
