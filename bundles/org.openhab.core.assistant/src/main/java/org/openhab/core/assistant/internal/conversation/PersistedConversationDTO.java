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
package org.openhab.core.voice.internal.text.conversation;

import java.time.Instant;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.voice.text.conversation.ConversationOwner;

/**
 * The {@link PersistedConversationDTO} class contains a list of messages in between the users and a
 * LanguageInterpreter.
 * It is used to store {@link org.openhab.core.voice.text.conversation.Conversation}s using a
 * {@link org.openhab.core.storage.StorageService}.
 *
 * <p>
 * The owner is stored in its text form, see {@link ConversationOwner#format(ConversationOwner)}, also when the
 * conversation has no owner. Conversations stored before 5.3.1 have no owner field and belong to the clients without
 * credentials. The id is only missing in an entry edited by hand.
 *
 * @author Miguel Álvarez Díez - Initial contribution
 * @author Dan Cunningham - Add owner
 */
@NonNullByDefault
public record PersistedConversationDTO(@Nullable String id, @Nullable String owner, Instant createdAt,
        Instant lastUpdated, List<PersistedMessageDTO> messages) {

    /**
     * @return the owner of the conversation, or null if it has no owner; conversations stored before 5.3.1 belong
     *         to the clients without credentials
     * @throws IllegalArgumentException if the stored owner is not a valid text form
     */
    @Nullable
    ConversationOwner conversationOwner() {
        String text = owner;
        return text != null ? ConversationOwner.parse(text) : ConversationOwner.ANONYMOUS;
    }
}
