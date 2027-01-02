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

import java.net.URI;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.assistant.conversation.Conversation;
import org.openhab.core.assistant.conversation.ConversationException;
import org.openhab.core.assistant.conversation.ConversationRole;
import org.openhab.core.assistant.internal.AssistantConstants;
import org.openhab.core.assistant.internal.interpreter.SystemPromptEnricher;
import org.openhab.core.assistant.tool.LLMTool;
import org.openhab.core.config.core.ConfigDescriptionRegistry;
import org.openhab.core.config.core.ConfigParser;
import org.openhab.core.config.core.ConfigUtil;
import org.openhab.core.i18n.LocaleProvider;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Service for executing human language interpretation across candidate interpreters.
 * Encapsulates conversation history recording, fallback loops, and error recording.
 *
 * @author Florian Hotze - Initial contribution
 * @since 5.4.0
 */
@Component(service = InterpretationService.class, configurationPid = AssistantConstants.CONFIGURATION_PID)
@NonNullByDefault
public class InterpretationService {

    private final Logger logger = LoggerFactory.getLogger(InterpretationService.class);

    private final LocaleProvider localeProvider;
    private final SystemPromptEnricher systemPromptEnricher;
    private final ConfigDescriptionRegistry configDescriptionRegistry;

    private volatile int maxTextLength = AssistantConstants.DEFAULT_MAX_USER_TEXT_LENGTH;
    private volatile String systemPrompt = AssistantConstants.DEFAULT_SYSTEM_PROMPT;

    @Activate
    public InterpretationService(final @Reference LocaleProvider localeProvider,
            final @Reference SystemPromptEnricher systemPromptEnricher,
            final @Reference ConfigDescriptionRegistry configDescriptionRegistry, Map<String, Object> config) {
        this.localeProvider = localeProvider;
        this.systemPromptEnricher = systemPromptEnricher;
        this.configDescriptionRegistry = configDescriptionRegistry;
        modified(config);
    }

    @Modified
    protected void modified(Map<String, Object> config) {
        maxTextLength = AssistantConstants.getMaxUserTextLength(config);

        Map<String, @Nullable Object> properties = new HashMap<>(config);
        var configDescription = configDescriptionRegistry
                .getConfigDescription(URI.create(AssistantConstants.CONFIG_URI));
        if (configDescription != null) {
            ConfigUtil.applyDefaultConfiguration(properties, configDescription);
        }
        systemPrompt = ConfigParser.valueAsOrElse(properties.get(AssistantConstants.CONFIG_SYSTEM_PROMPT), String.class,
                AssistantConstants.DEFAULT_SYSTEM_PROMPT);
    }

    /**
     * Returns the configured system prompt, to be passed as base system prompt to
     * {@link #interpret(String, List, Conversation, Collection, Locale, String, String)}.
     *
     * @return the configured system prompt
     */
    public String getSystemPrompt() {
        return systemPrompt;
    }

    /**
     * Checks that the text to interpret does not exceed the configured maximum length.
     *
     * @param text text to interpret
     * @throws InterpretationException if the text is too long
     */
    public void checkTextLength(String text) throws InterpretationException {
        int limit = maxTextLength;
        if (text.length() > limit) {
            throw new InterpretationException("Text exceeds the maximum length of " + limit + " characters");
        }
    }

    /**
     * Interprets user text using the given interpreters and context.
     *
     * @param text text to interpret
     * @param interpreters candidate interpreters to try in sequence
     * @param conversation conversation for recording dialogue
     * @param tools tools available for LLM interpreters
     * @param locale target locale
     * @param locationItem optional location item
     * @param baseSystemPrompt optional base LLM system prompt
     * @return the interpretation result
     * @throws InterpretationException if the text exceeds the configured maximum length (it is then neither added to
     *             the conversation nor passed to an interpreter), or if interpretation fails
     */
    public String interpret(String text, List<HumanLanguageInterpreter> interpreters, Conversation conversation,
            Collection<LLMTool> tools, @Nullable Locale locale, @Nullable String locationItem,
            @Nullable String baseSystemPrompt) throws InterpretationException {
        checkTextLength(text);
        try {
            conversation.addMessage(ConversationRole.USER, text);
        } catch (ConversationException e) {
            String errMsg = e.getMessage();
            throw new InterpretationException(
                    errMsg != null ? errMsg : "Unknown exception adding user message to conversation");
        }

        Locale nullSafeLocale = locale != null ? locale : localeProvider.getLocale();
        SystemPromptEnricher.EnrichedPrompt enriched = systemPromptEnricher.enrich(baseSystemPrompt, tools,
                nullSafeLocale);

        InterpreterContext context = new InterpreterContext(conversation, enriched.tools(), locationItem,
                enriched.systemPrompt());
        InterpretationException exception = null;

        for (var interpreter : interpreters) {
            try {
                String answer = interpreter.interpret(nullSafeLocale, context);
                logger.debug("Interpretation result from interpreter '{}': {}", interpreter.getId(), answer);
                return answer;
            } catch (UnrecoverableInterpretationException e) {
                logger.debug("Unrecoverable interpretation exception from interpreter '{}': {}", interpreter.getId(),
                        e.getMessage());
                addErrorToConversation(conversation, e.getMessage());
                throw e;
            } catch (InterpretationException e) {
                logger.debug("Interpretation exception from interpreter '{}': {}", interpreter.getId(), e.getMessage());
                exception = e;
            }
        }

        if (exception != null) {
            addErrorToConversation(conversation, exception.getMessage());
            throw exception;
        }

        throw new InterpretationException("No human language interpreter available!");
    }

    private void addErrorToConversation(Conversation conversation, @Nullable String errorMessage) {
        try {
            conversation.addMessage(ConversationRole.OPENHAB,
                    errorMessage != null ? errorMessage : "Unknown interpreter error");
        } catch (ConversationException e) {
            logger.error("Error adding error message to conversation: {}", e.getMessage());
        }
    }
}
