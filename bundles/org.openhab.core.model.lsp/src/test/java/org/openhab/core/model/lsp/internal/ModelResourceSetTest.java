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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Map;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.impl.ResourceImpl;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceFactoryImpl;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.xtext.resource.IResourceFactory;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.resource.impl.ResourceServiceProviderRegistryImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link ModelResourceSet}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class ModelResourceSetTest {

    private static final String GENERIC_EXTENSION = "xmi";
    private static final URI LANGUAGE_URI = URI.createURI("file:///conf/items/test.items");
    private static final URI GENERIC_URI = URI.createURI("file:///conf/items/test." + GENERIC_EXTENSION);

    private final Map<String, Object> globalFactories = Resource.Factory.Registry.INSTANCE.getExtensionToFactoryMap();
    private @Nullable Object previousGlobalFactory;

    private @NonNullByDefault({}) IResourceFactory languageFactory;
    private @NonNullByDefault({}) ModelResourceSet resourceSet;

    @BeforeEach
    public void setup() {
        // RegistryProvider adds this at runtime
        previousGlobalFactory = globalFactories.put(GENERIC_EXTENSION, new XMIResourceFactoryImpl());

        languageFactory = mock(IResourceFactory.class);
        IResourceServiceProvider language = mock(IResourceServiceProvider.class);
        when(language.get(IResourceFactory.class)).thenReturn(languageFactory);

        IResourceServiceProvider.Registry languagesRegistry = new ResourceServiceProviderRegistryImpl();
        languagesRegistry.getExtensionToFactoryMap().put(LANGUAGE_URI.fileExtension(), language);

        resourceSet = new ModelResourceSet(languagesRegistry);
    }

    @AfterEach
    public void tearDown() {
        Object previousGlobalFactory = this.previousGlobalFactory;
        if (previousGlobalFactory == null) {
            globalFactories.remove(GENERIC_EXTENSION);
        } else {
            globalFactories.put(GENERIC_EXTENSION, previousGlobalFactory);
        }
    }

    @Test
    public void createsResourcesOfSupportedLanguagesWithTheFactoryOfTheLanguage() {
        Resource resource = new ResourceImpl(LANGUAGE_URI);
        when(languageFactory.createResource(LANGUAGE_URI)).thenReturn(resource);

        assertSame(resource, resourceSet.createResource(LANGUAGE_URI));
    }

    @Test
    public void doesNotCreateResourcesWithGloballyRegisteredFactories() {
        assertNotNull(Resource.Factory.Registry.INSTANCE.getFactory(GENERIC_URI));

        assertNull(resourceSet.createResource(GENERIC_URI));
        assertThrows(RuntimeException.class, () -> resourceSet.getResource(GENERIC_URI, true));
    }

    @Test
    public void createsResourcesWithFactoriesRegisteredAtTheResourceSet() {
        URI uri = URI.createURI("java:/Objects/java.lang.String");
        Resource resource = new ResourceImpl(uri);
        Resource.Factory factory = u -> resource;
        resourceSet.getResourceFactoryRegistry().getProtocolToFactoryMap().put(uri.scheme(), factory);

        assertSame(resource, resourceSet.createResource(uri));
    }
}
