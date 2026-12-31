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
package org.openhab.core.voice.text.conversation.events;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.events.AbstractEvent;

/**
 * Abstract implementation of a conversation event which will be posted for conversation changes.
 *
 * @author Miguel Álvarez Díez - Initial contribution
 * @author Dan Cunningham - Add owner to the payload
 */
@NonNullByDefault
public abstract class ConversationEvent extends AbstractEvent {
    private final String conversationId;

    /**
     * Must be called in subclass constructor to create a new event.
     *
     * @param topic the topic
     * @param payload the payload
     * @param source the source
     * @param conversationId the unique ID of the conversation
     */
    protected ConversationEvent(String topic, String payload, @Nullable String source, String conversationId) {
        super(topic, payload, source);
        this.conversationId = conversationId;
    }

    @Override
    public abstract String getType();

    public String getConversationId() {
        return conversationId;
    }

    /**
     * The payload of a conversation event. Conversations of different owners can have the same ID and so the same
     * topic; {@code owner} tells them apart.
     */
    public static class ConversationDTO {
        public String conversationId = "";
        /**
         * The owner of the conversation in the text form that the REST API uses too, see
         * {@link org.openhab.core.voice.text.conversation.ConversationOwner#format}: <code>user:</code> followed by the
         * user name, <code>anonymous</code> for the clients without credentials, or <code>none</code>. Event streams
         * send the event to that user, to every client for <code>anonymous</code>, and otherwise only to
         * administrators.
         *
         * @since 5.3.1
         */
        public @Nullable String owner;

        public ConversationDTO withConversationId(String conversationId) {
            this.conversationId = conversationId;
            return this;
        }
    }
}
