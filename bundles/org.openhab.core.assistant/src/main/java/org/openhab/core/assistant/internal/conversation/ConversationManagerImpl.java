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
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.auth.User;
import org.openhab.core.auth.UserRegistry;
import org.openhab.core.common.registry.RegistryChangeListener;
import org.openhab.core.config.core.ConfigParser;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.openhab.core.voice.internal.VoiceConfigurationConstants;
import org.openhab.core.voice.text.conversation.Conversation;
import org.openhab.core.voice.text.conversation.ConversationListener;
import org.openhab.core.voice.text.conversation.ConversationManager;
import org.openhab.core.voice.text.conversation.ConversationOwner;
import org.openhab.core.voice.text.conversation.ConversationRole;
import org.openhab.core.voice.text.conversation.events.ConversationEventFactory;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The {@link ConversationManagerImpl} class manages active conversations.
 *
 * <p>
 * Conversations are stored under their owner, see {@link ConversationOwner#format(ConversationOwner)}, a colon and
 * their ID, so the keys of an owner are grouped. Valid IDs contain no colon, so a key stays unambiguous although user
 * names may contain colons. Conversations stored before 5.3.1 were stored under their ID alone and belong to the
 * clients without credentials; they are moved to their key once, when they are loaded, or removed if their ID
 * contains a colon.
 *
 * <p>
 * When a user is removed from the {@link UserRegistry}, their conversations are removed too, so an account created
 * later with the same name does not get them. Users removed while openHAB is not running keep their conversations.
 *
 * @author Miguel Álvarez Díez - Initial contribution
 * @author Florian Hotze - Initial contribution
 * @author Dan Cunningham - Add conversation owners
 */
@Component(service = ConversationManager.class, configurationPid = VoiceConfigurationConstants.CONFIGURATION_PID)
@NonNullByDefault
public class ConversationManagerImpl implements ConversationManager, ConversationListener {
    private static final Pattern CONVERSATION_ID_PATTERN = Pattern.compile(CONVERSATION_ID_REGEX);
    private static final String STORAGE_KEY_SEPARATOR = ":";

    private final Logger logger = LoggerFactory.getLogger(ConversationManagerImpl.class);

    private final Storage<PersistedConversationDTO> conversationStorage;
    // keyed by storage key, see storageKey()
    private final Map<String, Conversation> activeConversations = new ConcurrentHashMap<>();
    private final EventPublisher eventPublisher;
    private final UserRegistry userRegistry;
    private final Clock clock;
    private final RegistryChangeListener<User> userRegistryListener = new RegistryChangeListener<>() {
        @Override
        public void added(User element) {
        }

        @Override
        public void removed(User element) {
            removeConversations(ConversationOwner.user(element.getName()));
        }

        @Override
        public void updated(User oldElement, User element) {
        }
    };

    private volatile int historyLimit;
    private volatile int conversationLimit;
    private volatile int maxUserTextLength;

    @Activate
    public ConversationManagerImpl(final @Reference StorageService storageService,
            final @Reference EventPublisher eventPublisher, final @Reference UserRegistry userRegistry,
            Map<String, Object> config) {
        this(storageService, eventPublisher, userRegistry, config, Clock.systemUTC());
    }

    ConversationManagerImpl(StorageService storageService, EventPublisher eventPublisher, UserRegistry userRegistry,
            Map<String, Object> config, Clock clock) {
        this.conversationStorage = storageService.getStorage(Conversation.class.getName(),
                this.getClass().getClassLoader());
        this.eventPublisher = eventPublisher;
        this.userRegistry = userRegistry;
        this.clock = clock;

        processConfig(config);

        // Load all stored conversations, so the limit is enforced on them and later checks only need the active map.
        for (String key : List.copyOf(conversationStorage.getKeys())) {
            loadStoredConversation(key);
        }
        enforceConversationLimit(conversationLimit);
        userRegistry.addRegistryChangeListener(userRegistryListener);
    }

    @Deactivate
    public void deactivate() {
        userRegistry.removeRegistryChangeListener(userRegistryListener);
    }

    private void processConfig(Map<String, Object> config) {
        historyLimit = ConfigParser.valueAsOrElse(
                config.get(VoiceConfigurationConstants.CONFIG_CONVERSATION_HISTORY_LIMIT), Integer.class,
                Conversation.DEFAULT_MAX_MESSAGES);
        int limit = ConfigParser.valueAsOrElse(config.get(VoiceConfigurationConstants.CONFIG_CONVERSATION_LIMIT),
                Integer.class, VoiceConfigurationConstants.DEFAULT_CONVERSATION_LIMIT);
        // the config description minimum is not enforced for configuration files
        conversationLimit = Math.max(limit, VoiceConfigurationConstants.MIN_CONVERSATION_LIMIT);
        maxUserTextLength = VoiceConfigurationConstants.getMaxUserTextLength(config);
    }

    @Modified
    public void modified(Map<String, Object> config) {
        processConfig(config);
        setHistoryLimit(historyLimit);
        enforceConversationLimit(conversationLimit);
    }

    /**
     * Removes the least recently updated conversations of each owner until at most <code>maxConversations</code> of
     * each owner remain.
     *
     * @param maxConversations the maximum number of conversations to keep for each owner
     */
    private synchronized void enforceConversationLimit(int maxConversations) {
        Set<@Nullable ConversationOwner> owners = new HashSet<>();
        activeConversations.values().forEach(conversation -> owners.add(conversation.getOwner()));
        owners.forEach(owner -> enforceConversationLimit(owner, maxConversations));
    }

    /**
     * Removes the least recently updated conversations of an owner until at most <code>maxConversations</code> of
     * that owner remain. The limit applies to each owner, so nobody can push out the conversations of others.
     *
     * <p>
     * All stored conversations are loaded on activation and {@link #storeConversation(Conversation)} only stores
     * conversations that are in the active map, so counting the active map is sufficient.
     *
     * @param owner the owner, or null for the conversations without an owner
     * @param maxConversations the maximum number of conversations to keep for the owner
     */
    private synchronized void enforceConversationLimit(@Nullable ConversationOwner owner, int maxConversations) {
        // snapshot the timestamps, as they may change while sorting
        record Entry(String id, Instant lastUpdated) {
        }
        List<Entry> candidates = activeConversations.values().stream().filter(c -> Objects.equals(owner, c.getOwner()))
                .map(c -> new Entry(c.getId(), c.getLastUpdated()))
                .sorted(Comparator.comparing(Entry::lastUpdated).thenComparing(Entry::id)).toList();
        int surplus = candidates.size() - maxConversations;
        for (int i = 0; i < surplus; i++) {
            String id = candidates.get(i).id();
            logger.debug(
                    "Conversation limit of {} exceeded, removing least recently updated conversation '{}' of owner '{}'",
                    maxConversations, id, ConversationOwner.format(owner));
            removeConversation(id, owner);
        }
    }

    protected void setHistoryLimit(int limit) {
        this.historyLimit = limit;
        activeConversations.values().forEach(c -> c.setMaxMessages(limit));
    }

    @Override
    public @Nullable Conversation getConversation(String id, @Nullable ConversationOwner owner,
            boolean createIfMissing) {
        Conversation conversation;
        if (id.isBlank() && createIfMissing) {
            logger.debug("Creating new unpersisted conversation");
            conversation = new Conversation("", null, clock);
            conversation.setMaxMessages(historyLimit);
            return conversation;
        }
        if (createIfMissing) {
            validateConversationId(id);
        }
        String key = storageKey(owner, id);
        if (key == null) {
            return null;
        }

        conversation = activeConversations.get(key);
        if (conversation != null) {
            // return same reference when possible
            return conversation;
        }
        synchronized (this) {
            // re-check whether conversation became active since last check
            conversation = activeConversations.get(key);
            if (conversation != null) {
                conversation.setMaxMessages(historyLimit);
                // return same reference when possible
                return conversation;
            }
            // load conversation from storage or create a new one
            conversation = loadStoredConversation(key);
            if (conversation != null) {
                return conversation;
            } else if (!createIfMissing) {
                return null;
            }
            // make room for the new conversation
            enforceConversationLimit(owner, conversationLimit - 1);
            logger.debug("Creating new conversation '{}'", id);
            conversation = new Conversation(id, owner, clock);
            eventPublisher.post(ConversationEventFactory.createConversationCreatedEvent(id, owner, VOICE_SOURCE));
            return activate(key, conversation);
        }
    }

    /**
     * Loads a stored conversation, unless it is already active, or removes it from storage if it may no longer be
     * used. A conversation stored before 5.3.1 is moved to its key first.
     *
     * @param storedKey the storage key
     * @return the active conversation, or null if none is stored under the key or it was removed
     */
    private synchronized @Nullable Conversation loadStoredConversation(String storedKey) {
        String key = storedKey;
        Conversation conversation = activeConversations.get(key);
        if (conversation != null) {
            return conversation;
        }
        PersistedConversationDTO persistedConversationDTO = conversationStorage.get(key);
        if (persistedConversationDTO == null) {
            return null;
        }
        String storedId = persistedConversationDTO.id();
        ConversationOwner owner;
        try {
            owner = persistedConversationDTO.conversationOwner();
        } catch (IllegalArgumentException e) {
            logger.info("Removing stored conversation '{}', as its owner is invalid", key);
            conversationStorage.remove(key);
            return null;
        }
        if (storedId != null && persistedConversationDTO.owner() == null && key.equals(storedId)) {
            // stored before 5.3.1 under its id alone
            String anonymousKey = storageKey(owner, storedId);
            if (anonymousKey != null) {
                if (conversationStorage.get(anonymousKey) != null) {
                    logger.info("Removing stored conversation '{}', as the clients without credentials already have"
                            + " one with this id", key);
                    conversationStorage.remove(key);
                    return null;
                }
                logger.debug("Moving stored conversation '{}' to the key of the clients without credentials", key);
                persistedConversationDTO = new PersistedConversationDTO(storedId, ConversationOwner.format(owner),
                        persistedConversationDTO.createdAt(), persistedConversationDTO.lastUpdated(),
                        persistedConversationDTO.messages());
                // written before the old entry is removed, so a crash in between cannot lose the conversation
                conversationStorage.put(anonymousKey, persistedConversationDTO);
                conversationStorage.remove(key);
                key = anonymousKey;
            }
        }
        if (storedId == null || !key.equals(storageKey(owner, storedId))) {
            // such as one without an id, or one stored before 5.3.0 with a colon in its id, whose key could be
            // another owner's
            logger.info("Removing stored conversation '{}', as it is not stored under the key of its owner and id",
                    key);
            conversationStorage.remove(key);
            return null;
        }
        String id = storedId;
        if (id.length() > MAX_CONVERSATION_ID_LENGTH) {
            // such ids are rejected since the maximum length was introduced, but may still be stored
            logger.info("Removing stored conversation with an id of {} characters, as it is longer than {}",
                    id.length(), MAX_CONVERSATION_ID_LENGTH);
            removeConversation(id, owner);
            return null;
        }
        if (containsTooLongUserMessage(persistedConversationDTO)) {
            // such messages are rejected since the maximum length was introduced, but may still be stored
            logger.info("Removing stored conversation '{}', as it contains a user message longer than {} characters",
                    id, maxUserTextLength);
            removeConversation(id, owner);
            return null;
        }
        logger.debug("Conversation '{}' found", id);
        return activate(key,
                new Conversation(id, owner, persistedConversationDTO.createdAt(),
                        persistedConversationDTO.lastUpdated(),
                        persistedConversationDTO.messages().stream().map(PersistedMessageDTO::toMessage).toList()));
    }

    private Conversation activate(String key, Conversation conversation) {
        conversation.addListener(this);
        conversation.setMaxMessages(historyLimit);
        activeConversations.put(key, conversation);
        return conversation;
    }

    /**
     * Gets the key a conversation is stored under, see the class documentation.
     *
     * @return the key, or null if no conversation can be stored with this ID, because it is blank or contains a colon
     */
    private static @Nullable String storageKey(@Nullable ConversationOwner owner, String id) {
        if (id.isBlank() || id.contains(STORAGE_KEY_SEPARATOR)) {
            return null;
        }
        return ConversationOwner.format(owner) + STORAGE_KEY_SEPARATOR + id;
    }

    private boolean containsTooLongUserMessage(PersistedConversationDTO conversation) {
        int limit = maxUserTextLength;
        return conversation.messages().stream()
                .anyMatch(m -> m.role() == ConversationRole.USER && m.content().length() > limit);
    }

    /**
     * Checks that a non-blank conversation id matches {@link ConversationManager#CONVERSATION_ID_REGEX}.
     *
     * @param id the conversation id
     * @throws IllegalArgumentException if the id is invalid
     */
    public static void validateConversationId(String id) {
        if (id.isBlank()) {
            return;
        }
        if (id.length() > MAX_CONVERSATION_ID_LENGTH) {
            // do not include the id in the message, as it is returned to the client and may be logged
            throw new IllegalArgumentException(String.format(
                    "Invalid conversation id: must not be longer than %d characters", MAX_CONVERSATION_ID_LENGTH));
        }
        if (!CONVERSATION_ID_PATTERN.matcher(id).matches()) {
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
     * If the conversation is not active (anymore), e.g. because it was removed while a message was added, it is not
     * persisted, so a removed conversation stays removed.
     *
     * @param conversation the conversation to save
     */
    private void storeConversation(Conversation conversation) {
        String id = conversation.getId();
        ConversationOwner owner = conversation.getOwner();
        String key = storageKey(owner, id);
        if (key == null) {
            return;
        }
        // same monitor as removeConversation(), so the check and the write cannot interleave with a removal
        synchronized (this) {
            // compare identity, so neither a removed instance nor a stale one replaced by a new instance is stored
            if (activeConversations.get(key) != conversation) { // NOPMD
                logger.debug("Not storing conversation '{}', as it has been removed", id);
                return;
            }
            List<Conversation.Message> messages = conversation.getMessages();
            if (messages.isEmpty()) {
                removeConversation(id, owner);
            } else {
                logger.debug("Storing conversation '{}' with {} messages...", id, messages.size());
                conversationStorage.put(key,
                        new PersistedConversationDTO(id, ConversationOwner.format(owner), conversation.getCreated(),
                                conversation.getLastUpdated(),
                                new ArrayList<>(messages.stream().map(PersistedMessageDTO::fromMessage).toList())));
            }
        }
    }

    @Override
    public synchronized boolean removeConversation(String id, @Nullable ConversationOwner owner) {
        String key = storageKey(owner, id);
        if (key == null) {
            return false;
        }
        logger.debug("Removing conversation '{}'", id);
        Conversation conversation = activeConversations.remove(key);
        if (conversation != null) {
            conversation.removeListener(this);
        }
        if (conversationStorage.remove(key) == null && conversation == null) {
            return false;
        }
        eventPublisher.post(ConversationEventFactory.createConversationRemovedEvent(id, owner, VOICE_SOURCE));
        return true;
    }

    private synchronized void removeConversations(ConversationOwner owner) {
        List<String> ids = activeConversations.values().stream().filter(c -> owner.equals(c.getOwner()))
                .map(Conversation::getId).toList();
        logger.debug("Removing {} conversations of removed user '{}'", ids.size(), owner.userName());
        ids.forEach(id -> removeConversation(id, owner));
    }

    @Override
    public Collection<Conversation> getConversations() {
        // Ensure all stored conversations are in the active map
        for (String key : List.copyOf(conversationStorage.getKeys())) {
            if (!activeConversations.containsKey(key)) {
                loadStoredConversation(key);
            }
        }
        return activeConversations.values();
    }

    @Override
    public void onMessageAdded(Conversation conversation, Conversation.Message message) {
        eventPublisher.post(ConversationEventFactory.createConversationMessageAddedEvent(conversation.getId(),
                conversation.getOwner(), message.id(), message.role(), message.content(), VOICE_SOURCE));
        storeConversation(conversation);
    }

    @Override
    public void onMessagesRemoved(Conversation conversation, int sinceRemovedMessagesId) {
        if (conversation.getMessages().isEmpty()) {
            // removes the conversation, unless it has already been removed or replaced
            storeConversation(conversation);
        } else {
            eventPublisher.post(ConversationEventFactory.createConversationMessagesRemovedEvent(conversation.getId(),
                    conversation.getOwner(), sinceRemovedMessagesId, VOICE_SOURCE));
            storeConversation(conversation);
        }
    }
}
