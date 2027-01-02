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
package org.openhab.core.assistant.interpreter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.assistant.conversation.Conversation;
import org.openhab.core.assistant.conversation.ConversationRole;
import org.openhab.core.assistant.internal.AssistantConstants;
import org.openhab.core.assistant.internal.interpreter.SystemPromptEnricher;
import org.openhab.core.config.core.ConfigDescriptionBuilder;
import org.openhab.core.config.core.ConfigDescriptionParameter;
import org.openhab.core.config.core.ConfigDescriptionParameterBuilder;
import org.openhab.core.config.core.ConfigDescriptionRegistry;
import org.openhab.core.i18n.LocaleProvider;

/**
 * Unit tests for {@link InterpretationService}.
 *
 * @author Florian Hotze - Initial contribution
 */
@NonNullByDefault
public class InterpretationServiceTest {

    private @NonNullByDefault({}) InterpretationService service;
    private @NonNullByDefault({}) SystemPromptEnricher systemPromptEnricher;

    private @NonNullByDefault({}) Conversation conversation;
    private @NonNullByDefault({}) HumanLanguageInterpreter hli1;
    private @NonNullByDefault({}) HumanLanguageInterpreter hli2;

    @BeforeEach
    public void setUp() {
        LocaleProvider localeProvider = mock(LocaleProvider.class);
        when(localeProvider.getLocale()).thenReturn(Locale.ENGLISH);

        systemPromptEnricher = mock(SystemPromptEnricher.class);
        when(systemPromptEnricher.enrich(any(), any(), any()))
                .thenAnswer(invocation -> new SystemPromptEnricher.EnrichedPrompt(invocation.getArgument(0),
                        invocation.getArgument(1)));

        service = new InterpretationService(localeProvider, systemPromptEnricher, mock(ConfigDescriptionRegistry.class),
                Map.of());

        conversation = mock(Conversation.class);
        hli1 = mock(HumanLanguageInterpreter.class);
        hli2 = mock(HumanLanguageInterpreter.class);
        when(hli1.getId()).thenReturn("hli1");
        when(hli2.getId()).thenReturn("hli2");
    }

    @Test
    public void interpretSuccessOnFirstInterpreter() throws Exception {
        when(hli1.interpret(eq(Locale.ENGLISH), any(InterpreterContext.class))).thenReturn("success answer");

        String result = service.interpret("turn on light", List.of(hli1, hli2), conversation, List.of(), Locale.ENGLISH,
                null, "base");

        assertEquals("success answer", result);
        verify(conversation).addMessage(ConversationRole.USER, "turn on light");
        verify(hli1).interpret(eq(Locale.ENGLISH), any(InterpreterContext.class));
        verify(hli2, never()).interpret(any(Locale.class), any(InterpreterContext.class));
    }

    @Test
    public void interpretFallsBackOnExceptionToNextInterpreter() throws Exception {
        when(hli1.interpret(eq(Locale.ENGLISH), any(InterpreterContext.class)))
                .thenThrow(new InterpretationException("hli1 failed"));
        when(hli2.interpret(eq(Locale.ENGLISH), any(InterpreterContext.class))).thenReturn("hli2 answer");

        String result = service.interpret("turn on light", List.of(hli1, hli2), conversation, List.of(), Locale.ENGLISH,
                null, "base");

        assertEquals("hli2 answer", result);
        verify(hli1).interpret(eq(Locale.ENGLISH), any(InterpreterContext.class));
        verify(hli2).interpret(eq(Locale.ENGLISH), any(InterpreterContext.class));
    }

    @Test
    public void interpretUnrecoverableExceptionAbortsImmediatelyAndRecordsError() throws Exception {
        when(hli1.interpret(eq(Locale.ENGLISH), any(InterpreterContext.class)))
                .thenThrow(new UnrecoverableInterpretationException("fatal error"));

        assertThrows(UnrecoverableInterpretationException.class, () -> service.interpret("turn on light",
                List.of(hli1, hli2), conversation, List.of(), Locale.ENGLISH, null, "base"));

        verify(hli2, never()).interpret(any(Locale.class), any(InterpreterContext.class));
        verify(conversation).addMessage(ConversationRole.OPENHAB, "fatal error");
    }

    @Test
    public void interpretAllFailRecordsExceptionAndThrows() throws Exception {
        when(hli1.interpret(eq(Locale.ENGLISH), any(InterpreterContext.class)))
                .thenThrow(new InterpretationException("error1"));
        when(hli2.interpret(eq(Locale.ENGLISH), any(InterpreterContext.class)))
                .thenThrow(new InterpretationException("error2"));

        assertThrows(InterpretationException.class, () -> service.interpret("turn on light", List.of(hli1, hli2),
                conversation, List.of(), Locale.ENGLISH, null, "base"));

        verify(conversation).addMessage(ConversationRole.OPENHAB, "error2");
    }

    @Test
    public void interpretEnrichesSystemPromptAndPassesToContext() throws Exception {
        when(systemPromptEnricher.enrich(eq("base prompt"), any(), eq(Locale.ENGLISH)))
                .thenReturn(new SystemPromptEnricher.EnrichedPrompt("enriched prompt", List.of()));
        when(hli1.interpret(eq(Locale.ENGLISH), any(InterpreterContext.class))).thenReturn("success answer");

        service.interpret("turn on light", List.of(hli1), conversation, List.of(), Locale.ENGLISH, null, "base prompt");

        verify(systemPromptEnricher).enrich("base prompt", List.of(), Locale.ENGLISH);
        verify(hli1).interpret(eq(Locale.ENGLISH),
                argThat((InterpreterContext ctx) -> "enriched prompt".equals(ctx.systemPrompt())));
    }

    @Test
    public void interpretRejectsTooLongTextWithoutAddingMessageOrCallingInterpreter() throws Exception {
        String text = "a".repeat(AssistantConstants.DEFAULT_MAX_USER_TEXT_LENGTH + 1);

        assertThrows(InterpretationException.class, () -> service.interpret(text, List.of(hli1, hli2), conversation,
                List.of(), Locale.ENGLISH, null, "base"));

        verify(conversation, never()).addMessage(any(), any());
        verify(hli1, never()).interpret(any(Locale.class), any(InterpreterContext.class));
        verify(hli2, never()).interpret(any(Locale.class), any(InterpreterContext.class));
    }

    @Test
    public void interpretAcceptsTextOfMaximumLength() throws Exception {
        String text = "a".repeat(AssistantConstants.DEFAULT_MAX_USER_TEXT_LENGTH);
        when(hli1.interpret(eq(Locale.ENGLISH), any(InterpreterContext.class))).thenReturn("success answer");

        assertEquals("success answer",
                service.interpret(text, List.of(hli1), conversation, List.of(), Locale.ENGLISH, null, "base"));
        verify(conversation).addMessage(ConversationRole.USER, text);
    }

    @Test
    public void maxTextLengthIsTakenFromConfigurationAndUpdated() throws Exception {
        when(hli1.interpret(eq(Locale.ENGLISH), any(InterpreterContext.class))).thenReturn("success answer");
        LocaleProvider localeProvider = mock(LocaleProvider.class);
        service = new InterpretationService(localeProvider, systemPromptEnricher, mock(ConfigDescriptionRegistry.class),
                Map.of(AssistantConstants.CONFIG_MAX_USER_TEXT_LENGTH, "2000"));

        service.checkTextLength("a".repeat(2000));
        assertThrows(InterpretationException.class, () -> service.interpret("a".repeat(2001), List.of(hli1),
                conversation, List.of(), Locale.ENGLISH, null, "base"));

        service.modified(Map.of(AssistantConstants.CONFIG_MAX_USER_TEXT_LENGTH, 3000));
        assertEquals("success answer", service.interpret("a".repeat(3000), List.of(hli1), conversation, List.of(),
                Locale.ENGLISH, null, "base"));
        assertThrows(InterpretationException.class, () -> service.checkTextLength("a".repeat(3001)));
    }

    @Test
    public void maxTextLengthBelowMinimumIsRaisedToMinimum() throws Exception {
        service.modified(Map.of(AssistantConstants.CONFIG_MAX_USER_TEXT_LENGTH, 0));

        service.checkTextLength("a".repeat(AssistantConstants.MIN_MAX_USER_TEXT_LENGTH));
        assertThrows(InterpretationException.class,
                () -> service.checkTextLength("a".repeat(AssistantConstants.MIN_MAX_USER_TEXT_LENGTH + 1)));
    }

    @Test
    public void systemPromptDefaultsAndCanBeConfigured() {
        assertEquals(AssistantConstants.DEFAULT_SYSTEM_PROMPT, service.getSystemPrompt());

        service.modified(Map.of(AssistantConstants.CONFIG_SYSTEM_PROMPT, "custom"));

        assertEquals("custom", service.getSystemPrompt());
    }

    @Test
    public void systemPromptUsesConfigDescriptionDefault() {
        ConfigDescriptionRegistry registry = mock(ConfigDescriptionRegistry.class);
        URI uri = URI.create(AssistantConstants.CONFIG_URI);
        when(registry.getConfigDescription(uri)).thenReturn(ConfigDescriptionBuilder.create(uri)
                .withParameter(ConfigDescriptionParameterBuilder
                        .create(AssistantConstants.CONFIG_SYSTEM_PROMPT, ConfigDescriptionParameter.Type.TEXT)
                        .withDefault("described").build())
                .build());

        service = new InterpretationService(mock(LocaleProvider.class), systemPromptEnricher, registry, Map.of());

        assertEquals("described", service.getSystemPrompt());
    }
}
