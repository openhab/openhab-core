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
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.lsp4j.InitializeParams;
import org.eclipse.lsp4j.InitializeResult;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.eclipse.xtext.ide.server.LanguageServerImpl;

import com.google.inject.Inject;

/**
 * Language server that takes the client's name for the config folder from the workspace folders it sends with
 * initialize. The name cannot always be guessed from the URI, such as for a folder name with a dot.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class ConfigFolderLanguageServer extends LanguageServerImpl {

    private final MappingUriExtensions uriExtensions;

    @Inject
    public ConfigFolderLanguageServer(MappingUriExtensions uriExtensions) {
        this.uriExtensions = uriExtensions;
    }

    @Override
    public @NonNullByDefault({}) CompletableFuture<InitializeResult> initialize(InitializeParams params) {
        List<WorkspaceFolder> workspaceFolders = params.getWorkspaceFolders();
        List<String> roots = workspaceFolders == null || workspaceFolders.isEmpty()
                ? Stream.ofNullable(params.getRootUri()).toList()
                : workspaceFolders.stream().filter(Objects::nonNull).map(WorkspaceFolder::getUri)
                        .filter(Objects::nonNull).toList();
        uriExtensions.setClientRoot(roots);
        return super.initialize(params);
    }
}
