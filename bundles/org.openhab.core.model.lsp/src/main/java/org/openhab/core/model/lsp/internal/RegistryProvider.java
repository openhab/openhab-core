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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.xmi.impl.EcoreResourceFactoryImpl;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceFactoryImpl;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.xtext.XtextPackage;
import org.eclipse.xtext.resource.FileExtensionProvider;
import org.eclipse.xtext.resource.IResourceFactory;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.resource.impl.BinaryGrammarResourceFactoryImpl;
import org.eclipse.xtext.resource.impl.ResourceServiceProviderRegistryImpl;
import org.openhab.core.model.core.types.DisposableTypeProviderFactory;
import org.openhab.core.model.ide.ItemsIdeSetup;
import org.openhab.core.model.persistence.ide.PersistenceIdeSetup;
import org.openhab.core.model.rule.ide.RulesIdeSetup;
import org.openhab.core.model.script.ScriptServiceUtil;
import org.openhab.core.model.script.engine.ScriptEngine;
import org.openhab.core.model.script.ide.ScriptIdeSetup;
import org.openhab.core.model.sitemap.ide.SitemapIdeSetup;
import org.openhab.core.model.thing.ide.ThingIdeSetup;

import com.google.inject.Injector;
import com.google.inject.Provider;
import com.google.inject.Singleton;

/**
 * Provides the Xtext Registry for the Language Server.
 *
 * It just piggy-backs the static Resgitry instance that the runtime bundles are using anyway.
 *
 * @author Simon Kaufmann - Initial contribution
 */
@Singleton
@NonNullByDefault
public class RegistryProvider implements Provider<IResourceServiceProvider.Registry> {

    private IResourceServiceProvider.@Nullable Registry registry;
    private final List<DisposableTypeProviderFactory> typeProviderFactories = new ArrayList<>();
    // the global resource factories replaced by the ones of the language server injectors, and these
    private final Map<String, @Nullable Object> replacedFactories = new HashMap<>();
    private final Map<String, Object> ownFactories = new HashMap<>();
    private boolean disposed;
    private final ScriptServiceUtil scriptServiceUtil;
    private final ScriptEngine scriptEngine;

    public RegistryProvider(ScriptServiceUtil scriptServiceUtil, ScriptEngine scriptEngine) {
        this.scriptServiceUtil = scriptServiceUtil;
        this.scriptEngine = scriptEngine;
    }

    @Override
    public synchronized IResourceServiceProvider.Registry get() {
        if (disposed) {
            throw new IllegalStateException("The Language Server registry is disposed");
        }

        IResourceServiceProvider.Registry locRegistry = registry;
        if (locRegistry == null) {
            locRegistry = createRegistry();
            registry = locRegistry;
        }
        return locRegistry;
    }

    /**
     * Restores the global resource factories and removes the type providers of the rule and script injectors from the
     * resource sets. They hold the class loaders of the model bundles, which are replaced when these bundles are
     * refreshed.
     */
    public synchronized void dispose() {
        disposed = true;

        // restore first, so models are not loaded through the disposed injectors anymore
        Map<String, Object> factories = Resource.Factory.Registry.INSTANCE.getExtensionToFactoryMap();
        ownFactories.forEach((ext, factory) -> {
            Object replaced = replacedFactories.get(ext);
            if (replaced != null) {
                factories.replace(ext, factory, replaced);
            } else {
                factories.remove(ext, factory);
            }
        });
        ownFactories.clear();
        replacedFactories.clear();

        typeProviderFactories.forEach(DisposableTypeProviderFactory::dispose);
        typeProviderFactories.clear();
        registry = null;
    }

    private IResourceServiceProvider.Registry createRegistry() {
        registerDefaultFactories();

        IResourceServiceProvider.Registry registry = new ResourceServiceProviderRegistryImpl();
        register(registry, new ItemsIdeSetup().createInjector());
        register(registry, new PersistenceIdeSetup().createInjector());
        Injector rulesInjector = new RulesIdeSetup().setScriptServiceUtil(scriptServiceUtil)
                .setScriptEngine(scriptEngine).createInjector();
        register(registry, rulesInjector);
        Injector scriptInjector = new ScriptIdeSetup().setScriptServiceUtil(scriptServiceUtil)
                .setScriptEngine(scriptEngine).createInjector();
        register(registry, scriptInjector);
        typeProviderFactories.add(rulesInjector.getInstance(DisposableTypeProviderFactory.class));
        typeProviderFactories.add(scriptInjector.getInstance(DisposableTypeProviderFactory.class));
        register(registry, new SitemapIdeSetup().createInjector());
        register(registry, new ThingIdeSetup().createInjector());
        return registry;
    }

    private void registerDefaultFactories() {
        if (!Resource.Factory.Registry.INSTANCE.getExtensionToFactoryMap().containsKey("ecore")) {
            Resource.Factory.Registry.INSTANCE.getExtensionToFactoryMap().put("ecore", new EcoreResourceFactoryImpl());
        }
        if (!Resource.Factory.Registry.INSTANCE.getExtensionToFactoryMap().containsKey("xmi")) {
            Resource.Factory.Registry.INSTANCE.getExtensionToFactoryMap().put("xmi", new XMIResourceFactoryImpl());
        }
        if (!Resource.Factory.Registry.INSTANCE.getExtensionToFactoryMap().containsKey("xtextbin")) {
            Resource.Factory.Registry.INSTANCE.getExtensionToFactoryMap().put("xtextbin",
                    new BinaryGrammarResourceFactoryImpl());
        }
        if (!EPackage.Registry.INSTANCE.containsKey(XtextPackage.eNS_URI)) {
            EPackage.Registry.INSTANCE.put(XtextPackage.eNS_URI, XtextPackage.eINSTANCE);
        }
    }

    private void register(IResourceServiceProvider.Registry registry, Injector injector) {
        IResourceServiceProvider resourceServiceProvider = injector.getInstance(IResourceServiceProvider.class);
        FileExtensionProvider extensionProvider = injector.getInstance(FileExtensionProvider.class);
        for (String ext : extensionProvider.getFileExtensions()) {
            if (registry.getExtensionToFactoryMap().containsKey(ext)) {
                if (Objects.equals(extensionProvider.getPrimaryFileExtension(), ext)) {
                    registry.getExtensionToFactoryMap().put(ext, resourceServiceProvider);
                }
            } else {
                registry.getExtensionToFactoryMap().put(ext, resourceServiceProvider);
            }

            IResourceFactory resourceFactory = injector.getInstance(IResourceFactory.class);
            Object replaced = Resource.Factory.Registry.INSTANCE.getExtensionToFactoryMap().put(ext, resourceFactory);
            if (!ownFactories.containsKey(ext)) {
                replacedFactories.put(ext, replaced);
            }
            ownFactories.put(ext, resourceFactory);
        }
    }
}
