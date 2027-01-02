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
package org.openhab.core.io.rest.voice.internal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openhab.core.assistant.conversation.Conversation;
import org.openhab.core.assistant.conversation.ConversationException;
import org.openhab.core.assistant.conversation.ConversationManager;
import org.openhab.core.assistant.conversation.ConversationOwner;
import org.openhab.core.assistant.conversation.ConversationRole;
import org.openhab.core.assistant.interpreter.HumanLanguageInterpreter;
import org.openhab.core.assistant.interpreter.InterpretationArguments;
import org.openhab.core.assistant.interpreter.InterpretationException;
import org.openhab.core.assistant.tool.LLMTool;
import org.openhab.core.assistant.tool.LLMToolRegistry;
import org.openhab.core.audio.AudioManager;
import org.openhab.core.auth.GenericUser;
import org.openhab.core.auth.Role;
import org.openhab.core.io.rest.LocaleService;
import org.openhab.core.voice.VoiceManager;

import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;

/**
 * Test class for {@link VoiceResource}.
 *
 * @author Florian Hotze - Initial contribution
 * @author Dan Cunningham - Conversations of their owner
 */
@NonNullByDefault
public class VoiceResourceTest {
    private static final ConversationOwner ALICE = ConversationOwner.user("alice");
    private static final ConversationOwner BOB = ConversationOwner.user("bob");
    private static final ConversationOwner ANONYMOUS = ConversationOwner.ANONYMOUS;

    private LocaleService localeService = mock(LocaleService.class);
    private AudioManager audioManager = mock(AudioManager.class);
    private VoiceManager voiceManager = mock(VoiceManager.class);
    private ConversationManager conversationManager = mock(ConversationManager.class);
    private LLMToolRegistry llmToolRegistry = mock(LLMToolRegistry.class);

    private VoiceResource voiceResource = new VoiceResource(localeService, audioManager, voiceManager,
            conversationManager, llmToolRegistry);

    private final SecurityContext alice = securityContext("alice", false);
    private final SecurityContext bob = securityContext("bob", false);
    private final SecurityContext admin = securityContext("admin", true);
    private final SecurityContext anonymous = securityContext(null, false);

    // keyed by the text form of the owner and the id, as the manager keys conversations by both
    private final Map<String, Conversation> conversations = new ConcurrentHashMap<>();

    @BeforeEach
    public void setUp() throws ConversationException {
        when(conversationManager.getConversation(anyString(), any(), eq(false)))
                .thenAnswer(invocation -> conversations.get(key(invocation.getArgument(1), invocation.getArgument(0))));
        when(conversationManager.removeConversation(anyString(), any())).thenAnswer(
                invocation -> conversations.remove(key(invocation.getArgument(1), invocation.getArgument(0))) != null);
        when(conversationManager.getConversations()).thenAnswer(invocation -> conversations.values());
    }

    @SuppressWarnings("unchecked")
    @Test
    public void testListConversations() {
        Conversation conversation1 = mock(Conversation.class);
        when(conversation1.getId()).thenReturn("conv-1");
        when(conversation1.getOwner()).thenReturn(ANONYMOUS);
        when(conversation1.getCreated()).thenReturn(Instant.ofEpochMilli(1000));
        when(conversation1.getLastUpdated()).thenReturn(Instant.ofEpochMilli(2000));

        Conversation conversation2 = mock(Conversation.class);
        when(conversation2.getId()).thenReturn("conv-2");
        when(conversation2.getOwner()).thenReturn(ANONYMOUS);
        when(conversation2.getCreated()).thenReturn(Instant.ofEpochMilli(3000));
        when(conversation2.getLastUpdated()).thenReturn(Instant.ofEpochMilli(4000));

        when(conversationManager.getConversations()).thenReturn(List.of(conversation1, conversation2));

        Response response = voiceResource.listConversations(anonymous);
        assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());

        List<ConversationInfoDTO> entity = (List<ConversationInfoDTO>) response.getEntity();
        assertNotNull(entity);
        assertEquals(2, entity.size());

        ConversationInfoDTO dto1 = entity.get(0);
        assertEquals("conv-1", dto1.id());
        assertEquals("anonymous", dto1.owner());
        assertEquals(Instant.ofEpochMilli(1000), dto1.created());
        assertEquals(Instant.ofEpochMilli(2000), dto1.lastUpdated());

        ConversationInfoDTO dto2 = entity.get(1);
        assertEquals("conv-2", dto2.id());
        assertEquals(Instant.ofEpochMilli(3000), dto2.created());
        assertEquals(Instant.ofEpochMilli(4000), dto2.lastUpdated());
    }

    @SuppressWarnings("unchecked")
    @Test
    public void testGetLLMTools() {
        LLMTool tool1 = mock(LLMTool.class);
        when(tool1.getUID()).thenReturn("tool-1");
        when(tool1.getLabel(any())).thenReturn("Tool 1");
        when(tool1.getDescription(any())).thenReturn("Description of tool 1");

        LLMTool tool2 = mock(LLMTool.class);
        when(tool2.getUID()).thenReturn("tool-2");
        when(tool2.getLabel(any())).thenReturn("Tool 2");
        when(tool2.getDescription(any())).thenReturn("Description of tool 2");

        when(llmToolRegistry.getAll()).thenReturn(List.of(tool1, tool2));

        Response response = voiceResource.getLLMTools(null);
        assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());

        List<LLMToolDTO> entity = (List<LLMToolDTO>) response.getEntity();
        assertNotNull(entity);
        assertEquals(2, entity.size());

        LLMToolDTO dto1 = entity.get(0);
        assertEquals("tool-1", dto1.id());
        assertEquals("Tool 1", dto1.label());
        assertEquals("Description of tool 1", dto1.description());

        LLMToolDTO dto2 = entity.get(1);
        assertEquals("tool-2", dto2.id());
        assertEquals("Tool 2", dto2.label());
        assertEquals("Description of tool 2", dto2.description());
    }

    @Test
    public void testInterpretJsonNullOrBlankTextReturnsBadRequest() {
        Response nullResponse = voiceResource.interpret(anonymous, null, null);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), nullResponse.getStatus());

        InterpretationRequestDTO blankRequest = new InterpretationRequestDTO("   ", null, null, null, null, null);
        Response blankResponse = voiceResource.interpret(anonymous, null, blankRequest);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), blankResponse.getStatus());
    }

    @Test
    public void testInterpretJsonDefaultInterpreterAndTools() throws InterpretationException {
        HumanLanguageInterpreter hli = mock(HumanLanguageInterpreter.class);
        when(voiceManager.getDefaultHLIs()).thenReturn(List.of(hli));
        when(localeService.getLocale(null)).thenReturn(Locale.ENGLISH);
        when(voiceManager.interpret("Turn on the kitchen lights",
                new InterpretationArguments("", "", "*", null, Locale.ENGLISH, ANONYMOUS))).thenReturn("Done");

        InterpretationRequestDTO request = new InterpretationRequestDTO("Turn on the kitchen lights", null, null, null,
                null, null);
        Response response = voiceResource.interpret(anonymous, null, request);
        assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
        assertEquals("Done", response.getEntity());

        request = new InterpretationRequestDTO("Turn on the kitchen lights", List.of(), null, null, List.of(), null);
        response = voiceResource.interpret(anonymous, null, request);
        assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
        assertEquals("Done", response.getEntity());
    }

    @Test
    public void testInterpretJsonDefaultInterpreterNotFound() {
        when(voiceManager.getDefaultHLIs()).thenReturn(List.of());

        InterpretationRequestDTO request = new InterpretationRequestDTO("Turn on the kitchen lights", null, null, null,
                null, null);
        Response response = voiceResource.interpret(anonymous, null, request);
        assertEquals(Response.Status.NOT_FOUND.getStatusCode(), response.getStatus());
    }

    @Test
    public void testInterpretJsonWithAllParameters() throws InterpretationException {
        HumanLanguageInterpreter hli = mock(HumanLanguageInterpreter.class);
        when(voiceManager.getHLIsByIds(List.of("standard", "gemini"))).thenReturn(List.of(hli));
        when(localeService.getLocale("en")).thenReturn(Locale.ENGLISH);
        when(voiceManager.interpret("Turn on the kitchen lights", new InterpretationArguments("standard,gemini",
                "conv-1", "tool1,tool2", "Kitchen", Locale.ENGLISH, ANONYMOUS))).thenReturn("Lights turned on");

        InterpretationRequestDTO request = new InterpretationRequestDTO("Turn on the kitchen lights",
                List.of("standard", "gemini"), "conv-1", null, List.of("tool1", "tool2"), "Kitchen");

        Response response = voiceResource.interpret(anonymous, "en", request);
        assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
        assertEquals("Lights turned on", response.getEntity());
    }

    @Test
    public void testInterpretTextInterpretationExceptionReturnsBadRequest() throws InterpretationException {
        HumanLanguageInterpreter hli = mock(HumanLanguageInterpreter.class);
        when(voiceManager.getHLIsByIds("hli1")).thenReturn(List.of(hli));
        when(voiceManager.getDefaultHLIs()).thenReturn(List.of(hli));
        when(localeService.getLocale(null)).thenReturn(Locale.ENGLISH);
        when(voiceManager.interpret(eq("Too long"), any(InterpretationArguments.class)))
                .thenThrow(new InterpretationException("Text exceeds the maximum length"));

        Response response = voiceResource.interpret(anonymous, null, "conv-1", null, null, null, "Too long", "hli1");
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());

        response = voiceResource.interpret(anonymous, null, "conv-1", null, null, null, "Too long");
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
    }

    @Test
    public void testInterpretJsonSpecifiedInterpretersNotFound() {
        when(voiceManager.getHLIsByIds(List.of("unknown"))).thenReturn(List.of());

        InterpretationRequestDTO request = new InterpretationRequestDTO("Turn on the kitchen lights",
                List.of("unknown"), null, null, null, null);

        Response response = voiceResource.interpret(anonymous, null, request);
        assertEquals(Response.Status.NOT_FOUND.getStatusCode(), response.getStatus());
    }

    @Test
    public void testInterpretJsonInterpretationExceptionReturnsBadRequest() throws InterpretationException {
        HumanLanguageInterpreter hli = mock(HumanLanguageInterpreter.class);
        when(voiceManager.getDefaultHLIs()).thenReturn(List.of(hli));
        when(localeService.getLocale(null)).thenReturn(Locale.ENGLISH);
        when(voiceManager.interpret(eq("Invalid"), any(InterpretationArguments.class)))
                .thenThrow(new InterpretationException("Cannot interpret"));

        InterpretationRequestDTO request = new InterpretationRequestDTO("Invalid", null, null, null, null, null);

        Response response = voiceResource.interpret(anonymous, null, request);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
    }

    @ParameterizedTest
    @ValueSource(strings = { "", " ", "conv-1", "Conv_2", "ui-12-34" })
    public void testInterpretAcceptsValidConversationIds(String conversationId) throws InterpretationException {
        mockInterpreters();

        assertEquals(Response.Status.OK.getStatusCode(), voiceResource
                .interpret(anonymous, null, conversationId, null, null, null, "hello", "system").getStatus());
        assertEquals(Response.Status.OK.getStatusCode(),
                voiceResource.interpret(anonymous, null, conversationId, null, null, null, "hello").getStatus());
        assertEquals(Response.Status.OK.getStatusCode(),
                voiceResource
                        .interpret(anonymous, null,
                                new InterpretationRequestDTO("hello", null, conversationId, null, null, null))
                        .getStatus());

        verify(voiceManager).interpret("hello",
                new InterpretationArguments("system", conversationId, "*", null, null, ANONYMOUS));
        verify(voiceManager, times(2)).interpret("hello",
                new InterpretationArguments("", conversationId, "*", null, null, ANONYMOUS));
    }

    @Test
    public void testInterpretReturnsBadRequestForInvalidConversationId() throws InterpretationException {
        mockInterpreters();
        String message = "Invalid conversation id 'kitchen.panel': must match "
                + ConversationManager.CONVERSATION_ID_REGEX;
        when(voiceManager.interpret(eq("hello"), any(InterpretationArguments.class)))
                .thenThrow(new InterpretationException(message));

        for (Response response : List.of(
                voiceResource.interpret(anonymous, null, "kitchen.panel", null, null, null, "hello", "system"),
                voiceResource.interpret(anonymous, null, "kitchen.panel", null, null, null, "hello"),
                voiceResource.interpret(anonymous, null,
                        new InterpretationRequestDTO("hello", null, "kitchen.panel", null, null, null)))) {
            assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
            assertTrue(String.valueOf(response.getEntity()).contains(message));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "conv-1", "Conv_2", "_conv", "kitchen.panel", "kitchen panel", "köche", "1conv", "-conv",
            "none:chat" })
    public void testConversationPathsAcceptExactlyTheValidConversationIds(String conversationId)
            throws NoSuchMethodException {
        boolean valid = Pattern.matches(ConversationManager.CONVERSATION_ID_REGEX, conversationId);
        for (var method : conversationMethods()) {
            String path = Objects.requireNonNull(method.getAnnotation(Path.class)).value();
            String pathRegex = path.substring(path.indexOf("{id: ") + 5, path.lastIndexOf('}'));
            assertEquals(valid, Pattern.matches(pathRegex, conversationId), path);
        }
    }

    @Test
    public void testConversationPathsLimitConversationIdLength() throws NoSuchMethodException {
        for (var method : conversationMethods()) {
            String path = Objects.requireNonNull(method.getAnnotation(Path.class)).value();
            String pathRegex = path.substring(path.indexOf("{id: ") + 5, path.lastIndexOf('}'));
            assertTrue(Pattern.matches(pathRegex, "a".repeat(128)), path);
            assertFalse(Pattern.matches(pathRegex, "a".repeat(129)), path);
        }
    }

    @Test
    public void testInterpretReturnsBadRequestForTooLongConversationId() throws InterpretationException {
        mockInterpreters();
        String conversationId = "a".repeat(129);
        String message = "Invalid conversation id: must not be longer than 128 characters";
        when(voiceManager.interpret(eq("hello"), any(InterpretationArguments.class)))
                .thenThrow(new InterpretationException(message));

        for (Response response : List.of(
                voiceResource.interpret(anonymous, null, conversationId, null, null, null, "hello", "system"),
                voiceResource.interpret(anonymous, null, conversationId, null, null, null, "hello"),
                voiceResource.interpret(anonymous, null,
                        new InterpretationRequestDTO("hello", null, conversationId, null, null, null)))) {
            assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
            assertTrue(String.valueOf(response.getEntity()).contains(message));
        }
        verify(voiceManager).interpret("hello",
                new InterpretationArguments("system", conversationId, "*", null, null, ANONYMOUS));
        verify(voiceManager, times(2)).interpret("hello",
                new InterpretationArguments("", conversationId, "*", null, null, ANONYMOUS));
    }

    @Test
    public void listShowsOwnConversationsAndThoseOfClientsWithoutCredentials() throws ConversationException {
        addConversationsOfEveryOwner("chat");
        addConversation("other", ALICE);

        assertEquals(List.of("chat anonymous", "chat user:alice", "other user:alice"), listed(alice));
        assertEquals(List.of("chat anonymous", "chat user:bob"), listed(bob));
        assertEquals(List.of("chat anonymous"), listed(anonymous));
        assertEquals(List.of("chat anonymous", "chat none", "chat user:alice", "chat user:bob", "other user:alice"),
                listed(admin));
    }

    @Test
    public void getUsesConversationOfCallerByDefault() throws ConversationException {
        addConversationsOfEveryOwner("chat");

        assertEquals("secret of user:alice", firstMessage(voiceResource.getConversation(alice, "chat", null)));
        assertEquals("secret of user:bob", firstMessage(voiceResource.getConversation(bob, "chat", null)));
        assertEquals("secret of anonymous", firstMessage(voiceResource.getConversation(anonymous, "chat", null)));
        // administrators have their own conversations too
        assertEquals(404, voiceResource.getConversation(admin, "chat", null).getStatus());
        assertEquals("user:alice",
                ((ConversationDTO) voiceResource.getConversation(alice, "chat", null).getEntity()).owner());
    }

    @Test
    public void everyCallerMayChooseConversationsOfClientsWithoutCredentialsAndItself() throws ConversationException {
        addConversationsOfEveryOwner("chat");

        for (SecurityContext caller : List.of(alice, bob, anonymous, admin)) {
            assertEquals("secret of anonymous",
                    firstMessage(voiceResource.getConversation(caller, "chat", "anonymous")));
        }
        assertEquals("secret of user:alice", firstMessage(voiceResource.getConversation(alice, "chat", "user:alice")));
    }

    @Test
    public void onlyAdministratorsMayChooseOtherUsersAndNoOwner() throws ConversationException {
        addConversationsOfEveryOwner("chat");

        assertEquals("secret of user:bob", firstMessage(voiceResource.getConversation(admin, "chat", "user:bob")));
        assertEquals("secret of none", firstMessage(voiceResource.getConversation(admin, "chat", "none")));

        Response missing = voiceResource.getConversation(alice, "missing", null);
        assertEquals(404, missing.getStatus());
        for (Response response : List.of(voiceResource.getConversation(alice, "chat", "user:bob"),
                voiceResource.getConversation(alice, "chat", "none"),
                voiceResource.getConversation(anonymous, "chat", "user:alice"),
                voiceResource.getConversation(anonymous, "chat", "none"))) {
            // the same answer as for a missing conversation
            assertEquals(404, response.getStatus());
            assertEquals(missing.getEntity(), response.getEntity());
        }
    }

    @Test
    public void invalidOwnerIsBadRequest() throws Exception {
        addConversationsOfEveryOwner("chat");
        mockInterpreters();

        for (String owner : List.of("", "alice", "Anonymous", "user")) {
            assertEquals(400, voiceResource.getConversation(admin, "chat", owner).getStatus(), owner);
            assertEquals(400, voiceResource.deleteConversation(admin, "chat", null, owner).getStatus(), owner);
            assertInterpretStatus(400, alice, "chat", owner);
        }
        assertEquals(4, conversations.size());
        verify(voiceManager, never()).interpret(anyString(), any(InterpretationArguments.class));
    }

    @Test
    public void deleteRemovesOnlyConversationOfChosenOwner() throws ConversationException {
        addConversationsOfEveryOwner("chat");

        assertEquals(200, voiceResource.deleteConversation(alice, "chat", null, null).getStatus());
        verify(conversationManager).removeConversation("chat", ALICE);
        assertNull(conversations.get(key(ALICE, "chat")));
        assertEquals(3, conversations.size());

        assertEquals(200, voiceResource.deleteConversation(bob, "chat", null, "anonymous").getStatus());
        assertNull(conversations.get(key(ANONYMOUS, "chat")));
        assertNotNull(conversations.get(key(BOB, "chat")));

        assertEquals(200, voiceResource.deleteConversation(admin, "chat", null, "none").getStatus());
        assertEquals(List.of("chat user:bob"), listed(admin));
    }

    @Test
    public void deleteOfConversationThatCallerMayNotSeeIsNotFound() throws ConversationException {
        addConversationsOfEveryOwner("chat");

        Response missing = voiceResource.deleteConversation(alice, "missing", null, null);
        assertEquals(404, missing.getStatus());
        for (Response response : List.of(voiceResource.deleteConversation(alice, "chat", null, "user:bob"),
                voiceResource.deleteConversation(alice, "chat", null, "none"),
                voiceResource.deleteConversation(anonymous, "chat", null, "user:alice"),
                voiceResource.deleteConversation(anonymous, "chat", 0, "user:alice"))) {
            assertEquals(404, response.getStatus());
            assertEquals(missing.getEntity(), response.getEntity());
        }
        assertEquals(4, conversations.size());
        assertEquals(1, conversation(ALICE, "chat").getMessages().size());
    }

    @Test
    public void deleteOfMessagesRemovesThemOnlyFromConversationOfChosenOwner() throws ConversationException {
        addConversationsOfEveryOwner("chat");

        assertEquals(200, voiceResource.deleteConversation(alice, "chat", 0, "anonymous").getStatus());

        assertTrue(conversation(ANONYMOUS, "chat").getMessages().isEmpty());
        assertEquals(1, conversation(ALICE, "chat").getMessages().size());
        assertEquals(404, voiceResource.deleteConversation(alice, "chat", 5, null).getStatus());
    }

    @Test
    public void adminDeletesConversationOfAnyOwner() throws ConversationException {
        addConversationsOfEveryOwner("chat");

        assertEquals(200, voiceResource.deleteConversation(admin, "chat", null, "user:alice").getStatus());
        assertEquals(404, voiceResource.deleteConversation(admin, "chat", null, "user:alice").getStatus());
        assertEquals(404, voiceResource.deleteConversation(admin, "chat", null, null).getStatus());

        assertEquals(List.of("chat anonymous", "chat none", "chat user:bob"), listed(admin));
    }

    @Test
    public void interpretUsesConversationOfCallerByDefault() throws InterpretationException {
        mockInterpreters();

        for (SecurityContext caller : List.of(alice, anonymous, admin)) {
            assertInterpretStatus(200, caller, "chat", null);
        }

        for (ConversationOwner owner : List.of(ALICE, ANONYMOUS, ConversationOwner.user("admin"))) {
            assertEquals(List.of("Hello", "Hello", "Hello"), contents(conversation(owner, "chat")));
        }
        assertNull(conversations.get(key(null, "chat")));
    }

    @Test
    public void signedInUserContinuesConversationOfClientsWithoutCredentialsWhenChoosingIt()
            throws InterpretationException {
        mockInterpreters();
        assertInterpretStatus(200, anonymous, "ui-1-2", null);

        assertInterpretStatus(200, alice, "ui-1-2", "anonymous");

        assertEquals(6, conversation(ANONYMOUS, "ui-1-2").getMessages().size());
        assertNull(conversations.get(key(ALICE, "ui-1-2")));
    }

    @Test
    public void messagesSentBeforeAndAfterSigningInGoToTwoConversations() throws InterpretationException {
        mockInterpreters();

        voiceResource.interpret(anonymous, null, "ui-1-2", null, null, null, "first");
        voiceResource.interpret(alice, null, "ui-1-2", null, null, null, "second");
        voiceResource.interpret(alice, null, "ui-1-2", null, null, null, "third");

        assertEquals(List.of("first"), contents(conversation(ANONYMOUS, "ui-1-2")));
        assertEquals(List.of("second", "third"), contents(conversation(ALICE, "ui-1-2")));
    }

    @Test
    public void interpretWithOwnerThatCallerMayNotUseIsNotFound() throws Exception {
        addConversationsOfEveryOwner("chat");
        mockInterpreters();

        assertInterpretStatus(404, alice, "chat", "user:bob");
        assertInterpretStatus(404, alice, "chat", "none");
        assertInterpretStatus(404, anonymous, "chat", "user:alice");
        assertInterpretStatus(404, anonymous, "chat", "none");
        assertInterpretStatus(404, anonymous, "", "none");

        verify(voiceManager, never()).interpret(anyString(), any(InterpretationArguments.class));
        for (Conversation conversation : conversations.values()) {
            assertEquals(1, conversation.getMessages().size());
        }
    }

    @Test
    public void requestThatLostItsTokenIsRefusedForTheUserItNames() throws Exception {
        addConversationsOfEveryOwner("chat");
        mockInterpreters();

        // a client that names the signed-in user is refused when a request goes out without credentials
        assertInterpretStatus(404, anonymous, "chat", "user:alice");
        assertInterpretStatus(404, anonymous, "new-chat", "user:alice");
        assertEquals(404, voiceResource.getConversation(anonymous, "chat", "user:alice").getStatus());
        assertEquals(404, voiceResource.deleteConversation(anonymous, "chat", null, "user:alice").getStatus());
        assertEquals(404, voiceResource.deleteConversation(anonymous, "chat", 0, "user:alice").getStatus());

        verify(voiceManager, never()).interpret(anyString(), any(InterpretationArguments.class));
        verify(conversationManager, never()).getConversation(anyString(), any(), anyBoolean());
        verify(conversationManager, never()).removeConversation(anyString(), any());
        assertEquals(4, conversations.size());
        for (Conversation conversation : conversations.values()) {
            assertEquals(1, conversation.getMessages().size());
        }

        // with credentials, the same requests use the user's own conversation
        assertInterpretStatus(200, alice, "chat", "user:alice");
        assertEquals(4, conversation(ALICE, "chat").getMessages().size());
        assertEquals(1, conversation(ANONYMOUS, "chat").getMessages().size());
        assertEquals("secret of user:alice", firstMessage(voiceResource.getConversation(alice, "chat", "user:alice")));
        assertEquals(200, voiceResource.deleteConversation(alice, "chat", null, "user:alice").getStatus());
        assertNull(conversations.get(key(ALICE, "chat")));
    }

    @Test
    public void adminInterpretsWithAnyOwner() throws ConversationException, InterpretationException {
        addConversationsOfEveryOwner("chat");
        mockInterpreters();

        assertInterpretStatus(200, admin, "chat", "user:bob");
        assertInterpretStatus(200, admin, "chat", "none");

        assertEquals(4, conversation(BOB, "chat").getMessages().size());
        assertEquals(4, conversation(null, "chat").getMessages().size());
        assertEquals(1, conversation(ALICE, "chat").getMessages().size());
    }

    @Test
    public void jsonInterpretationTakesOwnerFromBody() throws InterpretationException {
        mockInterpreters();

        assertEquals(200,
                voiceResource
                        .interpret(alice, null,
                                new InterpretationRequestDTO("Hello", null, "chat", "anonymous", null, null))
                        .getStatus());

        verify(voiceManager).interpret("Hello", new InterpretationArguments("", "chat", "*", null, null, ANONYMOUS));
        assertNull(conversations.get(key(ALICE, "chat")));
    }

    /**
     * Interprets with each of the three endpoints, and checks the status of each.
     */
    private void assertInterpretStatus(int status, SecurityContext caller, String conversationId,
            @Nullable String owner) {
        assertEquals(status,
                voiceResource.interpret(caller, null, conversationId, owner, null, null, "Hello", "hli").getStatus());
        assertEquals(status,
                voiceResource.interpret(caller, null, conversationId, owner, null, null, "Hello").getStatus());
        assertEquals(status,
                voiceResource
                        .interpret(caller, null,
                                new InterpretationRequestDTO("Hello", null, conversationId, owner, null, null))
                        .getStatus());
    }

    /**
     * Interprets like the voice manager: a named conversation is created for the owner of the request, which keeps a
     * conversation with that id apart from those of other owners.
     */
    private void mockInterpreters() throws InterpretationException {
        HumanLanguageInterpreter hli = mock(HumanLanguageInterpreter.class);
        when(voiceManager.getHLIsByIds("system")).thenReturn(List.of(hli));
        when(voiceManager.getHLIsByIds("hli")).thenReturn(List.of(hli));
        when(voiceManager.getHLIsByIds(List.of("hli"))).thenReturn(List.of(hli));
        when(voiceManager.getDefaultHLIs()).thenReturn(List.of(hli));
        when(voiceManager.interpret(anyString(), any(InterpretationArguments.class))).thenAnswer(invocation -> {
            InterpretationArguments args = invocation.getArgument(1);
            String id = args.conversationId();
            if (!id.isBlank()) {
                Conversation conversation = Objects.requireNonNull(conversations.computeIfAbsent(key(args.owner(), id),
                        key -> new Conversation(id, args.owner(), Clock.systemUTC())));
                conversation.addMessage(ConversationRole.USER, invocation.getArgument(0));
            }
            return "hi";
        });
    }

    private void addConversationsOfEveryOwner(String id) throws ConversationException {
        for (ConversationOwner owner : new @Nullable ConversationOwner[] { ALICE, BOB, ANONYMOUS, null }) {
            addConversation(id, owner);
        }
    }

    private void addConversation(String id, @Nullable ConversationOwner owner) throws ConversationException {
        Conversation conversation = new Conversation(id, owner, Clock.systemUTC());
        conversation.addMessage(ConversationRole.USER, "secret of " + ConversationOwner.format(owner));
        conversations.put(key(owner, id), conversation);
    }

    private Conversation conversation(@Nullable ConversationOwner owner, String id) {
        return Objects.requireNonNull(conversations.get(key(owner, id)));
    }

    private static String key(@Nullable ConversationOwner owner, String id) {
        return ConversationOwner.format(owner) + "/" + id;
    }

    private static List<String> contents(Conversation conversation) {
        return conversation.getMessages().stream().map(Conversation.Message::content).toList();
    }

    private static String firstMessage(Response response) {
        assertEquals(200, response.getStatus());
        return ((ConversationDTO) response.getEntity()).messages().getFirst().content();
    }

    @SuppressWarnings("unchecked")
    private List<String> listed(SecurityContext caller) {
        Response response = voiceResource.listConversations(caller);
        assertEquals(200, response.getStatus());
        return ((List<ConversationInfoDTO>) response.getEntity()).stream().map(dto -> dto.id() + " " + dto.owner())
                .toList();
    }

    private static List<java.lang.reflect.Method> conversationMethods() throws NoSuchMethodException {
        return List.of(
                VoiceResource.class.getMethod("getConversation", SecurityContext.class, String.class, String.class),
                VoiceResource.class.getMethod("deleteConversation", SecurityContext.class, String.class, Integer.class,
                        String.class));
    }

    private static SecurityContext securityContext(@Nullable String userName, boolean admin) {
        SecurityContext securityContext = mock(SecurityContext.class);
        when(securityContext.getUserPrincipal()).thenReturn(userName != null ? new GenericUser(userName) : null);
        when(securityContext.isUserInRole(Role.ADMIN)).thenReturn(admin);
        return securityContext;
    }
}
