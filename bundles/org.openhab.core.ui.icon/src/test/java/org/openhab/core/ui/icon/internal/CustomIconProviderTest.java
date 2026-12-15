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
package org.openhab.core.ui.icon.internal;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.openhab.core.OpenHAB.CONFIG_DIR_PROG_ARGUMENT;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.openhab.core.i18n.TranslationProvider;
import org.openhab.core.ui.icon.IconSet.Format;

/**
 * Tests for {@link CustomIconProvider}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@ExtendWith(MockitoExtension.class)
@NonNullByDefault
public class CustomIconProviderTest {

    private static final String ICON_SET = "classic";

    private @TempDir @NonNullByDefault({}) Path tempDir;
    private @NonNullByDefault({}) Path iconSetFolder;
    private @Nullable String configFolder;

    private @Mock @NonNullByDefault({}) TranslationProvider i18nProviderMock;
    private @NonNullByDefault({}) CustomIconProvider provider;

    @BeforeEach
    public void setUp() throws IOException {
        provider = new CustomIconProvider(i18nProviderMock);
        configFolder = System.getProperty(CONFIG_DIR_PROG_ARGUMENT);
        System.setProperty(CONFIG_DIR_PROG_ARGUMENT, tempDir.resolve("conf").toString());
        iconSetFolder = Files.createDirectories(tempDir.resolve("conf/icons").resolve(ICON_SET));
        Files.writeString(Files.createDirectories(iconSetFolder.resolve("lamps")).resolve("lamp.svg"), "lamp");
        Files.writeString(Files.createDirectories(tempDir.resolve("private/pictures")).resolve("secret.svg"), "secret");
        Files.writeString(Files.createDirectories(tempDir.resolve("conf/services")).resolve("secret.svg"), "secret");
    }

    @AfterEach
    public void tearDown() {
        String configFolder = this.configFolder;
        if (configFolder != null) {
            System.setProperty(CONFIG_DIR_PROG_ARGUMENT, configFolder);
        } else {
            System.clearProperty(CONFIG_DIR_PROG_ARGUMENT);
        }
    }

    @Test
    public void testIconInSubFolderOfIconSetIsProvided() throws IOException {
        assertEquals("lamp", readIcon("lamp", ICON_SET));
        assertEquals("lamp", readIcon("lamp", ICON_SET + "/lamps"));
        assertNull(provider.hasIcon("lamp", ICON_SET, Format.PNG));
    }

    @Test
    public void testUnknownIconSetProvidesNoIcon() throws IOException {
        assertNoIcon("lamp", "unknown");
    }

    @ParameterizedTest
    @ValueSource(strings = { "..", "../..", "../../private", "classic/../../../private", "\0" })
    public void testIconSetIdOutsideOfIconsFolderProvidesNoIcon(String iconSetId) throws IOException {
        assertNoIcon("secret", iconSetId);
    }

    @Test
    public void testAbsoluteIconSetIdProvidesNoIcon() throws IOException {
        assertNoIcon("secret", tempDir.resolve("private").toAbsolutePath().toString());
    }

    @Test
    public void testLinksInsideIconsFolderAreFollowed() throws IOException {
        Path shared = Files.createDirectories(tempDir.resolve("conf/icons/shared"));
        Files.writeString(shared.resolve("bulb.svg"), "bulb");
        createSymbolicLink(iconSetFolder.resolve("pack"), Path.of("../shared"));
        createSymbolicLink(iconSetFolder.resolve("light.svg"), Path.of("lamps/lamp.svg"));

        assertEquals("bulb", readIcon("bulb", ICON_SET));
        assertEquals("lamp", readIcon("light", ICON_SET));
    }

    @Test
    public void testLinkedIconsFolderIsFollowed() throws IOException {
        Path icons = tempDir.resolve("elsewhere/icons");
        Files.writeString(Files.createDirectories(icons.resolve(ICON_SET)).resolve("bulb.svg"), "bulb");
        Files.createDirectories(tempDir.resolve("conf2"));
        createSymbolicLink(tempDir.resolve("conf2/icons"), icons);
        System.setProperty(CONFIG_DIR_PROG_ARGUMENT, tempDir.resolve("conf2").toString());

        assertEquals("bulb", readIcon("bulb", ICON_SET));
    }

    @Test
    public void testLinksLeadingOutOfIconsFolderAreNotFollowed() throws IOException {
        Path pictures = tempDir.resolve("private/pictures");
        createSymbolicLink(iconSetFolder.resolve("secret.svg"), pictures.resolve("secret.svg"));
        createSymbolicLink(iconSetFolder.resolve("pictures"), pictures);
        createSymbolicLink(tempDir.resolve("conf/icons/hop.svg"), pictures.resolve("secret.svg"));
        createSymbolicLink(iconSetFolder.resolve("chain.svg"), Path.of("../hop.svg"));
        createSymbolicLink(tempDir.resolve("conf/icons/linked"), pictures);
        // a link that leaves the icons folder is not followed, even where it leads back in
        Files.writeString(Files.createDirectories(tempDir.resolve("conf/icons/shared")).resolve("bulb.svg"), "bulb");
        createSymbolicLink(tempDir.resolve("private/back"), tempDir.resolve("conf/icons/shared"));
        createSymbolicLink(iconSetFolder.resolve("out"), tempDir.resolve("private"));

        assertNoIcon("secret", ICON_SET);
        assertNoIcon("secret", ICON_SET + "/pictures");
        assertNoIcon("chain", ICON_SET);
        assertNoIcon("secret", "linked");
        assertNoIcon("bulb", ICON_SET);
        assertEquals("lamp", readIcon("lamp", ICON_SET));
    }

    @Test
    public void testBrokenLinksAndLoopsAreSkipped() throws IOException {
        for (int i = 0; i < 10; i++) {
            createSymbolicLink(iconSetFolder.resolve("broken" + i + ".svg"), Path.of("missing.svg"));
            createSymbolicLink(iconSetFolder.resolve("loop" + i), Path.of("."));
        }

        assertNoIcon("broken0", ICON_SET);
        assertEquals("lamp", readIcon("lamp", ICON_SET));
    }

    private void createSymbolicLink(Path link, Path target) throws IOException {
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException | IOException e) {
            assumeTrue(false, "Symbolic links cannot be created: " + e.getMessage());
        }
    }

    private String readIcon(String category, String iconSetId) throws IOException {
        assertNotNull(provider.hasIcon(category, iconSetId, Format.SVG));
        try (InputStream is = provider.getIcon(category, iconSetId, null, Format.SVG)) {
            assertNotNull(is);
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private void assertNoIcon(String category, String iconSetId) throws IOException {
        assertNull(provider.hasIcon(category, iconSetId, Format.SVG));
        try (InputStream is = provider.getIcon(category, iconSetId, null, Format.SVG)) {
            assertNull(is);
        }
    }
}
