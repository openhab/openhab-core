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
package org.openhab.core.model.core.types;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.xtext.common.types.access.impl.TypeResourceServices;
import org.eclipse.xtext.common.types.access.impl.URIHelperConstants;
import org.eclipse.xtext.common.types.access.reflect.ReflectionTypeProvider;
import org.eclipse.xtext.common.types.access.reflect.ReflectionTypeProviderFactory;

import com.google.inject.Inject;
import com.google.inject.Singleton;

/**
 * Type provider factory that can remove its type providers from the resource sets again.
 *
 * A type provider registers itself in the resource set and is reused by every later model in it. It holds the class
 * loader of the language bundle, so after a refresh of that bundle the models of the new bundle revision would keep
 * resolving types with the class loaders of the old one. {@link #dispose()} is called when the language is
 * unregistered.
 *
 * @author Thomas Leber - Initial contribution
 */
@Singleton
@NonNullByDefault
public class DisposableTypeProviderFactory extends ReflectionTypeProviderFactory {

    private final Map<ResourceSet, WeakReference<ReflectionTypeProvider>> typeProviders = new WeakHashMap<>();
    private boolean disposed;

    @Inject
    public DisposableTypeProviderFactory(ClassLoader classLoader, TypeResourceServices services) {
        super(classLoader, services);
    }

    /**
     * Creates a type provider, which registers itself in the resource set. A disposed factory removes it again right
     * away, so no model reuses it. Its owner must not load models through a disposed factory.
     */
    @Override
    @NonNullByDefault({})
    public ReflectionTypeProvider createTypeProvider(ResourceSet resourceSet) {
        // Lock the resource set like ModelRepositoryImpl does while loading models. It is locked before
        // typeProviders, and dispose() never holds both locks.
        synchronized (resourceSet) {
            ReflectionTypeProvider typeProvider = super.createTypeProvider(resourceSet);

            synchronized (typeProviders) {
                if (!disposed) {
                    typeProviders.put(resourceSet, new WeakReference<>(typeProvider));
                    return typeProvider;
                }
            }

            unregister(resourceSet, typeProvider);
            return typeProvider;
        }
    }

    /**
     * Removes the type providers created by this factory and the type resources loaded through them. Type providers
     * created afterwards are not kept in the resource sets.
     */
    public void dispose() {
        Map<ResourceSet, WeakReference<ReflectionTypeProvider>> providers;
        synchronized (typeProviders) {
            disposed = true;
            providers = new HashMap<>(typeProviders);
            typeProviders.clear();
        }

        providers.forEach((resourceSet, reference) -> {
            ReflectionTypeProvider typeProvider = reference.get();
            if (typeProvider != null) {
                unregister(resourceSet, typeProvider);
            }
        });
    }

    private static void unregister(ResourceSet resourceSet, ReflectionTypeProvider typeProvider) {
        synchronized (resourceSet) {
            Map<String, Object> factories = resourceSet.getResourceFactoryRegistry().getProtocolToFactoryMap();

            // only if the registered type provider is still this one
            if (factories.remove(URIHelperConstants.PROTOCOL, typeProvider)) {
                resourceSet.getResources()
                        .removeIf(resource -> URIHelperConstants.PROTOCOL.equals(resource.getURI().scheme()));
            }
        }
    }
}
