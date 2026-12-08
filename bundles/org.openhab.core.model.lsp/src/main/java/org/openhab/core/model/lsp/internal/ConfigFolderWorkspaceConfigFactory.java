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

import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.eclipse.xtext.ide.server.IMultiRootWorkspaceConfigFactory;
import org.eclipse.xtext.workspace.FileProjectConfig;
import org.eclipse.xtext.workspace.IWorkspaceConfig;
import org.eclipse.xtext.workspace.WorkspaceConfig;

import com.google.inject.Inject;

/**
 * Workspace config factory that makes a single project for the config folder, whatever workspace folders a client
 * names. The language server only serves the config folder, and Xtext builds a project only when it is new, so a client
 * cannot make the server index the config folder again by changing its workspace folders.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class ConfigFolderWorkspaceConfigFactory implements IMultiRootWorkspaceConfigFactory {

    static final String PROJECT_NAME = "conf";

    private final MappingUriExtensions uriExtensions;

    @Inject
    public ConfigFolderWorkspaceConfigFactory(MappingUriExtensions uriExtensions) {
        this.uriExtensions = uriExtensions;
    }

    @Override
    public @NonNullByDefault({}) IWorkspaceConfig getWorkspaceConfig(List<WorkspaceFolder> workspaceFolders) {
        FileProjectConfig project = new FileProjectConfig(uriExtensions.getConfigFolderUri(), PROJECT_NAME);
        project.addSourceFolder(".");
        WorkspaceConfig workspaceConfig = new WorkspaceConfig();
        workspaceConfig.addProject(project);
        return workspaceConfig;
    }
}
