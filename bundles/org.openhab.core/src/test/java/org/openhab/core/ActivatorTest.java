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
package org.openhab.core;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;
import org.osgi.service.cm.ConfigurationAdmin;

/**
 * Tests for {@link Activator}.
 *
 * @author Kai Kreuzer - Initial contribution
 */
@ExtendWith(MockitoExtension.class)
@NonNullByDefault
public class ActivatorTest {

    private @Mock @NonNullByDefault({}) BundleContext bundleContext;
    private @Mock @NonNullByDefault({}) ServiceReference<ConfigurationAdmin> configurationAdminReference;
    private @Mock @NonNullByDefault({}) Bundle configurationAdminBundle;
    private @TempDir @NonNullByDefault({}) Path tempDir;

    @BeforeEach
    public void setUp() {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    }

    @Test
    public void configuredFolderLosesOnlyThePermissionsOfOtherUsers() throws IOException {
        Path folder = Files.createDirectory(tempDir.resolve("config"));
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwxrwxr-x"));
        when(bundleContext.getProperty("felix.cm.dir")).thenReturn(folder.toString());

        new Activator().removePermissionsOfOthersFromConfigurationFolder(bundleContext, configurationAdminReference);

        assertEquals(PosixFilePermissions.fromString("rwxrwx---"), Files.getPosixFilePermissions(folder));
    }

    @Test
    public void folderKeepsSetgidAndStickyBits() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("unix"));
        Path folder = Files.createDirectory(tempDir.resolve("config"));
        Files.setAttribute(folder, "unix:mode", 03775);
        assumeTrue(((int) Files.getAttribute(folder, "unix:mode") & 07777) == 03775,
                "The setgid and sticky bits cannot be set here");
        when(bundleContext.getProperty("felix.cm.dir")).thenReturn(folder.toString());

        new Activator().removePermissionsOfOthersFromConfigurationFolder(bundleContext, configurationAdminReference);

        assertEquals(03770, (int) Files.getAttribute(folder, "unix:mode") & 07777);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = { "settings" })
    public void relativeAndDefaultFolderAreInTheDataAreaOfConfigurationAdmin(@Nullable String location)
            throws IOException {
        Path dataArea = Files.createDirectory(tempDir.resolve("data"));
        Path folder = Files.createDirectory(dataArea.resolve(location != null ? location : "config"));
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwxr-xr-x"));
        when(bundleContext.getProperty("felix.cm.dir")).thenReturn(location);
        when(configurationAdminReference.getBundle()).thenReturn(configurationAdminBundle);
        when(configurationAdminBundle.getDataFile(anyString()))
                .thenAnswer(invocation -> dataArea.resolve(invocation.<String> getArgument(0)).toFile());

        new Activator().removePermissionsOfOthersFromConfigurationFolder(bundleContext, configurationAdminReference);

        assertEquals(PosixFilePermissions.fromString("rwxr-x---"), Files.getPosixFilePermissions(folder));
    }

    @Test
    public void missingFolderIsNotCreated() {
        Path folder = tempDir.resolve("config");
        when(bundleContext.getProperty("felix.cm.dir")).thenReturn(folder.toString());

        new Activator().removePermissionsOfOthersFromConfigurationFolder(bundleContext, configurationAdminReference);

        assertFalse(Files.exists(folder));
    }
}
