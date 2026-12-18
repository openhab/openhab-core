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
package org.openhab.core.storage.json.internal;

import static java.util.Objects.requireNonNull;
import static org.hamcrest.CoreMatchers.*;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Collections;
import java.util.Comparator;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.openhab.core.OpenHAB;
import org.openhab.core.auth.UserRegistry;
import org.openhab.core.common.registry.AbstractRegistry;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.library.CoreItemFactory;
import org.openhab.core.library.items.SwitchItem;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.openhab.core.test.java.JavaOSGiTest;
import org.osgi.service.cm.ConfigurationAdmin;
import org.osgi.service.component.runtime.ServiceComponentRuntime;
import org.osgi.service.component.runtime.dto.ComponentDescriptionDTO;

/**
 * @author Simon Kaufmann - Initial contribution
 * @author Kai Kreuzer - Verify managed item recovery after storage service restart
 * @author Dan Cunningham - Verify saved settings apply without restarting the service
 * @author Kai Kreuzer - Verify that other users get no access to the database
 */
@NonNullByDefault
public class JsonStorageServiceOSGiTest extends JavaOSGiTest {

    private static final String KEY1 = "Key1";
    private static final String KEY2 = "Key2";

    private @NonNullByDefault({}) StorageService storageService;
    private @NonNullByDefault({}) Storage<PersistedItem> storage;

    @BeforeEach
    public void setUp() {
        storageService = getService(StorageService.class);
        storage = storageService.getStorage(UUID.randomUUID().toString(), this.getClass().getClassLoader());
    }

    @AfterEach
    public void tearDown() throws IOException {
        unregisterService(storageService);
    }

    @AfterAll
    public static void afterClass() throws IOException {
        // clean up database files ...
        final Path userData = Path.of(OpenHAB.getUserDataFolder());
        if (Files.exists(userData)) {
            try (Stream<Path> walk = Files.walk(userData)) {
                walk.sorted(Comparator.reverseOrder()).map(Path::toFile).forEach(File::delete);
            }
        }
        final Path config = Path.of(OpenHAB.getConfigFolder());
        if (Files.exists(config)) {
            try (Stream<Path> walk = Files.walk(config)) {
                walk.sorted(Comparator.reverseOrder()).map(Path::toFile).forEach(File::delete);
            }
        }
    }

    @Test
    public void testOnlyAlphanumericCharsInFileName() {
        JsonStorageService st = (JsonStorageService) storageService;

        String escaped = st.urlEscapeUnwantedChars("Strange:File-Name~with#Chars");
        assertEquals("Strange%3AFile-Name%7Ewith%23Chars", escaped);

        // test cut after 127 chars
        escaped = st.urlEscapeUnwantedChars(
                "AveryLongFileNameThatNeverEndsAveryLongFileNameThatNeverEndsAveryLongFileNameThatNeverEndsAveryLongFileNameThatNeverEndsAveryLongFileNameThatNeverEnds.json");
        assertEquals(
                "AveryLongFileNameThatNeverEndsAveryLongFileNameThatNeverEndsAveryLongFileNameThatNeverEndsAveryLongFileNameThatNeverEndsAveryLo",
                escaped);

        // test with valid file name
        escaped = st.urlEscapeUnwantedChars("Allowed.File.Name123");
        assertEquals("Allowed.File.Name123", escaped);
    }

    @Test
    public void testDatabaseFoldersGiveOtherUsersNoPermissions() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        Path dbFolder = Path.of(OpenHAB.getUserDataFolder(), "jsondb");

        assertNoPermissionsForOtherUsers(dbFolder);
        assertNoPermissionsForOtherUsers(dbFolder.resolve("backup"));
    }

    @Test
    public void testDatabaseFilesGiveOtherUsersNoPermissions() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        String name = UUID.randomUUID().toString();
        JsonStorage<String> stringStorage = (JsonStorage<String>) storageService.<String> getStorage(name);

        // until the default number of backups applies again after a test that changed it
        waitForAssert(() -> {
            stringStorage.put(KEY1, UUID.randomUUID().toString());
            stringStorage.flush();
            assertNotEquals(0, backupFileCount(name));
        }, 15_000, 50);

        assertNoPermissionsForOtherUsers(Path.of(OpenHAB.getUserDataFolder(), "jsondb", name + ".json"));
        try (Stream<Path> files = Files.list(Path.of(OpenHAB.getUserDataFolder(), "jsondb", "backup"))) {
            for (Path backup : files.filter(file -> file.getFileName().toString().endsWith("--" + name + ".json"))
                    .toList()) {
                assertNoPermissionsForOtherUsers(backup);
            }
        }
    }

    @Test
    public void testSerialization() {
        assertThat(storage.getKeys().size(), is(0));

        storage.put(KEY1, new PersistedItem(CoreItemFactory.STRING, List.of("LIGHT", "GROUND_FLOOR")));
        storage.put(KEY2, new PersistedItem(CoreItemFactory.NUMBER, List.of("TEMPERATURE", "OUTSIDE")));
        assertThat(storage.getKeys().size(), is(2));

        storage.remove(KEY1);
        storage.remove(KEY2);
        assertThat(storage.getKeys().size(), is(0));
    }

    @Test
    public void testOverride() {
        PersistedItem pItem;

        assertThat(storage.getKeys().size(), is(0));

        pItem = storage.put(KEY1, new PersistedItem(CoreItemFactory.STRING, List.of("LIGHT", "GROUND_FLOOR")));
        assertThat(storage.getKeys().size(), is(1));
        assertThat(pItem, is(nullValue()));

        pItem = storage.get(KEY1);
        assertThat(pItem, is(notNullValue()));
        assertThat(pItem.itemType, is(CoreItemFactory.STRING));

        pItem = storage.put(KEY1, new PersistedItem(CoreItemFactory.NUMBER, List.of("TEMPERATURE")));
        assertThat(pItem, is(notNullValue()));
        assertThat(storage.getKeys().size(), is(1));
        assertThat(pItem.itemType, is(CoreItemFactory.STRING));
        pItem = storage.get(KEY1);
        assertThat(pItem, is(notNullValue()));
        assertThat(pItem.itemType, is(CoreItemFactory.NUMBER));

        storage.remove(KEY1);
        assertThat(storage.getKeys().size(), is(0));
    }

    @Test
    public void testClassloader() {
        Storage<String> storageWithoutClassloader = storageService.getStorage("storageWithoutClassloader");
        storageWithoutClassloader.put(KEY1, "Value");

        assertThat(storageWithoutClassloader.get(KEY1), is(equalTo("Value")));
    }

    @Test
    public void testConfiguration() {
        Storage<DummyObject> storageWithoutClassloader = storageService.getStorage("storage");

        DummyObject dummy = new DummyObject();
        dummy.configuration.put("bigDecimal", new BigDecimal(3));

        storageWithoutClassloader.put("configuration", dummy);

        @SuppressWarnings("null")
        Object bigDecimal = storageWithoutClassloader.get("configuration").configuration.get("bigDecimal");
        assertThat(bigDecimal instanceof BigDecimal, is(true));
    }

    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void managedItemsReturnAfterJsonStorageServiceRestarts() throws Exception {
        ItemRegistry items = requireNonNull(getService(ItemRegistry.class));
        ((AbstractRegistry<?, ?, ?>) items).waitForCompletedAsyncActivationTasks();
        ServiceComponentRuntime scr = requireNonNull(getService(ServiceComponentRuntime.class));
        ComponentDescriptionDTO jsonStorage = requireNonNull(
                scr.getComponentDescriptionDTO(getBundleContext().getBundle(), "org.openhab.core.storage.json"));
        String groupName = "JsonStorageRestartGroup";
        String switchName = "JsonStorageRestartSwitch";
        SwitchItem original = new SwitchItem(switchName);
        original.setLabel("Light in the hall");
        original.addTag("Light");
        original.addGroupName(groupName);

        try {
            items.add(new GroupItem(groupName));
            items.add(original);
            assertSame(original, items.get(switchName));

            try {
                scr.disableComponent(jsonStorage).getValue();
                waitForAssert(() -> {
                    assertNull(items.get(switchName));
                    assertNull(items.get(groupName));
                });
            } finally {
                scr.enableComponent(jsonStorage).getValue();
            }

            waitForAssert(() -> {
                SwitchItem restored = assertInstanceOf(SwitchItem.class, items.get(switchName));
                GroupItem restoredGroup = assertInstanceOf(GroupItem.class, items.get(groupName));
                assertNotSame(original, restored);
                assertEquals("Light in the hall", restored.getLabel());
                assertEquals(Set.of("Light"), restored.getTags());
                assertEquals(List.of(groupName), restored.getGroupNames());
                assertSame(restored, restoredGroup.getMembers().stream().findFirst().orElseThrow());
                assertEquals(1, restoredGroup.getMembers().size());
            }, 15_000, 50);
        } finally {
            items.remove(switchName);
            items.remove(groupName);
        }
    }

    /**
     * Saving the settings used to restart the service, and with it every component keeping data in a storage. The user
     * registry then looked empty for a moment, which made the login page offer to create a new administrator.
     */
    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void savedSettingsApplyWithoutRestartingTheService() throws Exception {
        UserRegistry userRegistry = requireNonNull(getService(UserRegistry.class));
        ConfigurationAdmin configAdmin = requireNonNull(getService(ConfigurationAdmin.class));
        org.osgi.service.cm.Configuration settings = configAdmin.getConfiguration("org.openhab.storage.json", null);
        String name = "settings-" + UUID.randomUUID();
        JsonStorage<String> existing = (JsonStorage<String>) storageService.<String> getStorage(name);

        try {
            settings.update(new Hashtable<>(Map.of("backup_files", "0")));

            // once the storage has the new setting, a write leaves no backup behind
            waitForAssert(() -> {
                existing.put(KEY1, UUID.randomUUID().toString());
                existing.flush();
                assertEquals(0, backupFileCount(name));
            }, 15_000, 50);
            assertSame(storageService, getService(StorageService.class));
            assertSame(userRegistry, getService(UserRegistry.class));
        } finally {
            settings.delete();
        }
    }

    private static long backupFileCount(String storageName) {
        try (Stream<Path> files = Files.list(Path.of(OpenHAB.getUserDataFolder(), "jsondb", "backup"))) {
            return files.filter(file -> file.getFileName().toString().endsWith("--" + storageName + ".json")).count();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void assertNoPermissionsForOtherUsers(Path path) throws IOException {
        Set<PosixFilePermission> others = Set.of(PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_WRITE,
                PosixFilePermission.OTHERS_EXECUTE);
        Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(path);
        assertTrue(Collections.disjoint(permissions, others),
                path + " has the permissions " + PosixFilePermissions.toString(permissions));
    }

    public static class DummyObject {
        private final Configuration configuration = new Configuration();
    }

    public static class PersistedItem {

        public @Nullable String itemType;
        public @Nullable List<String> groupNames;
        public @Nullable String baseItemType;

        /**
         * Package protected default constructor to allow reflective instantiation.
         *
         * !!! DO NOT REMOVE - Gson needs it !!!
         */
        PersistedItem() {
        }

        public PersistedItem(String itemType, List<String> groupNames) {
            this(itemType, groupNames, null);
        }

        public PersistedItem(String itemType, List<String> groupNames, @Nullable String baseItemType) {
            this.itemType = itemType;
            this.groupNames = groupNames;
            this.baseItemType = baseItemType;
        }
    }
}
