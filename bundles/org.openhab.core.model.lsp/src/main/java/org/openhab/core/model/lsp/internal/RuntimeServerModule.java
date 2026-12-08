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

import java.util.concurrent.ExecutorService;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.lsp4j.services.LanguageServer;
import org.eclipse.xtext.ide.server.DefaultProjectDescriptionFactory;
import org.eclipse.xtext.ide.server.ILanguageServerShutdownAndExitHandler;
import org.eclipse.xtext.ide.server.IMultiRootWorkspaceConfigFactory;
import org.eclipse.xtext.ide.server.IProjectDescriptionFactory;
import org.eclipse.xtext.ide.server.LanguageServerImpl;
import org.eclipse.xtext.ide.server.UriExtensions;
import org.eclipse.xtext.ide.server.WorkspaceManager;
import org.eclipse.xtext.ide.server.concurrent.IRequestManager;
import org.eclipse.xtext.resource.IContainer;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.resource.XtextResourceSet;
import org.eclipse.xtext.resource.containers.ProjectDescriptionBasedContainerManager;
import org.openhab.core.OpenHAB;

import com.google.inject.AbstractModule;

/**
 * This class configures the injector for the Language Server.
 *
 * @author Simon Kaufmann - Initial contribution
 */
@NonNullByDefault
public class RuntimeServerModule extends AbstractModule {

    private final RegistryProvider registryProvider;
    private final ClientSession session;

    public RuntimeServerModule(RegistryProvider registryProvider, ClientSession session) {
        this.registryProvider = registryProvider;
        this.session = session;
    }

    @Override
    protected void configure() {
        binder().bind(ExecutorService.class).toProvider(ClientExecutorServiceProvider.class);

        MappingUriExtensions uriExtensions = new MappingUriExtensions(OpenHAB.getConfigFolder());
        bind(UriExtensions.class).toInstance(uriExtensions);
        bind(IRequestManager.class).to(ReleasingRequestManager.class);
        bind(LanguageServer.class).to(LanguageServerImpl.class);
        bind(IResourceServiceProvider.Registry.class).toProvider(registryProvider);
        bind(XtextResourceSet.class).to(ModelResourceSet.class);
        bind(IMultiRootWorkspaceConfigFactory.class).to(ConfigFolderWorkspaceConfigFactory.class);
        bind(IProjectDescriptionFactory.class).to(DefaultProjectDescriptionFactory.class);
        bind(IContainer.Manager.class).to(ProjectDescriptionBasedContainerManager.class);
        bind(ILanguageServerShutdownAndExitHandler.class).to(ILanguageServerShutdownAndExitHandler.NullImpl.class);
        bind(MappingUriExtensions.class).toInstance(uriExtensions);
        bind(LanguageServerImpl.class).to(ConfigFolderLanguageServer.class);
        bind(WorkspaceManager.class).to(LimitedWorkspaceManager.class);
        bind(ClientSession.class).toInstance(session);
    }
}
