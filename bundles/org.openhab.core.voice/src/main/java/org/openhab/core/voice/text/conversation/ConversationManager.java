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
package org.openhab.core.voice.text.conversation;

import java.util.Collection;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * The {@link ConversationManager} is responsible for managing the lifecycle and persistence of {@link Conversation}s.
 *
 * <p>
 * Implementations should:
 * <ul>
 * <li>Automatically persist a persistable {@link Conversation} whenever a message is added or messages are
 * removed.</li>
 * <li>Emit {@link org.openhab.core.voice.text.conversation.events.ConversationEvent} implementations accordingly.</li>
 * <li>If a conversation has a blank ID, it must not be persisted and events must not be emitted.</li>
 * </ul>
 *
 * <p>
 * Implementations may limit the number of conversations they keep and remove the least recently updated ones when a
 * new conversation is created.
 *
 * @author Florian Hotze - Initial contribution
 */
@NonNullByDefault
public interface ConversationManager {
    /**
     * The maximum length of a conversation ID.
     *
     * <p>
     * Implementations remove stored conversations with a longer ID.
     *
     * @since 5.3.0
     */
    int MAX_CONVERSATION_ID_LENGTH = 128;

    /**
     * The regular expression a non-blank ID must match for a conversation to be created or used with it.
     * It also limits the ID to {@link #MAX_CONVERSATION_ID_LENGTH} characters.
     *
     * <p>
     * Conversations stored under other IDs (e.g. created by earlier versions) can only be looked up without creating
     * them (e.g. to list or remove them), unless the ID is longer than {@link #MAX_CONVERSATION_ID_LENGTH}.
     *
     * @since 5.3.0
     */
    String CONVERSATION_ID_REGEX = "[a-zA-Z_0-9-]{1," + MAX_CONVERSATION_ID_LENGTH + "}";

    /**
     * Gets a conversation by its identifier.
     *
     * <p>
     * If no conversation with that ID exists, create a new conversation.
     *
     * @param id the unique identifier of the conversation
     * @return the conversation
     * @throws IllegalArgumentException if the non-blank <code>id</code> does not match {@link #CONVERSATION_ID_REGEX},
     *             e.g. because it is longer than {@link #MAX_CONVERSATION_ID_LENGTH}
     */
    default Conversation getConversation(String id) {
        return Objects.requireNonNull(getConversation(id, true));
    }

    /**
     * Gets a conversation by its unique ID.
     *
     * @param id the unique identifier of the conversation
     * @param createIfMissing whether to create a conversation with the provided <code>id</code> if none exists
     * @return the conversation
     * @throws IllegalArgumentException if <code>createIfMissing</code> is <code>true</code> and the non-blank
     *             <code>id</code> does not match {@link #CONVERSATION_ID_REGEX}, e.g. because it is longer than
     *             {@link #MAX_CONVERSATION_ID_LENGTH}
     */
    @Nullable
    Conversation getConversation(String id, boolean createIfMissing);

    /**
     * Explicitly removes a conversation storage.
     *
     * @param id the conversation identifier
     */
    void removeConversation(String id);

    /**
     * Returns all currently active or stored conversations.
     *
     * @return a collection of all conversations
     */
    Collection<Conversation> getConversations();
}
