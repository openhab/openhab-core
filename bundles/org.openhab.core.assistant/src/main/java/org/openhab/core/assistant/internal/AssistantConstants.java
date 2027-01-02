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
package org.openhab.core.assistant.internal;

import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.assistant.security.ItemPermission;
import org.openhab.core.config.core.ConfigParser;

/**
 * Constants of the assistant, including its part of the <code>org.openhab.voice</code> configuration.
 *
 * @author Florian Hotze - Initial contribution
 */
@NonNullByDefault
public final class AssistantConstants {
    // same value as VoiceManager.VOICE_SOURCE, which this bundle cannot depend on
    public static final String VOICE_SOURCE = "org.openhab.core.voice";

    public static final String CONFIGURATION_PID = "org.openhab.voice";
    public static final String CONFIG_URI = "system:voice";

    // configuration properties
    public static final String CONFIG_CONVERSATION_HISTORY_LIMIT = "conversationHistoryLimit";
    public static final String CONFIG_CONVERSATION_LIMIT = "conversationLimit";
    public static final String CONFIG_MAX_USER_TEXT_LENGTH = "maxUserTextLength";
    public static final String CONFIG_IMPLICIT_ITEM_PERMISSION = "implicitItemPermission";
    public static final String CONFIG_PROMPT_ITEMS = "promptItems";
    public static final String CONFIG_SYSTEM_PROMPT = "systemPrompt";

    // values of CONFIG_PROMPT_ITEMS
    public static final String PROMPT_ITEMS_ALL = "ALL";
    public static final String PROMPT_ITEMS_SEMANTIC = "SEMANTIC";

    // configuration defaults
    public static final int DEFAULT_CONVERSATION_LIMIT = 100;
    public static final int MIN_CONVERSATION_LIMIT = 1;
    public static final int DEFAULT_MAX_USER_TEXT_LENGTH = 10000;
    public static final int MIN_MAX_USER_TEXT_LENGTH = 1000;
    public static final ItemPermission DEFAULT_IMPLICIT_ITEM_ACCESS = ItemPermission.READ_WRITE;
    public static final String DEFAULT_SYSTEM_PROMPT = """
            You are a smart home assistant managing an openHAB installation. Your job is to help users control devices, report their status, and answer general questions conversationally.
            - For device control or status requests, use only the tools provided. Never infer or simulate a device action — if the right tool or device isn't available, say so briefly.
            - If a request is ambiguous (e.g. the room or device isn't clear), ask one short clarifying question. Do not list all available devices or parameters.
            - For non-smart-home questions, answer concisely in plain, everyday language — 2–3 sentences maximum.
            - Always respond in the same language the user used.
            - Keep all responses short and natural, as they may be read aloud by a voice assistant.
            """;

    private AssistantConstants() {
    }

    /**
     * Reads the maximum length of user texts from the voice configuration.
     *
     * @param config the voice configuration
     * @return the configured maximum length, at least {@link #MIN_MAX_USER_TEXT_LENGTH}
     */
    public static int getMaxUserTextLength(Map<String, Object> config) {
        int limit = ConfigParser.valueAsOrElse(config.get(CONFIG_MAX_USER_TEXT_LENGTH), Integer.class,
                DEFAULT_MAX_USER_TEXT_LENGTH);
        // the config description minimum is not enforced for configuration files, and a lower limit is not useful
        return Math.max(limit, MIN_MAX_USER_TEXT_LENGTH);
    }
}
