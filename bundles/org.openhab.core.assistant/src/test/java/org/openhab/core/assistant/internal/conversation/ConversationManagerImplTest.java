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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.openhab.core.auth.GenericUser;
import org.openhab.core.auth.User;
import org.openhab.core.auth.UserRegistry;
import org.openhab.core.common.registry.RegistryChangeListener;
import org.openhab.core.events.Event;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.io.json.InstantTypeAdapter;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.openhab.core.voice.internal.VoiceConfigurationConstants;
import org.openhab.core.voice.text.conversation.Conversation;
import org.openhab.core.voice.text.conversation.ConversationException;
import org.openhab.core.voice.text.conversation.ConversationManager;
import org.openhab.core.voice.text.conversation.ConversationOwner;
import org.openhab.core.voice.text.conversation.ConversationRole;
import org.openhab.core.voice.text.conversation.events.ConversationCreatedEvent;
import org.openhab.core.voice.text.conversation.events.ConversationMessageAddedEvent;
import org.openhab.core.voice.text.conversation.events.ConversationMessagesRemovedEvent;
import org.openhab.core.voice.text.conversation.events.ConversationRemovedEvent;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Test class for {@link ConversationManagerImpl}.
 *
 * @author Florian Hotze - Initial contribution
 * @author Dan Cunningham - Add conversation owners
 */
@NonNullByDefault
public class ConversationManagerImplTest {
    private static final ConversationOwner ALICE = ConversationOwner.user("alice");
    private static final ConversationOwner BOB = ConversationOwner.user("bob");
    private static final ConversationOwner ANONYMOUS = ConversationOwner.ANONYMOUS;
    private static final @Nullable ConversationOwner[] OWNERS = { ALICE, BOB, ANONYMOUS, null };
    // writes and reads stored conversations as the JSON storage does
    private static final Gson STORAGE_GSON = new GsonBuilder()
            .registerTypeAdapter(Instant.class, new InstantTypeAdapter()).create();

    private final StorageService storageServiceMock = mock(StorageService.class);
    private final EventPublisher eventPublisherMock = mock(EventPublisher.class);
    private final UserRegistry userRegistryMock = mock(UserRegistry.class);
    @SuppressWarnings("unchecked")
    private final Storage<PersistedConversationDTO> storageMock = mock(Storage.class);

    private @NonNullByDefault({}) ConversationManagerImpl conversationManager;
    private MutableClock clock = new MutableClock(Instant.now());

    @BeforeEach
    public void setUp() {
        doReturn(storageMock).when(storageServiceMock).getStorage(eq(Conversation.class.getName()), any());
        conversationManager = new ConversationManagerImpl(storageServiceMock, eventPublisherMock, userRegistryMock,
                Map.of(VoiceConfigurationConstants.CONFIG_CONVERSATION_HISTORY_LIMIT, "10"), clock);
    }

    @AfterEach
    public void tearDown() {
        clearInvocations(storageServiceMock, eventPublisherMock, storageMock);
    }

    @Test
    public void getConversationCreatesNewConversationIfCreateIfMissingIsTrue() {
        String id = "test-conv";
        when(storageMock.get(id)).thenReturn(null);

        Conversation conversation = conversationManager.getConversation(id, null, true);

        assertNotNull(conversation);
        assertEquals(id, conversation.getId());
        assertTrue(conversation.getMessages().isEmpty());
    }

    @Test
    public void getConversationDoesNotCreateNewConversationIfCreateIfMissingIsFalse() {
        String id = "test-conv";
        when(storageMock.get(id)).thenReturn(null);

        Conversation conversation = conversationManager.getConversation(id, null, false);

        assertNull(conversation);
    }

    @ParameterizedTest
    @ValueSource(strings = { "kitchen.panel", "kitchen panel", "kitchen/panel", "k\u00f6che", "conv-1\n" })
    public void getConversationRejectsCreatingConversationWithInvalidId(String id) throws ConversationException {
        when(storageMock.get(id)).thenReturn(null);

        assertThrows(IllegalArgumentException.class, () -> conversationManager.getConversation(id, null, true));
        assertNull(conversationManager.getConversation(id, null, false));

        verify(eventPublisherMock, never()).post(any());
        verify(storageMock, never()).put(any(), any());
        assertTrue(conversationManager.getConversations().isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = { "a", "_", "1", "-", "conv-1", "Conv_2", "_conv", "1conv", "-conv", "ui-12-34" })
    public void getConversationCreatesConversationWithValidId(String id) {
        when(storageMock.get(id)).thenReturn(null);

        Conversation conversation = conversationManager.getConversation(id, null, true);

        assertNotNull(conversation);
        assertEquals(id, conversation.getId());
    }

    @Test
    public void getConversationCreatesConversationWithIdOfMaximumLength() {
        String id = "a".repeat(ConversationManager.MAX_CONVERSATION_ID_LENGTH);

        Conversation conversation = conversationManager.getConversation(id, null, true);

        assertNotNull(conversation);
        assertEquals(id, conversation.getId());
        assertEquals(128, id.length());
    }

    @Test
    public void getConversationRejectsCreatingConversationWithTooLongId() {
        String id = "a".repeat(ConversationManager.MAX_CONVERSATION_ID_LENGTH + 1);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> conversationManager.getConversation(id, null, true));
        assertFalse(Objects.requireNonNull(e.getMessage()).contains(id));
        assertThrows(IllegalArgumentException.class, () -> ConversationManagerImpl.validateConversationId(id));

        verify(eventPublisherMock, never()).post(any());
        verify(storageMock, never()).put(any(), any());
        assertTrue(conversationManager.getConversations().isEmpty());
    }

    @Test
    public void storedConversationsWithTooLongIdAreRemovedOnActivation() {
        Map<String, PersistedConversationDTO> stored = useMapBackedStorage();
        String tooLongId = "a".repeat(ConversationManager.MAX_CONVERSATION_ID_LENGTH + 1);
        String maxLengthId = "b".repeat(ConversationManager.MAX_CONVERSATION_ID_LENGTH);
        Instant now = Instant.now();
        stored.put(tooLongId, persistedConversation(tooLongId, now));
        stored.put(maxLengthId, persistedConversation(maxLengthId, now));
        stored.put("kitchen.panel", persistedConversation("kitchen.panel", now));

        ConversationManagerImpl manager = createManager(100);

        assertEquals(Set.of("anonymous:" + maxLengthId, "anonymous:kitchen.panel"), stored.keySet());
        assertNull(manager.getConversation(tooLongId, ANONYMOUS, false));
        assertEquals(Set.of(maxLengthId, "kitchen.panel"),
                Set.copyOf(manager.getConversations().stream().map(Conversation::getId).toList()));
        verify(eventPublisherMock).post(argThat(event -> event instanceof ConversationRemovedEvent
                && event.getTopic().contains("/" + tooLongId + "/")));
        verify(eventPublisherMock, times(1)).post(any(ConversationRemovedEvent.class));
    }

    @Test
    public void storedConversationWithInvalidIdCanOnlyBeLoadedListedAndRemoved() {
        String id = "kitchen.panel";
        Instant created = Instant.now().minus(5, ChronoUnit.MINUTES);
        PersistedConversationDTO persistedConversationDTO = new PersistedConversationDTO(id, null, created, created,
                new ArrayList<>(List.of(new PersistedMessageDTO(1, ConversationRole.USER, "Hello"))));
        when(storageMock.getKeys()).thenReturn(Set.of(id));
        when(storageMock.get(id)).thenReturn(persistedConversationDTO);

        Collection<Conversation> conversations = conversationManager.getConversations();
        assertEquals(1, conversations.size());
        assertEquals(id, conversations.iterator().next().getId());

        assertNotNull(conversationManager.getConversation(id, ANONYMOUS, false));
        assertThrows(IllegalArgumentException.class, () -> conversationManager.getConversation(id, ANONYMOUS, true));
        assertThrows(IllegalArgumentException.class, () -> conversationManager.getConversation(id, null, true));

        conversationManager.removeConversation(id, ANONYMOUS);
        verify(storageMock).remove("anonymous:" + id);
    }

    @Test
    public void getConversationEmitsEventOnCreatingNewConversation() {
        String id = "test-conv";
        when(storageMock.get(id)).thenReturn(null);

        conversationManager.getConversation(id, null, true);

        verify(eventPublisherMock).post(any(ConversationCreatedEvent.class));
    }

    @Test
    public void getConversationDoesNotEmitEventOnCreatingConversationWithBlankId() {
        String id = "";

        conversationManager.getConversation(id, null, true);

        verify(eventPublisherMock, never()).post(any(ConversationCreatedEvent.class));
    }

    @Test
    public void getConversationLoadsConversationFromStorage() {
        String id = "stored-conv";
        Instant created = Instant.now().minus(5, ChronoUnit.MINUTES);
        Instant lastUpdated = Instant.now();
        PersistedMessageDTO persistedMessageDTO = new PersistedMessageDTO(1, ConversationRole.USER, "Hello");
        ArrayList<PersistedMessageDTO> messages = new ArrayList<>(List.of(persistedMessageDTO));
        PersistedConversationDTO persistedConversationDTO = new PersistedConversationDTO(id, "none", created,
                lastUpdated, messages);
        when(storageMock.get("none:" + id)).thenReturn(persistedConversationDTO);

        Conversation conversation = Objects.requireNonNull(conversationManager.getConversation(id, null, true));

        assertNotNull(conversation);
        assertEquals(id, conversation.getId());
        assertEquals(created, conversation.getCreated());
        assertEquals(lastUpdated, conversation.getLastUpdated());
        assertEquals(1, conversation.getMessages().size());
        assertEquals("Hello", conversation.getMessages().getFirst().content());

        // Verify it was put into active conversations map by checking that subsequent call returns the same instance
        assertSame(conversation, conversationManager.getConversation(id, null, true));
    }

    @Test
    public void removeConversationRemovesFromStorage() {
        String id = "to-remove";
        conversationManager.getConversation(id, null, true);
        conversationManager.removeConversation(id, null);

        verify(storageMock).remove("none:" + id);
        verify(eventPublisherMock).post(any(ConversationRemovedEvent.class));
    }

    @Test
    public void removeConversationEmitsEvent() {
        String id = "to-remove";
        conversationManager.getConversation(id, null, true);
        conversationManager.removeConversation(id, null);

        verify(eventPublisherMock).post(any(ConversationRemovedEvent.class));
    }

    @Test
    public void removeConversationThatDoesNotExistEmitsNoEvent() {
        assertFalse(conversationManager.removeConversation("missing", ALICE));
        assertFalse(conversationManager.removeConversation("missing", null));

        verify(eventPublisherMock, never()).post(any());
    }

    @Test
    public void getConversationsReturnsAllFromStorage() {
        Instant created = Instant.now().minus(5, ChronoUnit.MINUTES);
        Instant lastUpdated = Instant.now();
        when(storageMock.getKeys()).thenReturn(Set.of("conv1", "conv2"));
        when(storageMock.get("conv1"))
                .thenReturn(new PersistedConversationDTO("conv1", null, created, lastUpdated, new ArrayList<>()));
        when(storageMock.get("conv2"))
                .thenReturn(new PersistedConversationDTO("conv2", null, created, lastUpdated, new ArrayList<>()));

        Collection<Conversation> conversations = conversationManager.getConversations();

        assertEquals(2, conversations.size());
    }

    @Test
    public void addMessageToAConversationEmitsEvent() throws ConversationException {
        String id = "event-test";
        Conversation conversation = Objects.requireNonNull(conversationManager.getConversation(id, null, true));
        clearInvocations(eventPublisherMock); // clear events from creating conversation

        conversation.addMessage(ConversationRole.USER, "Hello");

        verify(eventPublisherMock).post(any(ConversationMessageAddedEvent.class));
    }

    @Test
    public void addMessageToAConversationPersistsToStorage() throws ConversationException {
        String id = "storage-test";
        Conversation conversation = Objects.requireNonNull(conversationManager.getConversation(id, null, true));

        conversation.addMessage(ConversationRole.USER, "Hello");

        verify(storageMock).put(eq("none:" + id), any(PersistedConversationDTO.class));
    }

    @Test
    void addMessageToAConversationUpdatesLastUpdated() throws ConversationException {
        String id = "last-updated-test";
        Conversation conversation = Objects.requireNonNull(conversationManager.getConversation(id, null, true));
        Instant oldLastUpdated = conversation.getLastUpdated();
        // Advance the clock so adding a message is guaranteed to produce a newer timestamp.
        clock.setTime(oldLastUpdated.plusMillis(1));

        conversation.addMessage(ConversationRole.USER, "Hello");

        assertTrue(conversation.getLastUpdated().isAfter(conversation.getCreated()));
        assertTrue(conversation.getLastUpdated().isAfter(oldLastUpdated));
    }

    @Test
    public void addMessageToAConversationWithBlankIdDoesNotPersistToStorage() throws ConversationException {
        String id = "";
        Conversation conversation = Objects.requireNonNull(conversationManager.getConversation(id, null, true));

        conversation.addMessage(ConversationRole.USER, "Hello");

        verify(storageMock, never()).put(eq(id), any(PersistedConversationDTO.class));
    }

    @Test
    public void removeMessagesFromAConversationEmitsEvent() throws ConversationException {
        String id = "event-test";
        Conversation conversation = Objects.requireNonNull(conversationManager.getConversation(id, null, true));
        conversation.addMessage(ConversationRole.USER, "1");
        conversation.addMessage(ConversationRole.USER, "2");
        clearInvocations(eventPublisherMock); // clear events from creating conversation

        conversation.removeSinceMessage(1);
        verify(eventPublisherMock).post(any(ConversationMessagesRemovedEvent.class));

        conversation.removeSinceMessage(0);
        verify(eventPublisherMock).post(any(ConversationRemovedEvent.class));
    }

    @Test
    public void removeMessagesFromAConversationPersistsToStorage() throws ConversationException {
        String id = "event-test";
        Conversation conversation = Objects.requireNonNull(conversationManager.getConversation(id, null, true));
        conversation.addMessage(ConversationRole.USER, "1");
        conversation.addMessage(ConversationRole.USER, "2");
        clearInvocations(storageMock, storageServiceMock); // clear stores from setting up conversation

        conversation.removeSinceMessage(1);
        verify(storageMock).put(eq("none:" + id), any(PersistedConversationDTO.class));
        clearInvocations(storageMock, storageServiceMock);

        conversation.removeSinceMessage(0);
        verify(storageMock).remove(eq("none:" + id));
    }

    @Test
    public void removeMessagesFromAConversationWithBlankIdDoesNotPersistToStorage() throws ConversationException {
        String id = "";
        Conversation conversation = Objects.requireNonNull(conversationManager.getConversation(id, null, true));
        conversation.addMessage(ConversationRole.USER, "1");
        conversation.addMessage(ConversationRole.USER, "2");
        conversation.addMessage(ConversationRole.USER, "3");
        conversation.addMessage(ConversationRole.USER, "4");
        conversation.addMessage(ConversationRole.USER, "5");
        clearInvocations(storageMock, storageServiceMock); // clear stores from setting up conversation

        conversation.removeSinceMessage(3);
        conversation.removeSinceMessage(0);
        verify(storageMock, never()).put(eq(id), any(PersistedConversationDTO.class));
    }

    /**
     * Backs the storage mock with a map, so removed conversations are really gone from the storage.
     */
    private Map<String, PersistedConversationDTO> useMapBackedStorage() {
        Map<String, PersistedConversationDTO> stored = new HashMap<>();
        when(storageMock.getKeys()).thenAnswer(inv -> Set.copyOf(stored.keySet()));
        when(storageMock.get(any())).thenAnswer(inv -> stored.get(inv.getArgument(0)));
        when(storageMock.put(any(), any())).thenAnswer(inv -> stored.put(inv.getArgument(0), inv.getArgument(1)));
        when(storageMock.remove(any())).thenAnswer(inv -> stored.remove(inv.getArgument(0)));
        return stored;
    }

    private static PersistedConversationDTO persistedConversation(String id, Instant lastUpdated) {
        return new PersistedConversationDTO(id, null, lastUpdated, lastUpdated,
                new ArrayList<>(List.of(new PersistedMessageDTO(0, ConversationRole.USER, "Hello"))));
    }

    private ConversationManagerImpl createManager(int conversationLimit) {
        return new ConversationManagerImpl(storageServiceMock, eventPublisherMock, userRegistryMock,
                Map.of(VoiceConfigurationConstants.CONFIG_CONVERSATION_LIMIT, conversationLimit), clock);
    }

    private Conversation createConversationWithMessage(ConversationManagerImpl manager, String id)
            throws ConversationException {
        return createConversationWithMessage(manager, id, null);
    }

    private Conversation createConversationWithMessage(ConversationManagerImpl manager, String id,
            @Nullable ConversationOwner owner) throws ConversationException {
        Conversation conversation = Objects.requireNonNull(manager.getConversation(id, owner, true));
        conversation.addMessage(ConversationRole.USER, "Hello " + id);
        clock.setTime(clock.instant().plusSeconds(1));
        return conversation;
    }

    @Test
    public void creatingConversationBeyondLimitRemovesLeastRecentlyUpdated() throws ConversationException {
        Map<String, PersistedConversationDTO> stored = useMapBackedStorage();
        ConversationManagerImpl manager = createManager(3);
        createConversationWithMessage(manager, "c1");
        Conversation c2 = createConversationWithMessage(manager, "c2");
        createConversationWithMessage(manager, "c3");
        // c1 is now the least recently updated one, c2 is updated after c3
        c2.addMessage(ConversationRole.USER, "again");
        clock.setTime(clock.instant().plusSeconds(1));
        clearInvocations(eventPublisherMock);

        createConversationWithMessage(manager, "c4");

        assertEquals(Set.of("none:c2", "none:c3", "none:c4"), stored.keySet());
        assertNull(manager.getConversation("c1", null, false));
        assertEquals(Set.of("c2", "c3", "c4"),
                Set.copyOf(manager.getConversations().stream().map(Conversation::getId).toList()));
        verify(eventPublisherMock)
                .post(argThat(event -> event instanceof ConversationRemovedEvent && event.getTopic().contains("/c1/")));

        createConversationWithMessage(manager, "c5");

        assertEquals(Set.of("none:c2", "none:c4", "none:c5"), stored.keySet());
    }

    @Test
    public void creatingConversationWithinLimitDoesNotRemoveConversations() throws ConversationException {
        Map<String, PersistedConversationDTO> stored = useMapBackedStorage();
        ConversationManagerImpl manager = createManager(3);
        createConversationWithMessage(manager, "c1");
        createConversationWithMessage(manager, "c2");
        createConversationWithMessage(manager, "c3");

        assertEquals(Set.of("none:c1", "none:c2", "none:c3"), stored.keySet());
        verify(eventPublisherMock, never()).post(any(ConversationRemovedEvent.class));
    }

    @Test
    public void conversationLimitIsEnforcedOnActivation() {
        Map<String, PersistedConversationDTO> stored = useMapBackedStorage();
        Instant now = Instant.now();
        for (int i = 0; i < 5; i++) {
            stored.put("stored" + i, persistedConversation("stored" + i, now.plusSeconds(i)));
        }

        ConversationManagerImpl manager = createManager(2);

        assertEquals(Set.of("anonymous:stored3", "anonymous:stored4"), stored.keySet());
        assertEquals(2, manager.getConversations().size());
        verify(eventPublisherMock, times(3)).post(any(ConversationRemovedEvent.class));
    }

    @Test
    public void conversationLimitIsEnforcedWhenLowered() throws ConversationException {
        Map<String, PersistedConversationDTO> stored = useMapBackedStorage();
        ConversationManagerImpl manager = createManager(5);
        for (int i = 0; i < 5; i++) {
            createConversationWithMessage(manager, "c" + i);
        }
        assertEquals(5, stored.size());

        manager.modified(Map.of(VoiceConfigurationConstants.CONFIG_CONVERSATION_LIMIT, 2));

        assertEquals(Set.of("none:c3", "none:c4"), stored.keySet());
        assertEquals(2, manager.getConversations().size());

        manager.modified(Map.of(VoiceConfigurationConstants.CONFIG_CONVERSATION_LIMIT, 3));
        createConversationWithMessage(manager, "c5");
        assertEquals(Set.of("none:c3", "none:c4", "none:c5"), stored.keySet());
    }

    @Test
    public void conversationsWithBlankIdDoNotCountTowardsLimit() throws ConversationException {
        Map<String, PersistedConversationDTO> stored = useMapBackedStorage();
        ConversationManagerImpl manager = createManager(1);
        createConversationWithMessage(manager, "c1");

        Conversation unpersisted = createConversationWithMessage(manager, "");
        createConversationWithMessage(manager, " ");

        assertEquals(Set.of("none:c1"), stored.keySet());
        assertEquals(1, unpersisted.getMessages().size());
        verify(eventPublisherMock, never()).post(any(ConversationRemovedEvent.class));
    }

    @Test
    public void getConversationsDoesNotRecreateMissingConversations() {
        when(storageMock.getKeys()).thenReturn(Set.of("gone"));
        when(storageMock.get("gone")).thenReturn(null);

        assertTrue(conversationManager.getConversations().isEmpty());
        verify(eventPublisherMock, never()).post(any(ConversationCreatedEvent.class));
    }

    private static PersistedConversationDTO persistedConversation(String id, PersistedMessageDTO... messages) {
        Instant now = Instant.now();
        return new PersistedConversationDTO(id, null, now, now, new ArrayList<>(List.of(messages)));
    }

    @Test
    public void storedConversationsWithTooLongUserMessageAreRemovedOnActivation() {
        Map<String, PersistedConversationDTO> stored = useMapBackedStorage();
        int limit = VoiceConfigurationConstants.DEFAULT_MAX_USER_TEXT_LENGTH;
        stored.put("tooLong",
                persistedConversation("tooLong", new PersistedMessageDTO(0, ConversationRole.USER, "Hi"),
                        new PersistedMessageDTO(1, ConversationRole.OPENHAB, "Hello"),
                        new PersistedMessageDTO(2, ConversationRole.USER, "x".repeat(limit + 1))));
        stored.put("atLimit",
                persistedConversation("atLimit", new PersistedMessageDTO(0, ConversationRole.USER, "x".repeat(limit))));
        stored.put("longAnswer",
                persistedConversation("longAnswer", new PersistedMessageDTO(0, ConversationRole.USER, "Hi"),
                        new PersistedMessageDTO(1, ConversationRole.OPENHAB, "x".repeat(2 * limit))));

        ConversationManagerImpl manager = createManager(100);

        assertEquals(Set.of("anonymous:atLimit", "anonymous:longAnswer"), stored.keySet());
        assertNull(manager.getConversation("tooLong", ANONYMOUS, false));
        assertEquals(Set.of("atLimit", "longAnswer"),
                Set.copyOf(manager.getConversations().stream().map(Conversation::getId).toList()));
        verify(eventPublisherMock).post(
                argThat(event -> event instanceof ConversationRemovedEvent && event.getTopic().contains("/tooLong/")));
        verify(eventPublisherMock, times(1)).post(any(ConversationRemovedEvent.class));
    }

    @Test
    public void storedConversationsAreCheckedAgainstConfiguredMaxUserTextLength() {
        Map<String, PersistedConversationDTO> stored = useMapBackedStorage();
        stored.put("tooLong",
                persistedConversation("tooLong", new PersistedMessageDTO(0, ConversationRole.USER, "x".repeat(2001))));
        stored.put("short",
                persistedConversation("short", new PersistedMessageDTO(0, ConversationRole.USER, "x".repeat(2000))));

        new ConversationManagerImpl(storageServiceMock, eventPublisherMock, userRegistryMock,
                Map.of(VoiceConfigurationConstants.CONFIG_MAX_USER_TEXT_LENGTH, 2000), clock);

        assertEquals(Set.of("anonymous:short"), stored.keySet());
    }

    @Test
    public void removedConversationIsNotStoredAgainByConcurrentStore() throws Exception {
        Map<String, PersistedConversationDTO> stored = useMapBackedStorage();
        ConversationManagerImpl manager = createManager(10);
        Conversation conversation = createConversationWithMessage(manager, "c1");

        CountDownLatch putEntered = new CountDownLatch(1);
        CountDownLatch releasePut = new CountDownLatch(1);
        doAnswer(inv -> {
            putEntered.countDown();
            assertTrue(releasePut.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            return stored.put(inv.getArgument(0), inv.getArgument(1));
        }).when(storageMock).put(any(), any());

        // thread A is inside the storage put of storeConversation() while thread B removes the conversation
        Thread adder = startThread(() -> conversation.addMessage(ConversationRole.USER, "again"));
        assertTrue(putEntered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        Thread remover = startThread(() -> manager.removeConversation("c1", null));
        waitUntilDoneOrBlocked(remover);
        releasePut.countDown();
        joinThreads(adder, remover);

        assertConversationRemoved(manager, stored, conversation, "c1");
    }

    @Test
    public void conversationRemovedWhileMessageIsAddedIsNotStoredAgain() throws Exception {
        Map<String, PersistedConversationDTO> stored = useMapBackedStorage();
        ConversationManagerImpl manager = createManager(10);
        Conversation conversation = createConversationWithMessage(manager, "c1");

        CountDownLatch postEntered = new CountDownLatch(1);
        CountDownLatch releasePost = new CountDownLatch(1);
        doAnswer(inv -> {
            postEntered.countDown();
            assertTrue(releasePost.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            return null;
        }).when(eventPublisherMock).post(any(ConversationMessageAddedEvent.class));

        // thread A has notified the manager of the message, but not yet stored the conversation, while it is removed
        Thread adder = startThread(() -> conversation.addMessage(ConversationRole.USER, "again"));
        assertTrue(postEntered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        manager.removeConversation("c1", null);
        releasePost.countDown();
        joinThreads(adder);

        assertConversationRemoved(manager, stored, conversation, "c1");
    }

    private void assertConversationRemoved(ConversationManagerImpl manager,
            Map<String, PersistedConversationDTO> stored, Conversation conversation, String id)
            throws ConversationException {
        assertTrue(stored.isEmpty());
        assertNull(manager.getConversation(id, null, false));
        assertTrue(manager.getConversations().isEmpty());

        // the removed instance is no longer tracked, so further messages are not persisted
        conversation.addMessage(ConversationRole.USER, "after removal");
        assertTrue(stored.isEmpty());
    }

    private static final long TIMEOUT_SECONDS = 10;

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private final List<Throwable> threadFailures = new CopyOnWriteArrayList<>();

    private Thread startThread(ThrowingRunnable runnable) {
        Thread thread = new Thread(() -> {
            try {
                runnable.run();
            } catch (Exception | AssertionError e) {
                threadFailures.add(e);
            }
        });
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static void waitUntilDoneOrBlocked(Thread thread) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        while (thread.getState() != Thread.State.TERMINATED && thread.getState() != Thread.State.BLOCKED) {
            assertTrue(System.nanoTime() < deadline, "Thread neither finished nor blocked in time");
            Thread.sleep(1);
        }
    }

    private void joinThreads(Thread... threads) throws InterruptedException {
        for (Thread thread : threads) {
            thread.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
            assertFalse(thread.isAlive(), "Thread did not finish in time");
        }
        assertTrue(threadFailures.isEmpty(), () -> "Thread failed: " + threadFailures);
    }

    @Test
    public void sameIdOfDifferentOwnersGivesDifferentConversations() throws ConversationException {
        Map<String, String> stored = useJsonBackedStorage();
        ConversationManagerImpl manager = createManager(10);
        for (ConversationOwner owner : OWNERS) {
            Conversation conversation = Objects.requireNonNull(manager.getConversation("chat", owner, true));
            assertEquals(owner, conversation.getOwner());
            conversation.addMessage(ConversationRole.USER, "Hello from " + ConversationOwner.format(owner));
        }

        assertEquals(Set.of("user:alice:chat", "user:bob:chat", "anonymous:chat", "none:chat"), stored.keySet());
        for (ConversationOwner owner : OWNERS) {
            Conversation conversation = Objects.requireNonNull(manager.getConversation("chat", owner, false));
            assertEquals(owner, conversation.getOwner());
            assertEquals(List.of("Hello from " + ConversationOwner.format(owner)), contents(conversation));
        }
        assertEquals(4, manager.getConversations().size());
    }

    @Test
    public void lookupWithoutCreatingFindsOnlyTheConversationOfTheOwner() throws ConversationException {
        useJsonBackedStorage();
        ConversationManagerImpl manager = createManager(10);
        createConversationWithMessage(manager, "chat", BOB);

        assertNull(manager.getConversation("chat", ALICE, false));
        assertNull(manager.getConversation("chat", ANONYMOUS, false));
        assertNull(manager.getConversation("chat", null, false));
        assertNotNull(manager.getConversation("chat", BOB, false));
    }

    @Test
    public void ownersAreStoredAndLoadAfterRestart() throws ConversationException {
        Map<String, String> stored = useJsonBackedStorage();
        ConversationManagerImpl manager = createManager(10);
        for (ConversationOwner owner : OWNERS) {
            createConversationWithMessage(manager, "chat", owner);
        }

        assertEquals("user:alice", storedOwner(stored, "user:alice:chat"));
        assertEquals("user:bob", storedOwner(stored, "user:bob:chat"));
        assertEquals("anonymous", storedOwner(stored, "anonymous:chat"));
        assertEquals("none", storedOwner(stored, "none:chat"));

        ConversationManagerImpl restarted = createManager(10);
        for (ConversationOwner owner : OWNERS) {
            Conversation conversation = Objects.requireNonNull(restarted.getConversation("chat", owner, false));
            assertEquals(owner, conversation.getOwner());
            assertEquals(List.of("Hello chat"), contents(conversation));
        }
        assertEquals(4, restarted.getConversations().size());
    }

    @Test
    public void conversationStoredBeforeOwnersLoadsAsConversationOfClientsWithoutCredentials()
            throws ConversationException {
        Map<String, String> stored = useJsonBackedStorage();
        stored.put("ui-1-2",
                """
                        {"id": "ui-1-2", "createdAt": "2026-01-01T00:00:00Z", "lastUpdated": "2026-01-01T00:00:00Z",
                         "messages": [{"id": 0, "role": "USER", "content": "Hello"}, {"id": 1, "role": "OPENHAB", "content": "Hi"}]}
                        """);
        ConversationManagerImpl manager = createManager(10);

        Conversation conversation = Objects.requireNonNull(manager.getConversation("ui-1-2", ANONYMOUS, false));
        assertEquals(ANONYMOUS, conversation.getOwner());
        assertEquals(List.of("Hello", "Hi"), contents(conversation));
        assertNull(manager.getConversation("ui-1-2", null, false));
        assertNull(manager.getConversation("ui-1-2", ALICE, false));

        // clients without credentials keep using it, and it stays under their key
        assertSame(conversation, manager.getConversation("ui-1-2", ANONYMOUS, true));
        conversation.addMessage(ConversationRole.USER, "Again");
        assertEquals(Set.of("anonymous:ui-1-2"), stored.keySet());
        assertEquals("anonymous", storedOwner(stored, "anonymous:ui-1-2"));
    }

    @Test
    public void conversationStoredBeforeOwnersIsMovedToKeyOfClientsWithoutCredentialsOnce() {
        Map<String, String> stored = useJsonBackedStorage();
        stored.put("ui-1-2",
                """
                        {"id": "ui-1-2", "createdAt": "2026-01-01T00:00:00Z", "lastUpdated": "2026-01-02T00:00:00Z",
                         "messages": [{"id": 0, "role": "USER", "content": "Hello"}, {"id": 1, "role": "OPENHAB", "content": "Hi"}]}
                        """);

        ConversationManagerImpl manager = createManager(10);

        assertEquals(Set.of("anonymous:ui-1-2"), stored.keySet());
        assertEquals("anonymous", storedOwner(stored, "anonymous:ui-1-2"));
        String moved = Objects.requireNonNull(stored.get("anonymous:ui-1-2"));

        ConversationManagerImpl restarted = createManager(10);

        assertEquals(Map.of("anonymous:ui-1-2", moved), stored);
        for (ConversationManagerImpl started : List.of(manager, restarted)) {
            Conversation conversation = Objects.requireNonNull(started.getConversation("ui-1-2", ANONYMOUS, false));
            assertEquals(ANONYMOUS, conversation.getOwner());
            assertEquals(List.of("Hello", "Hi"), contents(conversation));
            assertEquals(Instant.parse("2026-01-01T00:00:00Z"), conversation.getCreated());
            assertEquals(Instant.parse("2026-01-02T00:00:00Z"), conversation.getLastUpdated());
        }
        verify(eventPublisherMock, never()).post(any());
    }

    @Test
    public void conversationStoredBeforeOwnersIsRemovedIfClientsWithoutCredentialsHaveOneWithItsId() {
        Map<String, String> stored = useJsonBackedStorage();
        stored.put("chat", """
                {"id": "chat", "createdAt": "2026-01-01T00:00:00Z", "lastUpdated": "2026-01-01T00:00:00Z",
                 "messages": [{"id": 0, "role": "USER", "content": "Stored before owners"}]}
                """);
        String kept = storedJson("chat", "anonymous");
        stored.put("anonymous:chat", kept);

        ConversationManagerImpl manager = createManager(10);

        assertEquals(Map.of("anonymous:chat", kept), stored);
        assertEquals(List.of("Hello"),
                contents(Objects.requireNonNull(manager.getConversation("chat", ANONYMOUS, false))));
        assertEquals(1, manager.getConversations().size());
        verify(eventPublisherMock, never()).post(any());
    }

    @Test
    public void conversationWithoutOwnerIsNotMistakenForConversationStoredBeforeOwners() throws ConversationException {
        Map<String, String> stored = useJsonBackedStorage();
        Objects.requireNonNull(createManager(10).getConversation("kitchen", null, true))
                .addMessage(ConversationRole.USER, "Hello");

        assertEquals(Set.of("none:kitchen"), stored.keySet());
        assertEquals("none", storedOwner(stored, "none:kitchen"));

        ConversationManagerImpl restarted = createManager(10);
        assertNull(Objects.requireNonNull(restarted.getConversation("kitchen", null, false)).getOwner());
        assertNull(restarted.getConversation("kitchen", ANONYMOUS, false));
        assertEquals(1, restarted.getConversations().size());
    }

    @Test
    public void storedConversationsThatCouldTakeTheKeyOfAnotherOwnerAreRemoved() {
        Map<String, String> stored = useJsonBackedStorage();
        // stored before owners under ids with a colon, which are now keys of a user's and a rule's conversation
        stored.put("user:alice:chat", storedJson("user:alice:chat", null));
        stored.put("none:kitchen", storedJson("none:kitchen", null));
        // not under the key of its owner
        stored.put("ui-1-2", storedJson("ui-1-2", "user:alice"));
        stored.put("user:alice:ui-1-2", storedJson("ui-1-2", "user:bob"));
        // owners that are none of the text forms
        stored.put("hall", storedJson("hall", "admin"));
        stored.put("admin:hall", storedJson("hall", "admin"));
        stored.put("kitchen.panel", storedJson("kitchen.panel", null));

        ConversationManagerImpl manager = createManager(10);

        assertEquals(Set.of("anonymous:kitchen.panel"), stored.keySet());
        assertNull(manager.getConversation("chat", ALICE, false));
        assertNull(manager.getConversation("chat", ANONYMOUS, false));
        assertNull(manager.getConversation("kitchen", null, false));
        assertNull(manager.getConversation("ui-1-2", ANONYMOUS, false));
        assertNull(manager.getConversation("ui-1-2", ALICE, false));
        assertNull(manager.getConversation("ui-1-2", BOB, false));
        assertNull(manager.getConversation("hall", ANONYMOUS, false));
        assertEquals(List.of("kitchen.panel"), manager.getConversations().stream().map(Conversation::getId).toList());
        verify(eventPublisherMock, never()).post(any());
    }

    @Test
    public void storedConversationWithoutIdIsRemoved() {
        Map<String, String> stored = useJsonBackedStorage();
        stored.put("chat", """
                {"createdAt": "2026-01-01T00:00:00Z", "lastUpdated": "2026-01-01T00:00:00Z",
                 "messages": [{"id": 0, "role": "USER", "content": "Hello"}]}
                """);
        stored.put("kitchen", storedJson("kitchen", null));

        ConversationManagerImpl manager = createManager(10);

        assertEquals(Set.of("anonymous:kitchen"), stored.keySet());
        assertNull(manager.getConversation("chat", ANONYMOUS, false));
        assertEquals(List.of("kitchen"), manager.getConversations().stream().map(Conversation::getId).toList());
        verify(eventPublisherMock, never()).post(any());
    }

    @Test
    public void idWithColonFindsNoConversationOfAnotherOwner() throws ConversationException {
        useJsonBackedStorage();
        ConversationManagerImpl manager = createManager(10);
        // user names may contain colons, so the id home:chat of alice would give the key of the chat of alice:home
        ConversationOwner aliceHome = ConversationOwner.user("alice:home");
        createConversationWithMessage(manager, "chat", aliceHome);

        assertNull(manager.getConversation("home:chat", ALICE, false));
        assertFalse(manager.removeConversation("home:chat", ALICE));
        assertNotNull(manager.getConversation("chat", aliceHome, false));
    }

    @Test
    public void removingConversationOfOwnerKeepsThoseOfOtherOwners() throws ConversationException {
        Map<String, String> stored = useJsonBackedStorage();
        ConversationManagerImpl manager = createManager(10);
        for (ConversationOwner owner : OWNERS) {
            createConversationWithMessage(manager, "chat", owner);
        }
        clearInvocations(eventPublisherMock);

        assertTrue(manager.removeConversation("chat", ALICE));
        assertFalse(manager.removeConversation("chat", ALICE));

        assertEquals(Set.of("anonymous:chat", "user:bob:chat", "none:chat"), stored.keySet());
        assertNull(manager.getConversation("chat", ALICE, false));
        assertNotNull(manager.getConversation("chat", BOB, false));
        assertNotNull(manager.getConversation("chat", ANONYMOUS, false));
        verify(eventPublisherMock, times(1)).post(any(ConversationRemovedEvent.class));

        manager.removeConversation("chat", null);

        assertEquals(Set.of("anonymous:chat", "user:bob:chat"), stored.keySet());
        assertNotNull(manager.getConversation("chat", ANONYMOUS, false));
    }

    @Test
    public void removingUserRemovesTheirConversations() throws ConversationException {
        Map<String, String> stored = useJsonBackedStorage();
        ConversationManagerImpl manager = createManager(10);
        RegistryChangeListener<User> listener = lastUserRegistryListener();
        createConversationWithMessage(manager, "a", ALICE);
        createConversationWithMessage(manager, "b", ALICE);
        createConversationWithMessage(manager, "a", BOB);
        createConversationWithMessage(manager, "a", ANONYMOUS);
        createConversationWithMessage(manager, "a", null);
        clearInvocations(eventPublisherMock);

        listener.removed(new GenericUser("alice"));

        assertEquals(Set.of("anonymous:a", "user:bob:a", "none:a"), stored.keySet());
        assertNull(manager.getConversation("a", ALICE, false));
        assertNull(manager.getConversation("b", ALICE, false));
        assertEquals(3, manager.getConversations().size());
        verify(eventPublisherMock, times(2)).post(any(ConversationRemovedEvent.class));

        // an account created later with the same name starts without them
        assertTrue(Objects.requireNonNull(manager.getConversation("a", ALICE, true)).getMessages().isEmpty());
    }

    @Test
    public void addingOrUpdatingUserKeepsTheirConversations() throws ConversationException {
        Map<String, String> stored = useJsonBackedStorage();
        ConversationManagerImpl manager = createManager(10);
        RegistryChangeListener<User> listener = lastUserRegistryListener();
        createConversationWithMessage(manager, "a", ALICE);

        listener.added(new GenericUser("alice"));
        listener.updated(new GenericUser("alice"), new GenericUser("alice"));

        assertEquals(Set.of("user:alice:a"), stored.keySet());
    }

    @Test
    public void deactivateStopsListeningForRemovedUsers() {
        ConversationManagerImpl manager = createManager(10);
        RegistryChangeListener<User> listener = lastUserRegistryListener();

        manager.deactivate();

        verify(userRegistryMock).removeRegistryChangeListener(listener);
    }

    @Test
    public void conversationLimitAppliesToEachOwner() throws ConversationException {
        Map<String, String> stored = useJsonBackedStorage();
        ConversationManagerImpl manager = createManager(2);
        createConversationWithMessage(manager, "a1", ALICE);
        createConversationWithMessage(manager, "a2", ALICE);
        createConversationWithMessage(manager, "r1", null);
        createConversationWithMessage(manager, "b1", BOB);
        // clients without credentials create many conversations, which only push out their own
        for (int i = 0; i < 5; i++) {
            createConversationWithMessage(manager, "v" + i, ANONYMOUS);
        }

        assertEquals(Set.of("user:alice:a1", "user:alice:a2", "none:r1", "user:bob:b1", "anonymous:v3", "anonymous:v4"),
                stored.keySet());

        createConversationWithMessage(manager, "a3", ALICE);

        assertEquals(Set.of("user:alice:a2", "user:alice:a3", "none:r1", "user:bob:b1", "anonymous:v3", "anonymous:v4"),
                stored.keySet());
    }

    @Test
    public void conversationLimitAppliesToEachOwnerOnActivationAndWhenLowered() throws ConversationException {
        Map<String, String> stored = useJsonBackedStorage();
        ConversationManagerImpl manager = createManager(10);
        for (int i = 0; i < 3; i++) {
            for (ConversationOwner owner : OWNERS) {
                createConversationWithMessage(manager, "c" + i, owner);
            }
        }
        assertEquals(12, stored.size());

        ConversationManagerImpl restarted = createManager(2);

        assertEquals(Set.of("anonymous:c1", "anonymous:c2", "user:alice:c1", "user:alice:c2", "user:bob:c1",
                "user:bob:c2", "none:c1", "none:c2"), stored.keySet());

        restarted.modified(Map.of(VoiceConfigurationConstants.CONFIG_CONVERSATION_LIMIT, 1));

        assertEquals(Set.of("anonymous:c2", "user:alice:c2", "user:bob:c2", "none:c2"), stored.keySet());
        assertEquals(4, restarted.getConversations().size());
    }

    @Test
    public void eventsNameUserOwner() throws ConversationException {
        for (Event event : eventsOfConversation("chat", ALICE)) {
            assertEquals("user:alice", payload(event).get("owner").getAsString(), event.getType());
        }
    }

    @Test
    public void eventsMarkConversationOfClientsWithoutCredentials() throws ConversationException {
        for (Event event : eventsOfConversation("chat", ANONYMOUS)) {
            assertEquals("anonymous", payload(event).get("owner").getAsString(), event.getType());
        }
    }

    @Test
    public void eventsOfConversationWithoutOwnerNameNoOwner() throws ConversationException {
        for (Event event : eventsOfConversation("chat", null)) {
            assertEquals("none", payload(event).get("owner").getAsString(), event.getType());
        }
    }

    @Test
    public void eventsOfConversationsWithTheSameIdNameTheirOwners() throws ConversationException {
        for (ConversationOwner owner : OWNERS) {
            Objects.requireNonNull(conversationManager.getConversation("chat", owner, true))
                    .addMessage(ConversationRole.USER, "Hello");
        }

        ArgumentCaptor<Event> captor = ArgumentCaptor.forClass(Event.class);
        verify(eventPublisherMock, atLeastOnce()).post(captor.capture());
        List<String> owners = captor.getAllValues().stream()
                .filter(event -> event instanceof ConversationMessageAddedEvent).map(event -> {
                    assertEquals("openhab/conversations/chat/messageadded", event.getTopic());
                    return payload(event).get("owner").getAsString();
                }).toList();
        assertEquals(List.of("user:alice", "user:bob", "anonymous", "none"), owners);
    }

    @Test
    public void removedEventOfStoredConversationNamesItsOwner() {
        when(storageMock.remove("user:alice:alice-chat")).thenReturn(new PersistedConversationDTO("alice-chat",
                "user:alice", Instant.now(), Instant.now(), new ArrayList<>()));
        when(storageMock.remove("anonymous:visitor-chat")).thenReturn(new PersistedConversationDTO("visitor-chat",
                "anonymous", Instant.now(), Instant.now(), new ArrayList<>()));

        assertTrue(conversationManager.removeConversation("alice-chat", ALICE));
        assertTrue(conversationManager.removeConversation("visitor-chat", ANONYMOUS));

        verify(eventPublisherMock).post(argThat(event -> event instanceof ConversationRemovedEvent removed
                && "alice-chat".equals(removed.getConversationId())
                && "user:alice".equals(payload(event).get("owner").getAsString())));
        verify(eventPublisherMock).post(argThat(event -> event instanceof ConversationRemovedEvent removed
                && "visitor-chat".equals(removed.getConversationId())
                && "anonymous".equals(payload(event).get("owner").getAsString())));
    }

    /**
     * Creates a conversation for the owner, adds and removes messages, and returns the events of all four types.
     */
    private List<Event> eventsOfConversation(String id, @Nullable ConversationOwner owner)
            throws ConversationException {
        Conversation conversation = Objects.requireNonNull(conversationManager.getConversation(id, owner, true));
        conversation.addMessage(ConversationRole.USER, "1");
        conversation.addMessage(ConversationRole.USER, "2");
        conversation.removeSinceMessage(1);
        conversation.removeSinceMessage(0);

        ArgumentCaptor<Event> captor = ArgumentCaptor.forClass(Event.class);
        verify(eventPublisherMock, atLeastOnce()).post(captor.capture());
        List<Event> events = captor.getAllValues();
        assertEquals(List.of(ConversationCreatedEvent.TYPE, ConversationMessageAddedEvent.TYPE,
                ConversationMessageAddedEvent.TYPE, ConversationMessagesRemovedEvent.TYPE,
                ConversationRemovedEvent.TYPE), events.stream().map(Event::getType).toList());
        return events;
    }

    private static JsonObject payload(Event event) {
        return JsonParser.parseString(event.getPayload()).getAsJsonObject();
    }

    @SuppressWarnings("unchecked")
    private RegistryChangeListener<User> lastUserRegistryListener() {
        ArgumentCaptor<RegistryChangeListener<User>> captor = ArgumentCaptor.forClass(RegistryChangeListener.class);
        verify(userRegistryMock, atLeastOnce()).addRegistryChangeListener(captor.capture());
        return captor.getValue();
    }

    /**
     * Backs the storage mock with JSON texts, written and read as the JSON storage does, so tests see what is stored
     * and what loads after a restart.
     */
    private Map<String, String> useJsonBackedStorage() {
        Map<String, String> stored = new HashMap<>();
        when(storageMock.getKeys()).thenAnswer(inv -> Set.copyOf(stored.keySet()));
        when(storageMock.get(any())).thenAnswer(inv -> fromJson(stored.get(inv.getArgument(0))));
        when(storageMock.put(any(), any())).thenAnswer(inv -> fromJson(stored.put(inv.getArgument(0),
                STORAGE_GSON.toJson(inv.getArgument(1, PersistedConversationDTO.class)))));
        when(storageMock.remove(any())).thenAnswer(inv -> fromJson(stored.remove(inv.getArgument(0))));
        return stored;
    }

    private static @Nullable PersistedConversationDTO fromJson(@Nullable String json) {
        return json != null ? STORAGE_GSON.fromJson(json, PersistedConversationDTO.class) : null;
    }

    private static String storedJson(String id, @Nullable String owner) {
        return STORAGE_GSON.toJson(new PersistedConversationDTO(id, owner, Instant.now(), Instant.now(),
                new ArrayList<>(List.of(new PersistedMessageDTO(0, ConversationRole.USER, "Hello")))));
    }

    private static String storedOwner(Map<String, String> stored, String key) {
        return JsonParser.parseString(Objects.requireNonNull(stored.get(key))).getAsJsonObject().get("owner")
                .getAsString();
    }

    private static List<String> contents(Conversation conversation) {
        return conversation.getMessages().stream().map(Conversation.Message::content).toList();
    }

    /**
     * A {@link Clock} with a mutable instant so time-dependent tests are deterministic.
     */
    @NonNullByDefault({})
    private static class MutableClock extends Clock {
        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        private void setTime(Instant instant) {
            this.instant = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
