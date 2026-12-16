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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.openhab.core.voice.internal.VoiceConfigurationConstants;
import org.openhab.core.voice.text.conversation.Conversation;
import org.openhab.core.voice.text.conversation.ConversationException;
import org.openhab.core.voice.text.conversation.ConversationManager;
import org.openhab.core.voice.text.conversation.ConversationRole;
import org.openhab.core.voice.text.conversation.events.ConversationCreatedEvent;
import org.openhab.core.voice.text.conversation.events.ConversationMessageAddedEvent;
import org.openhab.core.voice.text.conversation.events.ConversationMessagesRemovedEvent;
import org.openhab.core.voice.text.conversation.events.ConversationRemovedEvent;

/**
 * Test class for {@link ConversationManagerImpl}.
 *
 * @author Florian Hotze - Initial contribution
 */
@NonNullByDefault
public class ConversationManagerImplTest {
    private final StorageService storageServiceMock = mock(StorageService.class);
    private final EventPublisher eventPublisherMock = mock(EventPublisher.class);
    @SuppressWarnings("unchecked")
    private final Storage<PersistedConversationDTO> storageMock = mock(Storage.class);

    private @NonNullByDefault({}) ConversationManagerImpl conversationManager;
    private MutableClock clock = new MutableClock(Instant.now());

    @BeforeEach
    public void setUp() {
        doReturn(storageMock).when(storageServiceMock).getStorage(eq(Conversation.class.getName()), any());
        conversationManager = new ConversationManagerImpl(storageServiceMock, eventPublisherMock,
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

        Conversation conversation = conversationManager.getConversation(id, true);

        assertNotNull(conversation);
        assertEquals(id, conversation.getId());
        assertTrue(conversation.getMessages().isEmpty());
    }

    @Test
    public void getConversationDoesNotCreateNewConversationIfCreateIfMissingIsFalse() {
        String id = "test-conv";
        when(storageMock.get(id)).thenReturn(null);

        Conversation conversation = conversationManager.getConversation(id, false);

        assertNull(conversation);
    }

    @ParameterizedTest
    @ValueSource(strings = { "kitchen.panel", "kitchen panel", "kitchen/panel", "k\u00f6che", "conv-1\n" })
    public void getConversationRejectsCreatingConversationWithInvalidId(String id) throws ConversationException {
        when(storageMock.get(id)).thenReturn(null);

        assertThrows(IllegalArgumentException.class, () -> conversationManager.getConversation(id, true));
        assertThrows(IllegalArgumentException.class, () -> conversationManager.getConversation(id));
        assertNull(conversationManager.getConversation(id, false));

        verify(eventPublisherMock, never()).post(any());
        verify(storageMock, never()).put(any(), any());
        assertTrue(conversationManager.getConversations().isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = { "a", "_", "1", "-", "conv-1", "Conv_2", "_conv", "1conv", "-conv", "ui-12-34" })
    public void getConversationCreatesConversationWithValidId(String id) {
        when(storageMock.get(id)).thenReturn(null);

        Conversation conversation = conversationManager.getConversation(id, true);

        assertNotNull(conversation);
        assertEquals(id, conversation.getId());
    }

    @Test
    public void getConversationCreatesConversationWithIdOfMaximumLength() {
        String id = "a".repeat(ConversationManager.MAX_CONVERSATION_ID_LENGTH);

        Conversation conversation = conversationManager.getConversation(id, true);

        assertNotNull(conversation);
        assertEquals(id, conversation.getId());
        assertEquals(128, id.length());
    }

    @Test
    public void getConversationRejectsCreatingConversationWithTooLongId() {
        String id = "a".repeat(ConversationManager.MAX_CONVERSATION_ID_LENGTH + 1);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> conversationManager.getConversation(id, true));
        assertFalse(Objects.requireNonNull(e.getMessage()).contains(id));
        assertThrows(IllegalArgumentException.class, () -> conversationManager.getConversation(id));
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

        assertEquals(Set.of(maxLengthId, "kitchen.panel"), stored.keySet());
        assertNull(manager.getConversation(tooLongId, false));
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
        PersistedConversationDTO persistedConversationDTO = new PersistedConversationDTO(id, created, created,
                new ArrayList<>(List.of(new PersistedMessageDTO(1, ConversationRole.USER, "Hello"))));
        when(storageMock.getKeys()).thenReturn(Set.of(id));
        when(storageMock.get(id)).thenReturn(persistedConversationDTO);

        Collection<Conversation> conversations = conversationManager.getConversations();
        assertEquals(1, conversations.size());
        assertEquals(id, conversations.iterator().next().getId());

        assertNotNull(conversationManager.getConversation(id, false));
        assertThrows(IllegalArgumentException.class, () -> conversationManager.getConversation(id, true));
        assertThrows(IllegalArgumentException.class, () -> conversationManager.getConversation(id));

        conversationManager.removeConversation(id);
        verify(storageMock).remove(id);
    }

    @Test
    public void getConversationEmitsEventOnCreatingNewConversation() {
        String id = "test-conv";
        when(storageMock.get(id)).thenReturn(null);

        conversationManager.getConversation(id);

        verify(eventPublisherMock).post(any(ConversationCreatedEvent.class));
    }

    @Test
    public void getConversationDoesNotEmitEventOnCreatingConversationWithBlankId() {
        String id = "";

        conversationManager.getConversation(id);

        verify(eventPublisherMock, never()).post(any(ConversationCreatedEvent.class));
    }

    @Test
    public void getConversationLoadsConversationFromStorage() {
        String id = "stored-conv";
        Instant created = Instant.now().minus(5, ChronoUnit.MINUTES);
        Instant lastUpdated = Instant.now();
        PersistedMessageDTO persistedMessageDTO = new PersistedMessageDTO(1, ConversationRole.USER, "Hello");
        ArrayList<PersistedMessageDTO> messages = new ArrayList<>(List.of(persistedMessageDTO));
        PersistedConversationDTO persistedConversationDTO = new PersistedConversationDTO(id, created, lastUpdated,
                messages);
        when(storageMock.get(id)).thenReturn(persistedConversationDTO);

        Conversation conversation = conversationManager.getConversation(id);

        assertNotNull(conversation);
        assertEquals(id, conversation.getId());
        assertEquals(created, conversation.getCreated());
        assertEquals(lastUpdated, conversation.getLastUpdated());
        assertEquals(1, conversation.getMessages().size());
        assertEquals("Hello", conversation.getMessages().getFirst().content());

        // Verify it was put into active conversations map by checking that subsequent call returns the same instance
        assertSame(conversation, conversationManager.getConversation(id));
    }

    @Test
    public void removeConversationRemovesFromStorage() {
        String id = "to-remove";
        conversationManager.removeConversation(id);

        verify(storageMock).remove(id);
        verify(eventPublisherMock).post(any(ConversationRemovedEvent.class));
    }

    @Test
    public void removeConversationEmitsEvent() {
        String id = "to-remove";
        conversationManager.removeConversation(id);

        verify(eventPublisherMock).post(any(ConversationRemovedEvent.class));
    }

    @Test
    public void getConversationsReturnsAllFromStorage() {
        Instant created = Instant.now().minus(5, ChronoUnit.MINUTES);
        Instant lastUpdated = Instant.now();
        when(storageMock.getKeys()).thenReturn(Set.of("conv1", "conv2"));
        when(storageMock.get("conv1"))
                .thenReturn(new PersistedConversationDTO("conv1", created, lastUpdated, new ArrayList<>()));
        when(storageMock.get("conv2"))
                .thenReturn(new PersistedConversationDTO("conv2", created, lastUpdated, new ArrayList<>()));

        Collection<Conversation> conversations = conversationManager.getConversations();

        assertEquals(2, conversations.size());
    }

    @Test
    public void addMessageToAConversationEmitsEvent() throws ConversationException {
        String id = "event-test";
        Conversation conversation = conversationManager.getConversation(id);
        clearInvocations(eventPublisherMock); // clear events from creating conversation

        conversation.addMessage(ConversationRole.USER, "Hello");

        verify(eventPublisherMock).post(any(ConversationMessageAddedEvent.class));
    }

    @Test
    public void addMessageToAConversationPersistsToStorage() throws ConversationException {
        String id = "storage-test";
        Conversation conversation = conversationManager.getConversation(id);

        conversation.addMessage(ConversationRole.USER, "Hello");

        verify(storageMock).put(eq(id), any(PersistedConversationDTO.class));
    }

    @Test
    void addMessageToAConversationUpdatesLastUpdated() throws ConversationException {
        String id = "last-updated-test";
        Conversation conversation = conversationManager.getConversation(id);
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
        Conversation conversation = conversationManager.getConversation(id);

        conversation.addMessage(ConversationRole.USER, "Hello");

        verify(storageMock, never()).put(eq(id), any(PersistedConversationDTO.class));
    }

    @Test
    public void removeMessagesFromAConversationEmitsEvent() throws ConversationException {
        String id = "event-test";
        Conversation conversation = conversationManager.getConversation(id);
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
        Conversation conversation = conversationManager.getConversation(id);
        conversation.addMessage(ConversationRole.USER, "1");
        conversation.addMessage(ConversationRole.USER, "2");
        clearInvocations(storageMock, storageServiceMock); // clear stores from setting up conversation

        conversation.removeSinceMessage(1);
        verify(storageMock).put(eq(id), any(PersistedConversationDTO.class));
        clearInvocations(storageMock, storageServiceMock);

        conversation.removeSinceMessage(0);
        verify(storageMock).remove(eq(id));
    }

    @Test
    public void removeMessagesFromAConversationWithBlankIdDoesNotPersistToStorage() throws ConversationException {
        String id = "";
        Conversation conversation = conversationManager.getConversation(id);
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
        return new PersistedConversationDTO(id, lastUpdated, lastUpdated,
                new ArrayList<>(List.of(new PersistedMessageDTO(0, ConversationRole.USER, "Hello"))));
    }

    private ConversationManagerImpl createManager(int conversationLimit) {
        return new ConversationManagerImpl(storageServiceMock, eventPublisherMock,
                Map.of(VoiceConfigurationConstants.CONFIG_CONVERSATION_LIMIT, conversationLimit), clock);
    }

    private Conversation createConversationWithMessage(ConversationManagerImpl manager, String id)
            throws ConversationException {
        Conversation conversation = manager.getConversation(id);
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

        assertEquals(Set.of("c2", "c3", "c4"), stored.keySet());
        assertNull(manager.getConversation("c1", false));
        assertEquals(Set.of("c2", "c3", "c4"),
                Set.copyOf(manager.getConversations().stream().map(Conversation::getId).toList()));
        verify(eventPublisherMock)
                .post(argThat(event -> event instanceof ConversationRemovedEvent && event.getTopic().contains("/c1/")));

        createConversationWithMessage(manager, "c5");

        assertEquals(Set.of("c2", "c4", "c5"), stored.keySet());
    }

    @Test
    public void creatingConversationWithinLimitDoesNotRemoveConversations() throws ConversationException {
        Map<String, PersistedConversationDTO> stored = useMapBackedStorage();
        ConversationManagerImpl manager = createManager(3);
        createConversationWithMessage(manager, "c1");
        createConversationWithMessage(manager, "c2");
        createConversationWithMessage(manager, "c3");

        assertEquals(Set.of("c1", "c2", "c3"), stored.keySet());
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

        assertEquals(Set.of("stored3", "stored4"), stored.keySet());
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

        assertEquals(Set.of("c3", "c4"), stored.keySet());
        assertEquals(2, manager.getConversations().size());

        manager.modified(Map.of(VoiceConfigurationConstants.CONFIG_CONVERSATION_LIMIT, 3));
        createConversationWithMessage(manager, "c5");
        assertEquals(Set.of("c3", "c4", "c5"), stored.keySet());
    }

    @Test
    public void conversationsWithBlankIdDoNotCountTowardsLimit() throws ConversationException {
        Map<String, PersistedConversationDTO> stored = useMapBackedStorage();
        ConversationManagerImpl manager = createManager(1);
        createConversationWithMessage(manager, "c1");

        Conversation unpersisted = createConversationWithMessage(manager, "");
        createConversationWithMessage(manager, " ");

        assertEquals(Set.of("c1"), stored.keySet());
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
        return new PersistedConversationDTO(id, now, now, new ArrayList<>(List.of(messages)));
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

        assertEquals(Set.of("atLimit", "longAnswer"), stored.keySet());
        assertNull(manager.getConversation("tooLong", false));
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

        new ConversationManagerImpl(storageServiceMock, eventPublisherMock,
                Map.of(VoiceConfigurationConstants.CONFIG_MAX_USER_TEXT_LENGTH, 2000), clock);

        assertEquals(Set.of("short"), stored.keySet());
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
        Thread remover = startThread(() -> manager.removeConversation("c1"));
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
        manager.removeConversation("c1");
        releasePost.countDown();
        joinThreads(adder);

        assertConversationRemoved(manager, stored, conversation, "c1");
    }

    private void assertConversationRemoved(ConversationManagerImpl manager,
            Map<String, PersistedConversationDTO> stored, Conversation conversation, String id)
            throws ConversationException {
        assertFalse(stored.containsKey(id));
        assertNull(manager.getConversation(id, false));
        assertTrue(manager.getConversations().isEmpty());

        // the removed instance is no longer tracked, so further messages are not persisted
        conversation.addMessage(ConversationRole.USER, "after removal");
        assertFalse(stored.containsKey(id));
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
