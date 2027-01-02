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

import java.util.Locale;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.assistant.conversation.ConversationOwner;

/**
 * Arguments for {@link org.openhab.core.voice.VoiceManager} interpretation.
 *
 * @param owner the owner whose conversation with the given ID is used, or null for the conversations of callers that
 *            act for no user, such as rules. Since 5.3.1.
 * @author Miguel Álvarez Díez - Initial contribution
 * @author Dan Cunningham - Add owner
 */
@NonNullByDefault
public record InterpretationArguments(String hliIdList, String conversationId, String toolIdList,
        @Nullable String locationItem, @Nullable Locale locale, @Nullable ConversationOwner owner) {

    public InterpretationArguments(String hliIdList, String conversationId, String toolIdList,
            @Nullable String locationItem, @Nullable Locale locale) {
        this(hliIdList, conversationId, toolIdList, locationItem, locale, null);
    }
}
