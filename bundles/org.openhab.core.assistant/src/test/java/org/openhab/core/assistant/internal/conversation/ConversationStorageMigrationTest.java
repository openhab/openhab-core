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
package org.openhab.core.assistant.internal.conversation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.OpenHAB;
import org.openhab.core.assistant.conversation.Conversation;
import org.openhab.core.assistant.conversation.ConversationOwner;
import org.openhab.core.assistant.conversation.ConversationRole;
import org.openhab.core.auth.UserRegistry;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.storage.json.internal.JsonStorageService;

/**
 * Tests that conversations stored by the voice bundle still load.
 *
 * @author Florian Hotze - Initial contribution
 */
@NonNullByDefault
public class ConversationStorageMigrationTest {
    private static final String STORED_CONVERSATIONS = """
            {
              "user:alice:kitchen": {
                "class": "org.openhab.core.voice.internal.text.conversation.PersistedConversationDTO",
                "value": {
                  "id": "kitchen",
                  "owner": "user:alice",
                  "createdAt": "2026-01-01T10:00:00Z",
                  "lastUpdated": "2026-01-01T10:00:01Z",
                  "messages": [
                    { "id": 1, "role": "USER", "content": "turn on the light" },
                    { "id": 2, "role": "OPENHAB", "content": "Done." }
                  ]
                }
              }
            }
            """;

    private static class TestStorageService extends JsonStorageService {
        void start() {
            activate(Map.of());
        }

        void stop() {
            deactivate();
        }
    }

    private final TestStorageService storageService = new TestStorageService();
    private final Path storageFile = Path.of(OpenHAB.getUserDataFolder(), "jsondb",
            "org.openhab.core.assistant.conversation.Conversation.json");

    @BeforeEach
    public void setUp() throws IOException {
        Files.createDirectories(Objects.requireNonNull(storageFile.getParent()));
        Files.writeString(storageFile, STORED_CONVERSATIONS);
        storageService.start();
    }

    @AfterEach
    public void tearDown() throws IOException {
        storageService.stop();
        Files.deleteIfExists(storageFile);
    }

    @Test
    public void loadsConversationStoredUnderOldClassName() throws IOException {
        ConversationManagerImpl manager = new ConversationManagerImpl(storageService, mock(EventPublisher.class),
                mock(UserRegistry.class), Map.of());

        Conversation conversation = manager.getConversation("kitchen", ConversationOwner.user("alice"), false);

        assertNotNull(conversation);
        assertEquals(List.of(new Conversation.Message(1, ConversationRole.USER, "turn on the light"),
                new Conversation.Message(2, ConversationRole.OPENHAB, "Done.")), conversation.getMessages());

        storageService.stop();
        assertTrue(Files.readString(storageFile)
                .contains("org.openhab.core.assistant.internal.conversation.PersistedConversationDTO"));
    }
}
