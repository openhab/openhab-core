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

import java.util.Collection;
import java.util.List;
import java.util.Locale;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.assistant.conversation.Conversation;
import org.openhab.core.assistant.tool.LLMTool;

/**
 * Executes human language interpretation across candidate interpreters and records it in a conversation.
 *
 * @author Florian Hotze - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface InterpretationExecutor {

    /**
     * Checks that the text to interpret does not exceed the configured maximum length.
     *
     * @param text text to interpret
     * @throws InterpretationException if the text is too long
     */
    void checkTextLength(String text) throws InterpretationException;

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
    String interpret(String text, List<HumanLanguageInterpreter> interpreters, Conversation conversation,
            Collection<LLMTool> tools, @Nullable Locale locale, @Nullable String locationItem,
            @Nullable String baseSystemPrompt) throws InterpretationException;
}
