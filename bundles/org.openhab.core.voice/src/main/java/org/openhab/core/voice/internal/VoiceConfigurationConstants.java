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

import java.util.Map;

import org.openhab.core.config.core.ConfigParser;
import org.openhab.core.assistant.security.ItemPermission;
import org.openhab.core.assistant.conversation.Conversation;

/**
 * Constants related to <code>org.openhab.voice</code> configuration.
 *
 * @author Florian Hotze - Initial contribution
 */
public final class VoiceConfigurationConstants {
    public static final String CONFIGURATION_PID = "org.openhab.voice";

    // configuration properties
    public static final String CONFIG_URI = "system:voice";
    public static final String CONFIG_DEFAULT_HLI = "defaultHLI";
    public static final String CONFIG_DEFAULT_KS = "defaultKS";
    public static final String CONFIG_DEFAULT_STT = "defaultSTT";
    public static final String CONFIG_DEFAULT_TTS = "defaultTTS";
    public static final String CONFIG_DEFAULT_VOICE = "defaultVoice";
    public static final String CONFIG_PREFIX_DEFAULT_VOICE = "defaultVoice.";
    public static final String CONFIG_CONVERSATION_HISTORY_LIMIT = "conversationHistoryLimit";
    public static final String CONFIG_CONVERSATION_LIMIT = "conversationLimit";
    public static final String CONFIG_MAX_USER_TEXT_LENGTH = "maxUserTextLength";
    public static final String CONFIG_IMPLICIT_ITEM_PERMISSION = "implicitItemPermission";
    public static final String CONFIG_PROMPT_ITEMS = "promptItems";

    // values of CONFIG_PROMPT_ITEMS
    public static final String PROMPT_ITEMS_ALL = "ALL";
    public static final String PROMPT_ITEMS_SEMANTIC = "SEMANTIC";

    // configuration defaults
    public static final int DEFAULT_CONVERSATION_HISTORY_LIMIT = Conversation.DEFAULT_MAX_MESSAGES;
    public static final int DEFAULT_CONVERSATION_LIMIT = 100;
    public static final int MIN_CONVERSATION_LIMIT = 1;
    public static final int DEFAULT_MAX_USER_TEXT_LENGTH = 10000;
    public static final int MIN_MAX_USER_TEXT_LENGTH = 1000;
    public static final ItemPermission DEFAULT_IMPLICIT_ITEM_ACCESS = ItemPermission.READ_WRITE;

    private VoiceConfigurationConstants() {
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
