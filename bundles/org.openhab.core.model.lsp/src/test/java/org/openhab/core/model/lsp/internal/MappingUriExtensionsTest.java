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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Collection;
import java.util.List;

import org.eclipse.emf.common.util.URI;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 *
 * @author Simon Kaufmann - Initial contribution
 * @author Dan Cunningham - Tests for paths outside the config folder and long URIs
 */
@NonNullByDefault
public class MappingUriExtensionsTest {

    public @TempDir @NonNullByDefault({}) File folder;
    private @NonNullByDefault({}) File confFolder;

    public static Collection<Object[]> data() {
        return List.of(new Object[][] { //
                { "conf", //
                        "file:///q:/conf", //
                        "file:///q:/conf", //
                        "" }, //
                { "conf", //
                        "file:///q:", //
                        "file:///q:", //
                        "" }, //
                { "conf", //
                        "file://fqdn/openhab-conf", //
                        "file://fqdn/openhab-conf", //
                        "" }, //
                { "conf", //
                        "file://fqdn/openhab-conf/conf", //
                        "file://fqdn/openhab-conf/conf", //
                        "" }, //
                { null, //
                        "file:///asdf/conf/items/test.items", //
                        "file:///asdf/conf", //
                        "items/test.items" }, //
                { null, //
                        "file:///asdf/items/test.items", //
                        "file:///asdf", //
                        "items/test.items" }, //
                { null, //
                        "file://fqdn/openhab-conf/conf/items/test.items", //
                        "file://fqdn/openhab-conf/conf", //
                        "items/test.items" }, //
                { null, //
                        "file://fqdn/openhab-conf/items/test.items", //
                        "file://fqdn/openhab-conf", //
                        "items/test.items" },//
        });
    }

    @BeforeEach
    public void setup() throws IOException {
        confFolder = new File(folder, "conf");

        File itemsFolder = new File(confFolder, "items");
        itemsFolder.mkdirs();

        File itemsFile = new File(itemsFolder, "test.items");
        itemsFile.deleteOnExit();
        itemsFile.createNewFile();
    }

    @ParameterizedTest
    @MethodSource("data")
    public void testGuessClientPath(String conf, String request, String expectedClientPath, String expectedUriPath) {
        MappingUriExtensions mapper = createMapper(conf);
        String clientPath = mapper.guessClientPath(request);
        assertEquals(expectedClientPath, clientPath);
    }

    @ParameterizedTest
    @MethodSource("data")
    public void testToUri(String conf, String request, String expectedClientPath, String expectedUriPath) {
        MappingUriExtensions mapper = createMapper(conf);
        URI clientPath = mapper.toUri(request);
        assertEquals(confFolder.toPath().toUri().toString() + expectedUriPath, clientPath.toString());
    }

    @Test
    public void testToUriRejectsOverlongUri() {
        MappingUriExtensions mapper = createMapper("conf");
        assertThrows(IllegalArgumentException.class,
                () -> mapper.toUri("file:///asdf" + "/a".repeat(2048) + "/items/test.items"));
        assertThrows(IllegalArgumentException.class, () -> mapper.toUri("file:///asdf" + "/a".repeat(2048)));
    }

    @Test
    public void testToUriRejectsPathsOutsideConfigFolder() {
        MappingUriExtensions mapper = createMapper("conf");
        assertEquals(confUri(), mapper.toUri("file:///attacker").toString());

        assertThrows(IllegalArgumentException.class,
                () -> mapper.toUri("file:///attacker/../../../../../../../../../../../.."));
        assertThrows(IllegalArgumentException.class, () -> mapper.toUri("file:///attacker/../archive"));
        assertThrows(MappingUriExtensions.UnmappableUriException.class,
                () -> mapper.toUri("file:///attacker/..%2F..%2Farchive"));
        assertTrue(mapper.toUri("file:///attacker/..%252Farchive").toString().startsWith(confUri()));
        assertThrows(IllegalArgumentException.class,
                () -> mapper.toUri("file:///attacker/items/../../archive/test.items"));
    }

    @Test
    public void testToUriKeepsPathsInsideConfigFolder() {
        MappingUriExtensions mapper = createMapper("conf");
        assertEquals(confUri(), mapper.toUri("file:///asdf").toString());

        assertEquals(confUri() + "items/test.items", mapper.toUri("file:///asdf/./items/test.items").toString());
    }

    @Test
    public void testToUriUsesTheClientRoot() {
        MappingUriExtensions mapper = createMapper("conf");
        mapper.setClientRoot(List.of("file:///home/user/openhab.conf"));

        assertEquals(confUri(), mapper.toUri("file:///home/user/openhab.conf").toString());
        assertEquals(confUri() + "items/test.items",
                mapper.toUri("file:///home/user/openhab.conf/items/test.items").toString());
        assertThrows(IllegalArgumentException.class,
                () -> createMapper("conf").toUri("file:///home/user/openhab.conf/other.items"));
    }

    @Test
    public void testToUriStringKeepsSpacesOfTheClientRoot() {
        MappingUriExtensions mapper = createMapper("conf");
        mapper.setClientRoot(List.of("file:///Users/me/My%20Config/openhab.conf"));

        URI uri = mapper.toUri("file:///Users/me/My%20Config/openhab.conf/items/test.items");
        assertEquals(confUri() + "items/test.items", uri.toString());
        assertEquals("file:///Users/me/My%20Config/openhab.conf/items/test.items", mapper.toUriString(uri));
    }

    @Test
    public void testToUriOnlyMapsFilesInsideTheClientRoot() {
        MappingUriExtensions mapper = createMapper("conf");
        mapper.setClientRoot(List.of("file:///home/user/openhab-conf"));

        assertThrows(MappingUriExtensions.UnmappableUriException.class,
                () -> mapper.toUri("file:///home/evil/openhab-conf/items/test.items"));
        assertEquals(confUri() + "items/test.items",
                mapper.toUri("file:///home/user/openhab-conf/items/test.items").toString());
    }

    @Test
    public void testToUriOnlyMapsNetworkPathsInsideTheClientRoot() {
        MappingUriExtensions mapper = createMapper("conf");
        mapper.setClientRoot(List.of("file:///home/user/openhab-conf"));
        assertThrows(MappingUriExtensions.UnmappableUriException.class,
                () -> mapper.toUri("file://host/share/openhab-conf/items/test.items"));

        MappingUriExtensions shareMapper = createMapper("conf");
        shareMapper.setClientRoot(List.of("file://openhabian/openHAB-conf"));
        assertEquals(confUri() + "items/test.items",
                shareMapper.toUri("file://openhabian/openHAB-conf/items/test.items").toString());
        assertEquals("file://openhabian/openHAB-conf/items/test.items",
                shareMapper.toUriString(shareMapper.toUri("file://openhabian/openHAB-conf/items/test.items")));
        assertThrows(MappingUriExtensions.UnmappableUriException.class,
                () -> shareMapper.toUri("file://attacker01/openHAB-conf/items/test.items"));
    }

    @Test
    public void testToUriIgnoresAClientRootWithParentSegments() {
        MappingUriExtensions mapper = createMapper("conf");
        mapper.setClientRoot(List.of("file:///c/../../.."));

        assertEquals(confUri() + "items/test.items", mapper.toUri("file:///c/items/test.items").toString());
    }

    @Test
    public void testToUriFindsTheConfigFolderAmongWorkspaceFolders() {
        MappingUriExtensions mapper = createMapper("conf");
        mapper.setClientRoot(List.of("file:///home/user/notes", "file:///mnt/openhab/conf"));

        assertThrows(IllegalArgumentException.class, () -> mapper.toUri("file:///home/user/notes/todo.items"));
        URI uri = mapper.toUri("file:///mnt/openhab/conf/items/test.items");
        assertEquals(confUri() + "items/test.items", uri.toString());
        assertEquals("file:///mnt/openhab/conf/items/test.items", mapper.toUriString(uri));
        assertThrows(IllegalArgumentException.class, () -> mapper.toUri("file:///home/user/notes/items/test.items"));
    }

    @Test
    public void testToUriTakesTheServersOwnFolderAmongWorkspaceFolders() {
        MappingUriExtensions mapper = createMapper("conf");
        mapper.setClientRoot(List.of("file:///home/user/notes", confUri()));

        assertThrows(IllegalArgumentException.class, () -> mapper.toUri("file:///home/user/notes/items/test.items"));
        URI uri = mapper.toUri(confUri() + "items/test.items");
        assertEquals(confUri() + "items/test.items", uri.toString());
        assertEquals(confUri() + "items/test.items", mapper.toUriString(uri));
    }

    @Test
    public void testToUriWithoutClientRoot() {
        MappingUriExtensions mapper = createMapper("conf");

        assertThrows(IllegalArgumentException.class, () -> mapper.toUri("file:///usr/lib/python3.10"));
        assertThrows(IllegalArgumentException.class, () -> mapper.toUri("file:///elsewhere/other.items"));
        assertEquals(confUri() + "items/test.items", mapper.toUri("file:///c/items/test.items").toString());
        assertEquals("file:///c/items/test.items", mapper.toUriString(URI.createURI(confUri() + "items/test.items")));
    }

    @Test
    public void testToUriDoesNotLookForFilesOutsideConfigFolder() throws IOException {
        File archiveFolder = new File(folder, "archive");
        archiveFolder.mkdirs();
        new File(archiveFolder, "old.items").createNewFile();
        MappingUriExtensions mapper = createMapper("conf");

        assertNull(mapper.guessClientPath("file:///c/%2E%2E/archive/old.items"));
    }

    @Test
    public void testToUriRejectsParentSegments() throws IOException {
        File outsideFolder = new File(folder, "outside");
        outsideFolder.mkdirs();
        try {
            Files.createSymbolicLink(new File(confFolder, "link").toPath(), outsideFolder.toPath());
        } catch (IOException | UnsupportedOperationException e) {
            // The URI is rejected without looking at the file system, so the test does not need the link.
        }
        MappingUriExtensions mapper = createMapper("conf");
        assertEquals(confUri(), mapper.toUri("file:///c").toString());

        assertThrows(IllegalArgumentException.class, () -> mapper.toUri("file:///c/link/../test.items"));
        assertThrows(IllegalArgumentException.class, () -> createMapper("conf").toUri("file:///c/.."));
    }

    @Test
    public void testToUriRejectsUrisThatAreNotValid() {
        MappingUriExtensions mapper = createMapper("conf");
        mapper.setClientRoot(List.of("file:///home/user/openhab-conf"));

        assertThrows(MappingUriExtensions.UnmappableUriException.class,
                () -> mapper.toUri("file:///home/user/openhab-conf/items/%zz.items"));
        assertThrows(MappingUriExtensions.UnmappableUriException.class,
                () -> mapper.toUri("file:///home/user/openhab-conf/items/x%00.items"));
        assertThrows(MappingUriExtensions.UnmappableUriException.class,
                () -> createMapper("conf").toUri("file:///home/user/openhab-conf/items/%zz.items"));
    }

    @Test
    public void testToUriRejectsUnknownFileOutsideClientFolder() {
        MappingUriExtensions mapper = createMapper("conf");
        assertEquals(confUri(), mapper.toUri("file:///home/user/openhab-conf").toString());

        assertThrows(IllegalArgumentException.class, () -> mapper.toUri("file:///elsewhere/other.items"));
        assertEquals(confUri() + "items/test.items",
                mapper.toUri("file:///home/user/openhab-conf/items/test.items").toString());
    }

    private String confUri() {
        return confFolder.toPath().toUri().toString();
    }

    private MappingUriExtensions createMapper(String conf) {
        return new MappingUriExtensions(conf) {
            @Override
            protected String calcServerLocation(@Nullable String configFolder) {
                // ensure test execution is independent from the current working directory
                return removeTrailingSlash(confFolder.toPath().toUri().toString());
            }
        };
    }
}
