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
package org.openhab.core.voice.internal;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openhab.core.audio.AudioManager;
import org.openhab.core.auth.UserRegistry;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.i18n.LocaleProvider;
import org.openhab.core.io.console.Console;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.openhab.core.voice.VoiceManager;
import org.openhab.core.voice.internal.text.conversation.ConversationManagerImpl;
import org.openhab.core.voice.internal.text.conversation.PersistedConversationDTO;
import org.openhab.core.voice.internal.text.conversation.PersistedMessageDTO;
import org.openhab.core.voice.security.ItemPermissionResolver;
import org.openhab.core.voice.text.conversation.Conversation;
import org.openhab.core.voice.text.conversation.ConversationRole;
import org.openhab.core.voice.text.conversation.events.ConversationRemovedEvent;
import org.openhab.core.voice.text.interpreter.llm.LLMToolRegistry;

/**
 * Tests for the conversation commands of {@link VoiceConsoleCommandExtension}.
 *
 * @author Florian Hotze - Initial contribution
 */
@NonNullByDefault
public class VoiceConsoleCommandExtensionTest {
    private final StorageService storageServiceMock = mock(StorageService.class);
    private final EventPublisher eventPublisherMock = mock(EventPublisher.class);
    @SuppressWarnings("unchecked")
    private final Storage<PersistedConversationDTO> storageMock = mock(Storage.class);
    private final Console consoleMock = mock(Console.class);

    private @NonNullByDefault({}) VoiceConsoleCommandExtension extension;

    @BeforeEach
    public void setUp() {
        doReturn(storageMock).when(storageServiceMock).getStorage(eq(Conversation.class.getName()), any());
        ConversationManagerImpl conversationManager = new ConversationManagerImpl(storageServiceMock,
                eventPublisherMock, mock(UserRegistry.class), Map.of());
        extension = new VoiceConsoleCommandExtension(conversationManager, mock(VoiceManager.class),
                mock(AudioManager.class), mock(LocaleProvider.class), mock(ItemRegistry.class),
                mock(LLMToolRegistry.class), mock(ItemPermissionResolver.class));
    }

    @ParameterizedTest
    @ValueSource(strings = { "kitchen.panel", "kitchen panel", "kitchen/panel" })
    public void conversationRemoveRemovesStoredConversationWithInvalidId(String id) {
        // stored before conversations had owners, and moved to the key of the clients without credentials on activation
        when(storageMock.get("anonymous:" + id)).thenReturn(new PersistedConversationDTO(id, "anonymous", Instant.now(),
                Instant.now(), new ArrayList<>(List.of(new PersistedMessageDTO(1, ConversationRole.USER, "Hello")))));

        extension.execute(new String[] { "conversationremove", "--owner", "anonymous", id }, consoleMock);

        verify(storageMock).remove("anonymous:" + id);
        verify(storageMock, never()).put(anyString(), any());
        verify(eventPublisherMock).post(any(ConversationRemovedEvent.class));
        verifyNoInteractions(consoleMock);
    }
}
