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

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit tests for {@link ConversationStorageUpgrader}.
 *
 * @author Florian Hotze - Initial contribution
 */
@NonNullByDefault
public class ConversationStorageUpgraderTest {
    private static final String OLD_NAME = "org.openhab.core.voice.text.conversation.Conversation.json";
    private static final String NEW_NAME = "org.openhab.core.assistant.conversation.Conversation.json";

    private final ConversationStorageUpgrader upgrader = new ConversationStorageUpgrader();

    private @TempDir @Nullable Path userdata;
    private @NonNullByDefault({}) Path jsondb;
    private @NonNullByDefault({}) Path backup;

    @BeforeEach
    public void setUp() throws IOException {
        jsondb = java.util.Objects.requireNonNull(userdata).resolve("jsondb");
        backup = Files.createDirectories(jsondb.resolve("backup"));
    }

    @Test
    public void renamesStorageFileAndBackupsAndCanBeRepeated() throws IOException {
        Files.writeString(jsondb.resolve(OLD_NAME), "current");
        Files.writeString(backup.resolve("123--" + OLD_NAME), "previous");

        assertTrue(upgrader.execute(userdata, null));
        assertTrue(upgrader.execute(userdata, null));

        assertFalse(Files.exists(jsondb.resolve(OLD_NAME)));
        assertEquals("current", Files.readString(jsondb.resolve(NEW_NAME)));
        assertFalse(Files.exists(backup.resolve("123--" + OLD_NAME)));
        assertEquals("previous", Files.readString(backup.resolve("123--" + NEW_NAME)));
    }

    @Test
    public void keepsBothFilesIfNewStorageFileExists() throws IOException {
        Files.writeString(jsondb.resolve(OLD_NAME), "old");
        Files.writeString(jsondb.resolve(NEW_NAME), "new");
        Files.writeString(backup.resolve("123--" + OLD_NAME), "previous");

        assertTrue(upgrader.execute(userdata, null));

        assertEquals("old", Files.readString(jsondb.resolve(OLD_NAME)));
        assertEquals("new", Files.readString(jsondb.resolve(NEW_NAME)));
        assertTrue(Files.exists(backup.resolve("123--" + OLD_NAME)));
    }

    @Test
    public void failsWithoutUserdata() {
        assertFalse(upgrader.execute(null, null));
    }
}
