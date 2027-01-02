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

import java.io.File;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.OpenHAB;
import org.openhab.core.config.core.ConfigurableService;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.openhab.core.storage.json.internal.migration.BridgeImplTypeMigrator;
import org.openhab.core.storage.json.internal.migration.PersistedTransformationTypeMigrator;
import org.openhab.core.storage.json.internal.migration.RenamingTypeMigrator;
import org.openhab.core.storage.json.internal.migration.ThingImplTypeMigrator;
import org.openhab.core.storage.json.internal.migration.TypeMigrator;
import org.osgi.framework.Constants;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * This implementation of {@link StorageService} provides a mechanism to store
 * data in JSON files.
 *
 * @author Chris Jackson - Initial contribution
 * @author Dan Cunningham - Apply changed settings without restarting the service
 */
@Component(name = "org.openhab.core.storage.json", configurationPid = "org.openhab.storage.json", property = { //
        Constants.SERVICE_PID + "=org.openhab.storage.json", //
        "storage.format=json" })
@ConfigurableService(category = "system", label = "Json Storage", description_uri = JsonStorageService.CONFIG_URI)
@NonNullByDefault
public class JsonStorageService implements StorageService {

    private static final int MAX_FILENAME_LENGTH = 127;

    /**
     * Contains a map of needed migrations, key is the storage name
     */
    private static final Map<String, List<TypeMigrator>> MIGRATORS = Map.of( //
            "org.openhab.core.thing.Thing", List.of(new BridgeImplTypeMigrator(), new ThingImplTypeMigrator()), //
            "org.openhab.core.transform.TransformationConfiguration",
            List.of(new PersistedTransformationTypeMigrator()), //
            "org.openhab.core.voice.dialog.DialogRegistration",
            List.of(new RenamingTypeMigrator("org.openhab.core.voice.DialogRegistration",
                    "org.openhab.core.voice.dialog.DialogRegistration")), //
            "org.openhab.core.assistant.conversation.Conversation",
            List.of(new RenamingTypeMigrator(
                    "org.openhab.core.voice.internal.text.conversation.PersistedConversationDTO",
                    "org.openhab.core.assistant.internal.conversation.PersistedConversationDTO")), //
            "org.openhab.voice.tts",
            List.of(new RenamingTypeMigrator("org.openhab.core.voice.internal.cache.AudioFormatInfo",
                    "org.openhab.core.voice.internal.tts.cache.AudioFormatInfo")));

    private final Logger logger = LoggerFactory.getLogger(JsonStorageService.class);

    /** the folder name to store database ({@code jsondb} by default) */
    private String dbFolderName = "jsondb";

    protected static final String CONFIG_URI = "system:json_storage";
    private static final String CFG_MAX_BACKUP_FILES = "backup_files";
    private static final String CFG_WRITE_DELAY = "write_delay";
    private static final String CFG_MAX_DEFER_DELAY = "max_defer_delay";

    private static final int DEFAULT_MAX_BACKUP_FILES = 5;
    private static final int DEFAULT_WRITE_DELAY = 500;
    private static final int DEFAULT_MAX_DEFER_DELAY = 60000;

    private int maxBackupFiles = DEFAULT_MAX_BACKUP_FILES;
    private int writeDelay = DEFAULT_WRITE_DELAY;
    private int maxDeferredPeriod = DEFAULT_MAX_DEFER_DELAY;

    private final Map<String, JsonStorage<Object>> storageList = new HashMap<>();

    @Activate
    protected void activate(@Nullable Map<String, Object> properties) {
        dbFolderName = OpenHAB.getUserDataFolder() + File.separator + dbFolderName;
        File folder = new File(dbFolderName);
        if (!folder.exists()) {
            folder.mkdirs();
        }
        File backup = new File(dbFolderName, "backup");
        if (!backup.exists()) {
            backup.mkdirs();
        }
        // Without access to the folders, other users can open none of the files in them, including the backups and the
        // files that an earlier version created with the permissions of the umask.
        for (File databaseFolder : List.of(folder, backup)) {
            try {
                JsonStorage.removePermissionsOfOthers(databaseFolder.toPath());
            } catch (IOException e) {
                logger.warn("Could not remove the permissions of other users from '{}': {}", databaseFolder,
                        e.getMessage());
            }
        }
        logger.debug("Json Storage Service: Activated.");

        modified(properties);
    }

    /**
     * Applies changed settings to the service and to the storages it has already created. Without this, saving the
     * settings would restart the service and, with it, every component that keeps its data in a storage.
     */
    @Modified
    protected synchronized void modified(@Nullable Map<String, Object> properties) {
        Map<String, Object> config = properties != null ? properties : Map.of();
        maxBackupFiles = parseSetting(config, CFG_MAX_BACKUP_FILES, DEFAULT_MAX_BACKUP_FILES);
        writeDelay = parseSetting(config, CFG_WRITE_DELAY, DEFAULT_WRITE_DELAY);
        maxDeferredPeriod = parseSetting(config, CFG_MAX_DEFER_DELAY, DEFAULT_MAX_DEFER_DELAY);

        for (JsonStorage<Object> storage : storageList.values()) {
            storage.updateConfiguration(maxBackupFiles, writeDelay, maxDeferredPeriod);
        }
    }

    private int parseSetting(Map<String, Object> config, String key, int defaultValue) {
        Object value = config.get(key);
        if (value == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value.toString());
        } catch (NumberFormatException nfe) {
            logger.error("Value {} for {} is invalid. Using {}.", value, key, defaultValue);
            return defaultValue;
        }
    }

    @Deactivate
    protected synchronized void deactivate() {
        // Since we're using a delayed commit, we need to write out any data
        for (JsonStorage<Object> storage : storageList.values()) {
            storage.flush();
        }
        logger.debug("Json Storage Service: Deactivated.");
    }

    @SuppressWarnings("unchecked")
    @Override
    public synchronized <T> Storage<T> getStorage(String name, @Nullable ClassLoader classLoader) {
        File legacyFile = new File(dbFolderName, name + ".json");
        File file = new File(dbFolderName, urlEscapeUnwantedChars(name) + ".json");

        if (legacyFile.exists()) {
            file = legacyFile;
        }

        JsonStorage<Object> oldStorage = storageList.get(name);
        if (oldStorage != null) {
            oldStorage.flush();
        }

        JsonStorage<T> newStorage = new JsonStorage<>(file, classLoader, maxBackupFiles, writeDelay, maxDeferredPeriod,
                MIGRATORS.getOrDefault(name, List.of()));
        storageList.put(name, (JsonStorage<Object>) newStorage);

        return newStorage;
    }

    @Override
    public <T> Storage<T> getStorage(String name) {
        return getStorage(name, null);
    }

    /**
     * Escapes all invalid url characters and strips the maximum length to 127 to be used as a file name
     *
     * @param s the string to be escaped
     * @return url-encoded string or the original string if UTF-8 is not supported on the system
     */
    protected String urlEscapeUnwantedChars(String s) {
        String result = URLEncoder.encode(s, StandardCharsets.UTF_8);
        int length = Math.min(result.length(), MAX_FILENAME_LENGTH);
        return result.substring(0, length);
    }
}
