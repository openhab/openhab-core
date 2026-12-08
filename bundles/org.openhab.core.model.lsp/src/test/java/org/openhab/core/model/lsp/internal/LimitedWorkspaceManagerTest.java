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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.RETURNS_MOCKS;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import org.eclipse.emf.common.util.URI;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.eclipse.xtext.ide.server.Document;
import org.eclipse.xtext.ide.server.WorkspaceManager;
import org.eclipse.xtext.util.CancelIndicator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.openhab.core.OpenHAB;
import org.openhab.core.model.script.ScriptServiceUtil;
import org.openhab.core.model.script.engine.ScriptEngine;

import com.google.inject.Guice;
import com.google.inject.Injector;

/**
 * Tests for {@link LimitedWorkspaceManager}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
@Timeout(value = 60, unit = TimeUnit.SECONDS)
public class LimitedWorkspaceManagerTest {

    private static final String CLIENT_ROOT = "file:///home/user/openhab-conf";
    private static final String SECRET = "secret-7d1c0e";

    private @TempDir @NonNullByDefault({}) Path configFolder;
    private @Nullable String previousConfigFolder;

    @BeforeEach
    public void setUp() {
        previousConfigFolder = System.setProperty(OpenHAB.CONFIG_DIR_PROG_ARGUMENT, configFolder.toString());
    }

    @AfterEach
    public void tearDown() {
        String previousConfigFolder = this.previousConfigFolder;
        if (previousConfigFolder == null) {
            System.clearProperty(OpenHAB.CONFIG_DIR_PROG_ARGUMENT);
        } else {
            System.setProperty(OpenHAB.CONFIG_DIR_PROG_ARGUMENT, previousConfigFolder);
        }
    }

    @Test
    public void keepsTheTextOfDocumentsOutOfExceptionMessages() throws IOException {
        Path items = Files.createDirectories(configFolder.resolve("items"));
        Files.writeString(items.resolve("disk.items"), "Switch OnDisk // " + SECRET + "\n");
        Injector injector = Guice.createInjector(new RuntimeServerModule(
                new RegistryProvider(mock(ScriptServiceUtil.class, RETURNS_MOCKS), mock(ScriptEngine.class)),
                new ClientSession(ClientLimits.DEFAULT, "test", () -> {
                })));
        MappingUriExtensions uriExtensions = injector.getInstance(MappingUriExtensions.class);
        WorkspaceManager workspaceManager = injector.getInstance(WorkspaceManager.class);
        uriExtensions.setClientRoot(List.of(CLIENT_ROOT));
        workspaceManager.initialize(List.of(new WorkspaceFolder(CLIENT_ROOT, "conf")), (uri, issues) -> {
        }, CancelIndicator.NullImpl);

        URI onDisk = uriExtensions.toUri(CLIENT_ROOT + "/items/disk.items");
        URI open = uriExtensions.toUri(CLIENT_ROOT + "/items/open.items");
        workspaceManager.didOpen(open, 1, "Switch Open // " + SECRET + "\n").build(CancelIndicator.NullImpl);

        for (URI uri : List.of(onDisk, open)) {
            Document document = Objects.requireNonNull(workspaceManager.doRead(uri, (doc, resource) -> doc));
            // Xtext logs the message of this exception when a client asks for a position the document does not have.
            IndexOutOfBoundsException exception = assertThrows(IndexOutOfBoundsException.class,
                    () -> document.getOffSet(new Position(9999, 0)));
            assertFalse(String.valueOf(exception.getMessage()).contains(SECRET), uri.toString());
        }
    }
}
