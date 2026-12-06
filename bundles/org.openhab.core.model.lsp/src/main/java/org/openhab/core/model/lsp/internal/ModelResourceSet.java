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

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.impl.ResourceFactoryRegistryImpl;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.xtext.resource.IResourceFactory;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.resource.XtextResourceSet;

import com.google.inject.Inject;

/**
 * Resource set that only loads openHAB DSL files. Other file types, such as xmi, are not safe to load from a client.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class ModelResourceSet extends XtextResourceSet {

    @Inject
    public ModelResourceSet(IResourceServiceProvider.Registry languagesRegistry) {
        setResourceFactoryRegistry(new ResourceFactoryRegistryImpl() {
            @Override
            protected Resource.@Nullable Factory delegatedGetFactory(@Nullable URI uri,
                    @Nullable String contentTypeIdentifier) {
                IResourceServiceProvider serviceProvider = languagesRegistry.getResourceServiceProvider(uri);
                return serviceProvider == null ? null : serviceProvider.get(IResourceFactory.class);
            }
        });
    }
}
