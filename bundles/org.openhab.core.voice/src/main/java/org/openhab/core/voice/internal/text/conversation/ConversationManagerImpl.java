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

import static org.openhab.core.voice.VoiceManager.VOICE_SOURCE;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.config.core.ConfigParser;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.openhab.core.voice.internal.VoiceConfigurationConstants;
import org.openhab.core.voice.text.conversation.Conversation;
import org.openhab.core.voice.text.conversation.ConversationListener;
import org.openhab.core.voice.text.conversation.ConversationManager;
import org.openhab.core.voice.text.conversation.events.ConversationEventFactory;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The {@link ConversationManagerImpl} class manages active conversations.
 *
 * @author Miguel Álvarez Díez - Initial contribution
 * @author Florian Hotze - Initial contribution
 */
@Component(service = ConversationManager.class, configurationPid = VoiceConfigurationConstants.CONFIGURATION_PID)
@NonNullByDefault
public class ConversationManagerImpl implements ConversationManager, ConversationListener {
    private static final Pattern CONVERSATION_ID_PATTERN = Pattern.compile(CONVERSATION_ID_REGEX);

    private final Logger logger = LoggerFactory.getLogger(ConversationManagerImpl.class);

    private final Storage<PersistedConversationDTO> conversationStorage;
    private final Map<String, Conversation> activeConversations = new ConcurrentHashMap<>();
    private final EventPublisher eventPublisher;
    private final Clock clock;

    private volatile int historyLimit;

    @Activate
    public ConversationManagerImpl(final @Reference StorageService storageService,
            final @Reference EventPublisher eventPublisher, Map<String, Object> config) {
        this(storageService, eventPublisher, config, Clock.systemUTC());
    }

    ConversationManagerImpl(StorageService storageService, EventPublisher eventPublisher, Map<String, Object> config,
            Clock clock) {
        this.conversationStorage = storageService.getStorage(Conversation.class.getName(),
                this.getClass().getClassLoader());
        this.eventPublisher = eventPublisher;
        this.clock = clock;

        processConfig(config);
    }

    private void processConfig(Map<String, Object> config) {
        historyLimit = ConfigParser.valueAsOrElse(
                config.get(VoiceConfigurationConstants.CONFIG_CONVERSATION_HISTORY_LIMIT), Integer.class,
                Conversation.DEFAULT_MAX_MESSAGES);
    }

    @Modified
    public void modified(Map<String, Object> config) {
        processConfig(config);
        setHistoryLimit(historyLimit);
    }

    protected void setHistoryLimit(int limit) {
        this.historyLimit = limit;
        activeConversations.values().forEach(c -> c.setMaxMessages(limit));
    }

    @Override
    public @Nullable Conversation getConversation(String id, boolean createIfMissing) {
        Conversation conversation;
        if (id.isBlank() && createIfMissing) {
            logger.debug("Creating new unpersisted conversation");
            conversation = new Conversation("");
            conversation.setMaxMessages(historyLimit);
            return conversation;
        }
        if (createIfMissing) {
            validateConversationId(id);
        }

        conversation = activeConversations.get(id);
        if (conversation != null) {
            // return same reference when possible
            return conversation;
        }
        synchronized (this) {
            // re-check whether conversation became active since last check
            conversation = activeConversations.get(id);
            if (conversation != null) {
                conversation.setMaxMessages(historyLimit);
                // return same reference when possible
                return conversation;
            }
            // load conversation from storage or create a new one
            PersistedConversationDTO persistedConversationDTO = conversationStorage.get(id);
            if (persistedConversationDTO != null) {
                logger.debug("Conversation '{}' found", id);
                conversation = new Conversation(id, persistedConversationDTO.createdAt(),
                        persistedConversationDTO.lastUpdated(),
                        persistedConversationDTO.messages().stream().map(PersistedMessageDTO::toMessage).toList());
            } else if (createIfMissing) {
                logger.debug("Creating new conversation '{}'", id);
                conversation = new Conversation(id, clock);
                eventPublisher.post(ConversationEventFactory.createConversationCreatedEvent(id, VOICE_SOURCE));
            } else {
                return null;
            }
            conversation.addListener(this);
            conversation.setMaxMessages(historyLimit);
            activeConversations.put(conversation.getId(), conversation);
            return conversation;
        }
    }

    /**
     * Checks that a non-blank conversation id matches {@link ConversationManager#CONVERSATION_ID_REGEX}.
     *
     * @param id the conversation id
     * @throws IllegalArgumentException if the id is invalid
     */
    public static void validateConversationId(String id) {
        if (!id.isBlank() && !CONVERSATION_ID_PATTERN.matcher(id).matches()) {
            throw new IllegalArgumentException(
                    String.format("Invalid conversation id '%s': must match %s", id, CONVERSATION_ID_REGEX));
        }
    }

    /**
     * Persists the conversation state to storage.
     *
     * <p>
     * If the conversation is empty (no messages), it should be removed from storage.
     * If the ID is blank, it should not be persisted to storage.
     *
     * @param conversation the conversation to save
     */
    private void storeConversation(Conversation conversation) {
        String id = conversation.getId();
        if (id.isBlank()) {
            return;
        }
        if (conversation.getMessages().isEmpty()) {
            removeConversation(id);
        } else {
            logger.debug("Storing conversation '{}' with {} messages...", id, conversation.getMessages().size());
            conversationStorage.put(id, new PersistedConversationDTO(id, conversation.getCreated(),
                    conversation.getLastUpdated(), new ArrayList<>(
                            conversation.getMessages().stream().map(PersistedMessageDTO::fromMessage).toList())));
            activeConversations.put(id, conversation);
        }
    }

    @Override
    public void removeConversation(String id) {
        logger.debug("Removing conversation '{}'", id);
        Conversation conversation = activeConversations.remove(id);
        if (conversation != null) {
            conversation.removeListener(this);
        }
        if (!id.isBlank()) {
            conversationStorage.remove(id);
            eventPublisher.post(ConversationEventFactory.createConversationRemovedEvent(id, VOICE_SOURCE));
        }
    }

    @Override
    public Collection<Conversation> getConversations() {
        // Ensure all stored conversations are in the active map
        for (String id : conversationStorage.getKeys()) {
            if (!activeConversations.containsKey(id)) {
                getConversation(id, false);
            }
        }
        return activeConversations.values();
    }

    @Override
    public void onMessageAdded(Conversation conversation, Conversation.Message message) {
        eventPublisher.post(ConversationEventFactory.createConversationMessageAddedEvent(conversation.getId(),
                message.id(), message.role(), message.content(), VOICE_SOURCE));
        storeConversation(conversation);
    }

    @Override
    public void onMessagesRemoved(Conversation conversation, int sinceRemovedMessagesId) {
        if (conversation.getMessages().isEmpty()) {
            removeConversation(conversation.getId());
        } else {
            eventPublisher.post(ConversationEventFactory.createConversationMessagesRemovedEvent(conversation.getId(),
                    sinceRemovedMessagesId, VOICE_SOURCE));
            storeConversation(conversation);
        }
    }
}
