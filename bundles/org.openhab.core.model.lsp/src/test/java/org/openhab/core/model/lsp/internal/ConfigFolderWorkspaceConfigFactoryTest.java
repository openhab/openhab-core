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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.openhab.core.model.lsp.internal.ConfigFolderWorkspaceConfigFactory.PROJECT_NAME;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

import org.eclipse.emf.common.util.URI;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.eclipse.xtext.workspace.IProjectConfig;
import org.eclipse.xtext.workspace.IWorkspaceConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link ConfigFolderWorkspaceConfigFactory}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class ConfigFolderWorkspaceConfigFactoryTest {

    private static final String ROOT = "file:///home/user/openhab-conf";

    private @TempDir @NonNullByDefault({}) Path configFolder;
    private @NonNullByDefault({}) MappingUriExtensions uriExtensions;
    private @NonNullByDefault({}) ConfigFolderWorkspaceConfigFactory factory;

    @BeforeEach
    public void setUp() {
        uriExtensions = new MappingUriExtensions("conf") {
            @Override
            protected String calcServerLocation(@Nullable String folder) {
                return removeTrailingSlash(configFolder.toUri().toString());
            }
        };
        factory = new ConfigFolderWorkspaceConfigFactory(uriExtensions);
    }

    @Test
    public void makesOneProjectForTheConfigFolderWhateverTheClientNames() {
        IWorkspaceConfig workspaceConfig = factory.getWorkspaceConfig(List.of(
                new WorkspaceFolder("file:///home/user/notes", "notes"), new WorkspaceFolder(ROOT, "conf"),
                new WorkspaceFolder(ROOT + "/items", "items"), new WorkspaceFolder(ROOT + "/../../..", "root")));

        assertEquals(List.of(PROJECT_NAME), projectNames(workspaceConfig));
        assertEquals(uriExtensions.getConfigFolderUri(),
                Objects.requireNonNull(workspaceConfig.findProjectByName(PROJECT_NAME)).getPath());
        assertEquals(List.of(PROJECT_NAME), projectNames(factory.getWorkspaceConfig(List.of())));
    }

    @Test
    public void containsTheMappedFilesOfTheClient() {
        uriExtensions.setClientRoot(List.of(ROOT));
        URI file = uriExtensions.toUri(ROOT + "/items/test.items");

        IProjectConfig project = factory.getWorkspaceConfig(List.of()).findProjectContaining(file);

        assertEquals(PROJECT_NAME, Objects.requireNonNull(project).getName());
    }

    private static List<String> projectNames(IWorkspaceConfig workspaceConfig) {
        // Xtext adds a project of its own for files outside of all others.
        return workspaceConfig.getProjects().stream().map(IProjectConfig::getName)
                .filter(name -> !name.startsWith("__")).sorted().toList();
    }
}
