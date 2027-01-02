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
package org.openhab.core.tools.internal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.tools.Upgrader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The {@link ConversationStorageUpgrader} renames the storage file for conversations, which is named after the
 * <code>Conversation</code> class that moved from the voice to the assistant bundle. The class names stored in the file
 * are migrated by the JSON storage when the conversations are loaded.
 *
 * @since 5.4.0
 *
 * @author Florian Hotze - Initial contribution
 */
@NonNullByDefault
public class ConversationStorageUpgrader implements Upgrader {
    private final Logger logger = LoggerFactory.getLogger(ConversationStorageUpgrader.class);

    private static final String TARGET_VERSION = "5.4.0";
    private static final String OLD_FILE_NAME = "org.openhab.core.voice.text.conversation.Conversation.json";
    private static final String NEW_FILE_NAME = "org.openhab.core.assistant.conversation.Conversation.json";
    // between the timestamp and the file name of a JSON storage backup
    private static final String BACKUP_SEPARATOR = "--";

    @Override
    public String getName() {
        return "conversationStorageRename";
    }

    @Override
    public String getDescription() {
        return "Rename conversation JSON storage file and backups to new package structure";
    }

    @Override
    public @Nullable String getTargetVersion() {
        return TARGET_VERSION;
    }

    @Override
    public boolean execute(@Nullable Path userdataPath, @Nullable Path confPath) {
        if (userdataPath == null) {
            logger.error("{} skipped: no userdata directory found.", getName());
            return false;
        }

        Path jsondbPath = userdataPath.resolve("jsondb");
        if (Files.notExists(jsondbPath)) {
            logger.debug("{} skipped: jsondb directory not found.", getName());
            return true;
        }

        Path oldFilePath = jsondbPath.resolve(OLD_FILE_NAME);
        Path newFilePath = jsondbPath.resolve(NEW_FILE_NAME);

        if (Files.exists(oldFilePath)) {
            if (Files.exists(newFilePath)) {
                logger.warn(
                        "Both old and new conversation storage files exist. Skipping rename to prevent overwriting.");
                return true;
            }
            try {
                Files.move(oldFilePath, newFilePath);
                logger.info("Moved conversation storage file from '{}' to '{}'", oldFilePath, newFilePath);
            } catch (IOException e) {
                logger.error("Failed to move conversation storage file: {}", e.getMessage());
                return false;
            }
        }

        // Also rename backup files
        Path backupPath = jsondbPath.resolve("backup");
        if (Files.isDirectory(backupPath)) {
            try (var stream = Files.list(backupPath)) {
                String oldSuffix = BACKUP_SEPARATOR + OLD_FILE_NAME;
                String newSuffix = BACKUP_SEPARATOR + NEW_FILE_NAME;
                stream.filter(Files::isRegularFile).filter(path -> path.getFileName().toString().endsWith(oldSuffix))
                        .forEach(path -> {
                            String name = path.getFileName().toString();
                            String newName = name.substring(0, name.length() - oldSuffix.length()) + newSuffix;
                            Path targetPath = backupPath.resolve(newName);
                            try {
                                if (!Files.exists(targetPath)) {
                                    Files.move(path, targetPath);
                                }
                            } catch (IOException e) {
                                logger.warn("Failed to migrate backup file '{}': {}", name, e.getMessage());
                            }
                        });
            } catch (IOException e) {
                logger.warn("Failed to access jsondb backup folder for migration: {}", e.getMessage());
            }
        }

        return true;
    }
}
