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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.core.assistant.conversation.Conversation;
import org.openhab.core.assistant.conversation.ConversationException;
import org.openhab.core.assistant.conversation.ConversationOwner;
import org.openhab.core.assistant.conversation.ConversationRole;
import org.openhab.core.assistant.internal.conversation.ConversationManagerImpl;
import org.openhab.core.assistant.interpreter.HumanLanguageInterpreter;
import org.openhab.core.assistant.interpreter.InterpretationArguments;
import org.openhab.core.assistant.security.ItemPermissionResolver;
import org.openhab.core.assistant.tool.LLMToolRegistry;
import org.openhab.core.audio.AudioManager;
import org.openhab.core.audio.AudioSink;
import org.openhab.core.audio.AudioSource;
import org.openhab.core.auth.UserRegistry;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.i18n.LocaleProvider;
import org.openhab.core.io.console.Console;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.openhab.core.voice.VoiceManager;
import org.openhab.core.voice.dialog.DialogContext;
import org.openhab.core.voice.stt.STTService;
import org.openhab.core.voice.tts.TTSService;

/**
 * Tests that the console's dialog and interpret commands use the conversations without an owner, and that its
 * conversation commands show the owners and choose one with <code>--owner</code>.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class VoiceConsoleCommandExtensionConversationTest {

    private static final ConversationOwner ALICE = ConversationOwner.user("alice");

    private final VoiceManager voiceManager = mock(VoiceManager.class);
    private final Console console = mock(Console.class);
    private @NonNullByDefault({}) ConversationManagerImpl conversationManager;
    private @NonNullByDefault({}) VoiceConsoleCommandExtension extension;

    @BeforeEach
    public void setUp() throws ConversationException {
        StorageService storageService = mock(StorageService.class);
        doReturn(mock(Storage.class)).when(storageService).getStorage(any(), any());
        conversationManager = new ConversationManagerImpl(storageService, mock(EventPublisher.class),
                mock(UserRegistry.class), Map.of());
        extension = new VoiceConsoleCommandExtension(conversationManager, voiceManager, mock(AudioManager.class),
                mock(LocaleProvider.class), mock(ItemRegistry.class), mock(LLMToolRegistry.class),
                mock(ItemPermissionResolver.class));
        when(voiceManager.getDialogContextBuilder()).thenAnswer(
                invocation -> new DialogContext.Builder("hey", Locale.ENGLISH).withSource(mock(AudioSource.class))
                        .withSink(mock(AudioSink.class)).withSTT(mock(STTService.class)).withTTS(mock(TTSService.class))
                        .withHLIs(List.of(mock(HumanLanguageInterpreter.class))));
        // a user and the clients without credentials use the same ID as the console
        addMessage("kitchen", ALICE, "from alice");
        addMessage("kitchen", ConversationOwner.ANONYMOUS, "from a visitor");
    }

    @Test
    public void dialogUsesConversationWithoutOwner() {
        extension.execute(new String[] { "startdialog", "--conversation", "kitchen" }, console);
        extension.execute(new String[] { "listenandanswer", "--conversation", "kitchen" }, console);

        Conversation withoutOwner = Objects.requireNonNull(conversationManager.getConversation("kitchen", null, true));
        assertNull(withoutOwner.getOwner());
        verify(voiceManager).startDialog(argThat(context -> context.conversation() == withoutOwner));
        verify(voiceManager).listenAndAnswer(argThat(context -> context.conversation() == withoutOwner));
    }

    @Test
    public void interpretUsesConversationWithoutOwner() throws Exception {
        extension.execute(new String[] { "interpret", "--conversation", "kitchen", "lights", "on" }, console);

        ArgumentCaptor<InterpretationArguments> captor = ArgumentCaptor.forClass(InterpretationArguments.class);
        verify(voiceManager).interpret(eq("lights on"), captor.capture());
        assertEquals("kitchen", captor.getValue().conversationId());
        assertNull(captor.getValue().owner());
    }

    @Test
    public void conversationsShowsOwners() throws ConversationException {
        addMessage("kitchen", null, "from a rule");

        extension.execute(new String[] { "conversations" }, console);

        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(console, times(3)).println(captor.capture());
        List<String> lines = captor.getAllValues();
        assertTrue(lines.get(0).startsWith("  kitchen (Owner: anonymous, Messages: 1"), lines.get(0));
        assertTrue(lines.get(1).startsWith("  kitchen (Owner: none, Messages: 1"), lines.get(1));
        assertTrue(lines.get(2).startsWith("  kitchen (Owner: user:alice, Messages: 1"), lines.get(2));
    }

    @Test
    public void conversationShowsConversationOfChosenOwner() throws ConversationException {
        addMessage("kitchen", null, "from a rule");

        extension.execute(new String[] { "conversation", "kitchen" }, console);
        extension.execute(new String[] { "conversation", "--owner", "user:alice", "kitchen" }, console);
        extension.execute(new String[] { "conversation", "kitchen", "--owner", "anonymous" }, console);

        verify(console).printf("%s|> %s\n", ConversationRole.USER, "from a rule");
        verify(console).printf("%s|> %s\n", ConversationRole.USER, "from alice");
        verify(console).printf("%s|> %s\n", ConversationRole.USER, "from a visitor");
    }

    @Test
    public void conversationRefusesInvalidOwner() {
        extension.execute(new String[] { "conversation", "--owner", "alice", "kitchen" }, console);
        extension.execute(new String[] { "conversation", "kitchen", "--owner" }, console);
        extension.execute(new String[] { "conversationremove", "--owner", "alice", "kitchen" }, console);

        verify(console, times(3))
                .println("Invalid conversation owner: must be 'anonymous', 'none' or 'user:' followed by a user name");
        verify(console, never()).printf(anyString(), any(), any());
        assertNotNull(conversationManager.getConversation("kitchen", ALICE, false));
    }

    @Test
    public void conversationRemoveRemovesOnlyConversationOfChosenOwner() {
        extension.execute(new String[] { "conversationremove", "kitchen" }, console);
        verify(console).println("Conversation not found.");

        extension.execute(new String[] { "conversationremove", "--owner", "user:alice", "kitchen" }, console);

        assertNull(conversationManager.getConversation("kitchen", ALICE, false));
        assertNotNull(conversationManager.getConversation("kitchen", ConversationOwner.ANONYMOUS, false));
    }

    private void addMessage(String id, @Nullable ConversationOwner owner, String text) throws ConversationException {
        Objects.requireNonNull(conversationManager.getConversation(id, owner, true)).addMessage(ConversationRole.USER,
                text);
    }
}
