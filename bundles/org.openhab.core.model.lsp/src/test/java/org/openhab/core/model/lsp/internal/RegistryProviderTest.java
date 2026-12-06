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

import static org.hamcrest.CoreMatchers.*;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

import java.util.Map;
import java.util.Objects;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.xtext.common.types.access.IJvmTypeProvider;
import org.eclipse.xtext.common.types.access.impl.URIHelperConstants;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.model.core.ModelRepository;
import org.openhab.core.model.script.ScriptServiceUtil;
import org.openhab.core.model.script.engine.ScriptEngine;
import org.openhab.core.thing.ThingRegistry;

/**
 * Tests that the type providers of the language server injectors are removed from the resource sets.
 *
 * @author Thomas Leber - Initial contribution
 */
@NonNullByDefault
public class RegistryProviderTest {

    private @NonNullByDefault({}) ScriptServiceUtil scriptServiceUtil;
    private @NonNullByDefault({}) RegistryProvider registryProvider;
    private final ResourceSet resourceSet = new ResourceSetImpl();

    @BeforeEach
    public void setUp() {
        scriptServiceUtil = mock(ScriptServiceUtil.class);

        // the injectors bind these, Guice rejects null instances
        when(scriptServiceUtil.getItemRegistryInstance()).thenReturn(mock(ItemRegistry.class));
        when(scriptServiceUtil.getThingRegistryInstance()).thenReturn(mock(ThingRegistry.class));
        when(scriptServiceUtil.getModelRepositoryInstance()).thenReturn(mock(ModelRepository.class));

        registryProvider = new RegistryProvider(scriptServiceUtil, mock(ScriptEngine.class));
    }

    @AfterEach
    public void tearDown() {
        // restores the global resource factories
        registryProvider.dispose();
    }

    private IJvmTypeProvider.Factory typeProviderFactory(String extension) {
        IResourceServiceProvider resourceServiceProvider = Objects.requireNonNull(
                registryProvider.get().getResourceServiceProvider(URI.createURI("file:/test." + extension)));
        return Objects.requireNonNull(resourceServiceProvider.get(IJvmTypeProvider.Factory.class));
    }

    private @Nullable Object registeredTypeProvider() {
        return resourceSet.getResourceFactoryRegistry().getProtocolToFactoryMap().get(URIHelperConstants.PROTOCOL);
    }

    @Test
    public void registryIsCreatedOnce() {
        IResourceServiceProvider.Registry registry = registryProvider.get();

        // creating the registry registers new resource factories of new injectors globally
        Object resourceFactory = Resource.Factory.Registry.INSTANCE.getExtensionToFactoryMap().get("rules");

        assertThat(registryProvider.get(), is(sameInstance(registry)));
        assertThat(Resource.Factory.Registry.INSTANCE.getExtensionToFactoryMap().get("rules"),
                is(sameInstance(resourceFactory)));
    }

    @ParameterizedTest
    @ValueSource(strings = { "rules", "script" })
    public void disposeRemovesTypeProviderOfLanguageServerInjector(String extension) {
        IJvmTypeProvider typeProvider = typeProviderFactory(extension).findOrCreateTypeProvider(resourceSet);
        assertThat(registeredTypeProvider(), is(sameInstance(typeProvider)));

        registryProvider.dispose();

        assertThat(registeredTypeProvider(), is(nullValue()));
    }

    @ParameterizedTest
    @ValueSource(strings = { "rules", "script" })
    public void newInjectorsCreateNewTypeProviderAfterDispose(String extension) {
        IJvmTypeProvider typeProvider = typeProviderFactory(extension).findOrCreateTypeProvider(resourceSet);

        registryProvider.dispose();
        // like a new ModelServer
        registryProvider = new RegistryProvider(scriptServiceUtil, mock(ScriptEngine.class));
        IJvmTypeProvider newTypeProvider = typeProviderFactory(extension).findOrCreateTypeProvider(resourceSet);

        assertThat(newTypeProvider, is(not(sameInstance(typeProvider))));
        assertThat(registeredTypeProvider(), is(sameInstance(newTypeProvider)));
    }

    @Test
    public void disposeRestoresGlobalResourceFactories() {
        Map<String, Object> factories = Resource.Factory.Registry.INSTANCE.getExtensionToFactoryMap();
        Object standaloneFactory = mock(Resource.Factory.class);
        factories.put("rules", standaloneFactory);
        factories.remove("script");

        registryProvider.get();
        assertThat(factories.get("rules"), is(not(sameInstance(standaloneFactory))));

        registryProvider.dispose();

        assertThat(factories.get("rules"), is(sameInstance(standaloneFactory)));
        assertThat(factories.containsKey("script"), is(false));
    }

    @Test
    public void disposeKeepsGlobalResourceFactoriesRegisteredLater() {
        Map<String, Object> factories = Resource.Factory.Registry.INSTANCE.getExtensionToFactoryMap();
        registryProvider.get();
        Object laterFactory = mock(Resource.Factory.class);
        factories.put("rules", laterFactory);

        registryProvider.dispose();

        assertThat(factories.get("rules"), is(sameInstance(laterFactory)));
    }

    @Test
    public void registryIsNotCreatedAfterDispose() {
        registryProvider.dispose();

        assertThrows(IllegalStateException.class, () -> registryProvider.get());
    }
}
