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
package org.openhab.core.assistant.conversation;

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
 * <li>Emit {@link org.openhab.core.assistant.conversation.events.ConversationEvent} implementations accordingly.</li>
 * <li>If a conversation has a blank ID, it must not be persisted and events must not be emitted.</li>
 * </ul>
 *
 * <p>
 * A conversation is identified by its owner and its ID, so conversations of different owners can have the same ID.
 * Rules, the console and dialog registrations use conversations without an owner, and pass null as the owner.
 *
 * <p>
 * Implementations may limit the number of conversations they keep for each owner and remove the least recently updated
 * ones of that owner when a new conversation is created.
 *
 * @author Florian Hotze - Initial contribution
 * @author Dan Cunningham - Add conversation owners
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
     * them (e.g. to list or remove them), unless the ID is longer than {@link #MAX_CONVERSATION_ID_LENGTH} or contains
     * a colon.
     *
     * @since 5.3.0
     */
    String CONVERSATION_ID_REGEX = "[a-zA-Z_0-9-]{1," + MAX_CONVERSATION_ID_LENGTH + "}";

    /**
     * Checks that a non-blank conversation id matches {@link #CONVERSATION_ID_REGEX}.
     *
     * @param id the conversation id
     * @throws IllegalArgumentException if the id is invalid
     * @since 5.4.0
     */
    static void validateConversationId(String id) {
        if (id.isBlank()) {
            return;
        }
        if (id.length() > MAX_CONVERSATION_ID_LENGTH) {
            // do not include the id in the message, as it is returned to the client and may be logged
            throw new IllegalArgumentException(String.format(
                    "Invalid conversation id: must not be longer than %d characters", MAX_CONVERSATION_ID_LENGTH));
        }
        if (!id.matches(CONVERSATION_ID_REGEX)) {
            throw new IllegalArgumentException(
                    String.format("Invalid conversation id '%s': must match %s", id, CONVERSATION_ID_REGEX));
        }
    }

    /**
     * Gets the conversation of an owner by its ID.
     *
     * <p>
     * If the owner has no conversation with that ID, a new conversation is created.
     *
     * @param id the identifier of the conversation; a blank ID gives a new conversation that is not stored
     * @param owner the owner of the conversation, or null for a conversation without an owner
     * @return the conversation
     * @throws IllegalArgumentException if the non-blank <code>id</code> does not match {@link #CONVERSATION_ID_REGEX}
     * @since 5.3.1
     */
    default Conversation getConversation(String id, @Nullable ConversationOwner owner) {
        return Objects.requireNonNull(getConversation(id, owner, true));
    }

    /**
     * Gets the conversation of an owner by its ID.
     *
     * @param id the identifier of the conversation; a blank ID gives a new conversation that is not stored
     * @param owner the owner of the conversation, or null for a conversation without an owner
     * @param createIfMissing whether to create a conversation for the owner with the provided <code>id</code> if none
     *            exists
     * @return the conversation, or null if none exists and <code>createIfMissing</code> is <code>false</code>
     * @throws IllegalArgumentException if <code>createIfMissing</code> is <code>true</code> and the non-blank
     *             <code>id</code> does not match {@link #CONVERSATION_ID_REGEX}
     * @since 5.3.1
     */
    @Nullable
    Conversation getConversation(String id, @Nullable ConversationOwner owner, boolean createIfMissing);

    /**
     * Removes the conversation of an owner.
     *
     * @param id the identifier of the conversation
     * @param owner the owner of the conversation, or null for a conversation without an owner
     * @return true if the conversation existed and was removed
     * @since 5.3.1
     */
    boolean removeConversation(String id, @Nullable ConversationOwner owner);

    /**
     * Returns all currently active or stored conversations of every owner, see {@link Conversation#getOwner()}.
     *
     * @return a collection of all conversations
     */
    Collection<Conversation> getConversations();
}
