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

import java.security.Principal;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.audio.AudioManager;
import org.openhab.core.audio.AudioSink;
import org.openhab.core.audio.AudioSource;
import org.openhab.core.auth.Role;
import org.openhab.core.io.rest.JSONResponse;
import org.openhab.core.io.rest.LocaleService;
import org.openhab.core.io.rest.RESTConstants;
import org.openhab.core.io.rest.RESTResource;
import org.openhab.core.library.types.PercentType;
import org.openhab.core.voice.VoiceManager;
import org.openhab.core.voice.dialog.trigger.ks.KSService;
import org.openhab.core.voice.stt.STTService;
import org.openhab.core.assistant.interpreter.HumanLanguageInterpreter;
import org.openhab.core.assistant.interpreter.InterpretationArguments;
import org.openhab.core.assistant.interpreter.InterpretationException;
import org.openhab.core.assistant.conversation.Conversation;
import org.openhab.core.assistant.conversation.ConversationManager;
import org.openhab.core.assistant.conversation.ConversationOwner;
import org.openhab.core.assistant.tool.LLMTool;
import org.openhab.core.assistant.tool.LLMToolRegistry;
import org.openhab.core.voice.tts.TTSService;
import org.openhab.core.voice.tts.Voice;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.jakartars.whiteboard.JakartarsWhiteboardConstants;
import org.osgi.service.jakartars.whiteboard.propertytypes.JSONRequired;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsApplicationSelect;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsName;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsResource;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.core.SecurityContext;

/**
 * This class acts as a REST resource for voice features.
 *
 * @author Kai Kreuzer - Initial contribution
 * @author Laurent Garnier - add TTS feature to the REST API
 * @author Markus Rathgeb - Migrated to JAX-RS Whiteboard Specification
 * @author Wouter Born - Migrated to OpenAPI annotations
 * @author Dan Cunningham - Conversations of their owner
 */
@Component
@JakartarsResource
@JakartarsName(VoiceResource.PATH_VOICE)
@JakartarsApplicationSelect("(" + JakartarsWhiteboardConstants.JAKARTA_RS_NAME + "=" + RESTConstants.JAX_RS_NAME + ")")
@JSONRequired
@Path(VoiceResource.PATH_VOICE)
@RolesAllowed({ Role.USER, Role.ADMIN })
@Tag(name = VoiceResource.PATH_VOICE)
@NonNullByDefault
public class VoiceResource implements RESTResource {

    /** The URI path to this resource */
    public static final String PATH_VOICE = "voice";

    static final String OWNER_VALUES_DESCRIPTION = "Owner of the conversation: 'anonymous' for clients without credentials, 'user:' followed by a user name, or 'none' for rules, the console and dialogs";

    static final String OWNER_DESCRIPTION = OWNER_VALUES_DESCRIPTION + ". "
            + "Defaults to the caller: the signed-in user, or 'anonymous' for clients without credentials. "
            + "Every caller may choose 'anonymous' and its own user; only administrators may choose other users and 'none'.";

    private final LocaleService localeService;
    private final AudioManager audioManager;
    private final VoiceManager voiceManager;
    private final ConversationManager conversationManager;
    private final LLMToolRegistry llmToolRegistry;

    @Activate
    public VoiceResource( //
            final @Reference LocaleService localeService, //
            final @Reference AudioManager audioManager, //
            final @Reference VoiceManager voiceManager, //
            final @Reference ConversationManager conversationManager, //
            final @Reference LLMToolRegistry llmToolRegistry) {
        this.localeService = localeService;
        this.audioManager = audioManager;
        this.voiceManager = voiceManager;
        this.conversationManager = conversationManager;
        this.llmToolRegistry = llmToolRegistry;
    }

    @GET
    @Path("/conversations")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "listConversations", summary = "Get the metadata of the caller's conversations and those of clients without credentials, or of all conversations for administrators.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = ConversationInfoDTO.class)))) })
    public Response listConversations(@Context SecurityContext securityContext) {
        List<ConversationInfoDTO> dtos = conversationManager.getConversations().stream()
                .filter(conversation -> maySee(securityContext, conversation.getOwner()))
                .sorted(Comparator.comparing(Conversation::getId)
                        .thenComparing(conversation -> ConversationOwner.format(conversation.getOwner())))
                .map(ConversationMapper::mapInfo).toList();
        return Response.ok(dtos).build();
    }

    @GET
    @Path("/conversations/{id: " + ConversationManager.CONVERSATION_ID_REGEX + "}")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getConversationById", summary = "Get a conversation.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = ConversationDTO.class))),
            @ApiResponse(responseCode = "400", description = "Invalid owner"),
            @ApiResponse(responseCode = "404", description = "Conversation not found, or the caller may not see the conversations of the owner") })
    public Response getConversation(@Context SecurityContext securityContext,
            @PathParam("id") @Parameter(description = "conversation id") String id,
            @QueryParam("owner") @Parameter(description = OWNER_DESCRIPTION) @Nullable String owner) {
        OwnerChoice choice = chooseOwner(securityContext, owner, "No conversation found");
        if (choice.error() instanceof Response error) {
            return error;
        }
        Conversation conversation = conversationManager.getConversation(id, choice.owner(), false);
        if (conversation == null) {
            return JSONResponse.createErrorResponse(Status.NOT_FOUND, "No conversation found");
        }
        return Response.ok(ConversationMapper.map(conversation)).build();
    }

    @DELETE
    @Path("/conversations/{id: " + ConversationManager.CONVERSATION_ID_REGEX + "}")
    @Operation(operationId = "deleteConversationById", summary = "Deletes a full conversation or its messages since a given message id.", responses = {
            @ApiResponse(responseCode = "200", description = "OK"),
            @ApiResponse(responseCode = "400", description = "Invalid owner"),
            @ApiResponse(responseCode = "404", description = "Conversation or message not found, or the caller may not see the conversations of the owner") })
    public Response deleteConversation(@Context SecurityContext securityContext,
            @PathParam("id") @Parameter(description = "conversation id") String id,
            @QueryParam("messageId") @Parameter(description = "Optional message ID") @Nullable Integer messageID,
            @QueryParam("owner") @Parameter(description = OWNER_DESCRIPTION) @Nullable String owner) {
        OwnerChoice choice = chooseOwner(securityContext, owner, "Conversation not found");
        if (choice.error() instanceof Response error) {
            return error;
        }
        if (messageID != null) {
            Conversation conversation = conversationManager.getConversation(id, choice.owner(), false);
            if (conversation == null) {
                return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Conversation not found");
            }
            if (!conversation.removeSinceMessage(messageID)) {
                return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Message not found");
            }
        } else if (!conversationManager.removeConversation(id, choice.owner())) {
            return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Conversation not found");
        }
        return Response.ok().build();
    }

    @GET
    @Path("/interpreters")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getVoiceInterpreters", summary = "Get the list of all interpreters.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = HumanLanguageInterpreterDTO.class)))) })
    public Response getInterpreters(
            @HeaderParam(HttpHeaders.ACCEPT_LANGUAGE) @Parameter(description = "language") @Nullable String language) {
        final Locale locale = localeService.getLocale(language);
        List<HumanLanguageInterpreterDTO> dtos = voiceManager.getHLIs().stream().map(hli -> HLIMapper.map(hli, locale))
                .toList();
        return Response.ok(dtos).build();
    }

    @GET
    @Path("/interpreters/{id: [a-zA-Z_0-9]+}")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getVoiceInterpreterByUID", summary = "Gets a single interpreter.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = HumanLanguageInterpreterDTO.class)))),
            @ApiResponse(responseCode = "404", description = "Interpreter not found") })
    public Response getInterpreter(
            @HeaderParam(HttpHeaders.ACCEPT_LANGUAGE) @Parameter(description = "language") @Nullable String language,
            @PathParam("id") @Parameter(description = "interpreter id") String id) {
        final Locale locale = localeService.getLocale(language);
        HumanLanguageInterpreter hli = voiceManager.getHLI(id);
        if (hli == null) {
            return JSONResponse.createErrorResponse(Status.NOT_FOUND, "No interpreter found");
        }

        HumanLanguageInterpreterDTO dto = HLIMapper.map(hli, locale);
        return Response.ok(dto).build();
    }

    @POST
    @Path("/interpreters/{ids: [a-zA-Z_0-9]+((,|%2[cC])[a-zA-Z_0-9]+)*}")
    @Consumes(MediaType.TEXT_PLAIN)
    @Produces(MediaType.TEXT_PLAIN)
    @Operation(operationId = "interpretText", summary = "Sends a text to a given human language interpreter(s).", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = String.class))),
            @ApiResponse(responseCode = "404", description = "No human language interpreter was found, or the caller may not use the conversations of the owner."),
            @ApiResponse(responseCode = "400", description = "Invalid conversation id or owner, or interpretation exception occurs") })
    public Response interpret(@Context SecurityContext securityContext,
            @HeaderParam(HttpHeaders.ACCEPT_LANGUAGE) @Parameter(description = "language") @Nullable String language,
            @QueryParam("conversation") @Parameter(description = "Conversation id, if not blank it must match "
                    + ConversationManager.CONVERSATION_ID_REGEX
                    + "; if absent or blank, the conversation is not persisted") @Nullable String conversationId,
            @QueryParam("owner") @Parameter(description = OWNER_DESCRIPTION) @Nullable String owner,
            @DefaultValue("*") @QueryParam("llmTools") @Parameter(description = "Comma separated list of llm-tool ids or * wildcard") @Nullable List<String> llmToolIds,
            @QueryParam("locationItem") @Parameter(description = "Location item id to contextualize the command") @Nullable String locationItem,
            @Parameter(description = "text to interpret", required = true) String text,
            @PathParam("ids") @Parameter(description = "comma separated list of interpreter ids") String ids) {
        if (voiceManager.getHLIsByIds(ids).isEmpty()) {
            return JSONResponse.createErrorResponse(Status.NOT_FOUND, "No interpreter found");
        }
        OwnerChoice choice = chooseOwner(securityContext, owner, "Conversation not found");
        if (choice.error() instanceof Response error) {
            return error;
        }

        final Locale locale = localeService.getLocale(language);
        InterpretationArguments args = new InterpretationArguments(ids, Objects.requireNonNullElse(conversationId, ""),
                llmToolIds == null ? "*" : String.join(",", llmToolIds), locationItem, locale, choice.owner());
        try {
            String answer = voiceManager.interpret(text, args);
            return Response.ok(answer, MediaType.TEXT_PLAIN).build();
        } catch (InterpretationException e) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, e.getMessage());
        }
    }

    @POST
    @Path("/interpreters")
    @Consumes(MediaType.TEXT_PLAIN)
    @Produces(MediaType.TEXT_PLAIN)
    @Operation(operationId = "interpretTextByDefaultInterpreter", summary = "Sends a text to the default human language interpreter(s).", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = String.class))),
            @ApiResponse(responseCode = "404", description = "No human language interpreter was found, or the caller may not use the conversations of the owner."),
            @ApiResponse(responseCode = "400", description = "Invalid conversation id or owner, or interpretation exception occurs") })
    public Response interpret(@Context SecurityContext securityContext,
            @HeaderParam(HttpHeaders.ACCEPT_LANGUAGE) @Parameter(description = "language") @Nullable String language,
            @QueryParam("conversation") @Parameter(description = "Conversation id, if not blank it must match "
                    + ConversationManager.CONVERSATION_ID_REGEX
                    + "; if absent or blank, the conversation is not persisted") @Nullable String conversationId,
            @QueryParam("owner") @Parameter(description = OWNER_DESCRIPTION) @Nullable String owner,
            @DefaultValue("*") @QueryParam("llmTools") @Parameter(description = "Comma separated list of llm-tool ids or * wildcard") @Nullable List<String> llmToolIds,
            @QueryParam("locationItem") @Parameter(description = "Location item id to contextualize the command") @Nullable String locationItem,
            @Parameter(description = "text to interpret", required = true) String text) {
        final Locale locale = localeService.getLocale(language);
        if (voiceManager.getDefaultHLIs().isEmpty()) {
            return JSONResponse.createErrorResponse(Status.NOT_FOUND, "No interpreter found");
        }
        OwnerChoice choice = chooseOwner(securityContext, owner, "Conversation not found");
        if (choice.error() instanceof Response error) {
            return error;
        }

        InterpretationArguments args = new InterpretationArguments("", Objects.requireNonNullElse(conversationId, ""),
                llmToolIds == null ? "*" : String.join(",", llmToolIds), locationItem, locale, choice.owner());
        try {
            String answer = voiceManager.interpret(text, args);
            return Response.ok(answer, MediaType.TEXT_PLAIN).build();
        } catch (InterpretationException e) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, e.getMessage());
        }
    }

    @POST
    @Path("/interpret")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.TEXT_PLAIN)
    @Operation(operationId = "interpretJson", summary = "Sends a text to human language interpreter(s).", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = String.class))),
            @ApiResponse(responseCode = "400", description = "Invalid request, invalid conversation id or owner, or interpretation exception occurs"),
            @ApiResponse(responseCode = "404", description = "No human language interpreter was found, or the caller may not use the conversations of the owner.") })
    public Response interpret(@Context SecurityContext securityContext,
            @HeaderParam(HttpHeaders.ACCEPT_LANGUAGE) @Parameter(description = "language") @Nullable String language,
            @Parameter(description = "interpretation request", required = true) @Nullable InterpretationRequestDTO request) {
        String text = request != null ? request.text() : null;
        if (request == null || text == null || text.isBlank()) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "Text must not be blank");
        }

        String hliIds;
        List<String> interpreters = request.interpreters() != null
                ? request.interpreters().stream().filter(Objects::nonNull).map(String::trim).toList()
                : null;
        if (interpreters == null || interpreters.isEmpty()) {
            if (voiceManager.getDefaultHLIs().isEmpty()) {
                return JSONResponse.createErrorResponse(Status.NOT_FOUND, "No interpreter found");
            }
            hliIds = "";
        } else {
            if (voiceManager.getHLIsByIds(interpreters).isEmpty()) {
                return JSONResponse.createErrorResponse(Status.NOT_FOUND, "No interpreter found");
            }
            hliIds = String.join(",", interpreters);
        }
        OwnerChoice choice = chooseOwner(securityContext, request.conversationOwner(), "Conversation not found");
        if (choice.error() instanceof Response error) {
            return error;
        }

        final Locale locale = localeService.getLocale(language);
        List<String> llmTools = request.llmTools() != null
                ? request.llmTools().stream().filter(Objects::nonNull).map(String::trim).toList()
                : null;
        InterpretationArguments args = new InterpretationArguments(hliIds,
                Objects.requireNonNullElse(request.conversationId(), ""),
                llmTools == null || llmTools.isEmpty() ? "*" : String.join(",", llmTools), request.locationItem(),
                locale, choice.owner());
        try {
            String answer = voiceManager.interpret(text, args);
            return Response.ok(answer, MediaType.TEXT_PLAIN).build();
        } catch (InterpretationException e) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, e.getMessage());
        }
    }

    @GET
    @Path("/llmtools")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getLLMTools", summary = "Get the list of all LLM tools.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = LLMToolDTO.class)))) })
    public Response getLLMTools(
            @HeaderParam(HttpHeaders.ACCEPT_LANGUAGE) @Parameter(description = "language") @Nullable String language) {
        final Locale locale = localeService.getLocale(language);
        List<LLMToolDTO> dtos = llmToolRegistry.getAll().stream()
                .sorted(java.util.Comparator.comparing(LLMTool::getUID)).map(tool -> LLMToolMapper.map(tool, locale))
                .toList();
        return Response.ok(dtos).build();
    }

    @GET
    @Path("/voices")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getVoices", summary = "Get the list of all voices.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = VoiceDTO.class)))) })
    public Response getVoices() {
        List<VoiceDTO> dtos = voiceManager.getAllVoices().stream().map(VoiceMapper::map).toList();
        return Response.ok(dtos).build();
    }

    @GET
    @Path("/defaultvoice")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getDefaultVoice", summary = "Gets the default voice.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = VoiceDTO.class))),
            @ApiResponse(responseCode = "404", description = "No default voice was found.") })
    public Response getDefaultVoice() {
        Voice voice = voiceManager.getDefaultVoice();
        if (voice == null) {
            return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Default voice not found");
        }

        VoiceDTO dto = VoiceMapper.map(voice);
        return Response.ok(dto).build();
    }

    @POST
    @Path("/say")
    @Consumes(MediaType.TEXT_PLAIN)
    @Operation(operationId = "textToSpeech", summary = "Speaks a given text with a given voice through the given audio sink.", responses = {
            @ApiResponse(responseCode = "200", description = "OK") })
    public Response say(@Parameter(description = "text to speak", required = true) String text,
            @QueryParam("voiceid") @Parameter(description = "voice id") @Nullable String voiceId,
            @QueryParam("sinkid") @Parameter(description = "audio sink id") @Nullable String sinkId,
            @QueryParam("volume") @Parameter(description = "volume level") @Nullable String volume) {
        PercentType volumePercent = null;
        if (volume != null && !volume.isBlank()) {
            volumePercent = new PercentType(volume);
        }
        voiceManager.say(text, voiceId, sinkId, volumePercent);
        return Response.ok(null, MediaType.TEXT_PLAIN).build();
    }

    @POST
    @Path("/dialog/start")
    @Consumes(MediaType.TEXT_PLAIN)
    @Operation(operationId = "startDialog", summary = "Start dialog processing for a given audio source.", responses = {
            @ApiResponse(responseCode = "200", description = "OK"),
            @ApiResponse(responseCode = "404", description = "One of the given ids is wrong."),
            @ApiResponse(responseCode = "400", description = "Services are missing or language is not supported by services or dialog processing is already started for the audio source.") })
    public Response startDialog(
            @HeaderParam(HttpHeaders.ACCEPT_LANGUAGE) @Parameter(description = "language") @Nullable String language,
            @QueryParam("sourceId") @Parameter(description = "source ID") @Nullable String sourceId,
            @QueryParam("ksId") @Parameter(description = "keywork spotter ID") @Nullable String ksId,
            @QueryParam("sttId") @Parameter(description = "Speech-to-Text ID") @Nullable String sttId,
            @QueryParam("ttsId") @Parameter(description = "Text-to-Speech ID") @Nullable String ttsId,
            @QueryParam("voiceId") @Parameter(description = "voice ID") @Nullable String voiceId,
            @QueryParam("hliIds") @Parameter(description = "comma separated list of interpreter IDs") @Nullable String hliIds,
            @QueryParam("sinkId") @Parameter(description = "audio sink ID") @Nullable String sinkId,
            @QueryParam("keyword") @Parameter(description = "keyword") @Nullable String keyword,
            @QueryParam("listeningItem") @Parameter(description = "listening item") @Nullable String listeningItem) {
        var dialogContextBuilder = voiceManager.getDialogContextBuilder();
        if (sourceId != null) {
            AudioSource source = audioManager.getSource(sourceId);
            if (source == null) {
                return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Audio source not found");
            }
            dialogContextBuilder.withSource(source);
        }
        if (ksId != null) {
            KSService ks = voiceManager.getKS(ksId);
            if (ks == null) {
                return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Keyword spotter not found");
            }
            dialogContextBuilder.withKS(ks);
        }
        if (sttId != null) {
            STTService stt = voiceManager.getSTT(sttId);
            if (stt == null) {
                return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Speech-to-Text not found");
            }
            dialogContextBuilder.withSTT(stt);
        }
        if (ttsId != null) {
            TTSService tts = voiceManager.getTTS(ttsId);
            if (tts == null) {
                return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Text-to-Speech not found");
            }
            dialogContextBuilder.withTTS(tts);
        }
        if (voiceId != null) {
            Voice voice = getVoice(voiceId);
            if (voice == null) {
                return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Voice not found");
            }
            dialogContextBuilder.withVoice(voice);
        }
        if (hliIds != null) {
            List<HumanLanguageInterpreter> interpreters = voiceManager.getHLIsByIds(hliIds);
            if (interpreters.isEmpty()) {
                return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Interpreter not found");
            }
            dialogContextBuilder.withHLIs(interpreters);
        }
        if (sinkId != null) {
            AudioSink sink = audioManager.getSink(sinkId);
            if (sink == null) {
                return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Audio sink not found");
            }
            dialogContextBuilder.withSink(sink);
        }
        if (listeningItem != null) {
            dialogContextBuilder.withListeningItem(listeningItem);
        }
        if (keyword != null) {
            dialogContextBuilder.withKeyword(keyword);
        }
        try {
            voiceManager.startDialog(dialogContextBuilder.withLocale(localeService.getLocale(language)).build());
            return Response.ok(null, MediaType.TEXT_PLAIN).build();
        } catch (IllegalStateException e) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, e.getMessage());
        }
    }

    @POST
    @Path("/dialog/stop")
    @Consumes(MediaType.TEXT_PLAIN)
    @Operation(operationId = "stopDialog", summary = "Stop dialog processing for a given audio source.", responses = {
            @ApiResponse(responseCode = "200", description = "OK"),
            @ApiResponse(responseCode = "404", description = "No audio source was found."),
            @ApiResponse(responseCode = "400", description = "No dialog processing is started for the audio source.") })
    public Response stopDialog(
            @QueryParam("sourceId") @Parameter(description = "source ID") @Nullable String sourceId) {
        AudioSource source = null;
        if (sourceId != null) {
            source = audioManager.getSource(sourceId);
            if (source == null) {
                return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Audio source not found");
            }
        }
        try {
            voiceManager.stopDialog(source);
            return Response.ok(null, MediaType.TEXT_PLAIN).build();
        } catch (IllegalStateException e) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, e.getMessage());
        }
    }

    @POST
    @Path("/listenandanswer")
    @Consumes(MediaType.TEXT_PLAIN)
    @Operation(operationId = "listenAndAnswer", summary = "Executes a simple dialog sequence without keyword spotting for a given audio source.", responses = {
            @ApiResponse(responseCode = "200", description = "OK"),
            @ApiResponse(responseCode = "404", description = "One of the given ids is wrong."),
            @ApiResponse(responseCode = "400", description = "Services are missing or language is not supported by services or dialog processing is already started for the audio source.") })
    public Response listenAndAnswer(
            @HeaderParam(HttpHeaders.ACCEPT_LANGUAGE) @Parameter(description = "language") @Nullable String language,
            @QueryParam("sourceId") @Parameter(description = "source ID") @Nullable String sourceId,
            @QueryParam("sttId") @Parameter(description = "Speech-to-Text ID") @Nullable String sttId,
            @QueryParam("ttsId") @Parameter(description = "Text-to-Speech ID") @Nullable String ttsId,
            @QueryParam("voiceId") @Parameter(description = "voice ID") @Nullable String voiceId,
            @QueryParam("hliIds") @Parameter(description = "interpreter IDs") @Nullable List<String> hliIds,
            @QueryParam("sinkId") @Parameter(description = "audio sink ID") @Nullable String sinkId,
            @QueryParam("listeningItem") @Parameter(description = "listening item") @Nullable String listeningItem) {
        var dialogContextBuilder = voiceManager.getDialogContextBuilder();
        if (sourceId != null) {
            AudioSource source = audioManager.getSource(sourceId);
            if (source == null) {
                return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Audio source not found");
            }
            dialogContextBuilder.withSource(source);
        }
        if (sttId != null) {
            STTService stt = voiceManager.getSTT(sttId);
            if (stt == null) {
                return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Speech-to-Text not found");
            }
            dialogContextBuilder.withSTT(stt);
        }
        if (ttsId != null) {
            TTSService tts = voiceManager.getTTS(ttsId);
            if (tts == null) {
                return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Text-to-Speech not found");
            }
            dialogContextBuilder.withTTS(tts);
        }
        if (voiceId != null) {
            Voice voice = getVoice(voiceId);
            if (voice == null) {
                return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Voice not found");
            }
            dialogContextBuilder.withVoice(voice);
        }
        if (hliIds != null) {
            List<HumanLanguageInterpreter> interpreters = voiceManager.getHLIsByIds(hliIds);
            if (interpreters.isEmpty()) {
                return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Interpreter not found");
            }
            dialogContextBuilder.withHLIs(interpreters);
        }
        if (sinkId != null) {
            AudioSink sink = audioManager.getSink(sinkId);
            if (sink == null) {
                return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Audio sink not found");
            }
            dialogContextBuilder.withSink(sink);
        }
        try {
            voiceManager.listenAndAnswer(dialogContextBuilder.withLocale(localeService.getLocale(language)).build());
            return Response.ok(null, MediaType.TEXT_PLAIN).build();
        } catch (IllegalStateException e) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, e.getMessage());
        }
    }

    private @Nullable Voice getVoice(String id) {
        return voiceManager.getAllVoices().stream().filter(voice -> voice.getUID().equals(id)).findAny().orElse(null);
    }

    /**
     * The owner whose conversation a request uses, or the response if the caller may not use the owner it chose.
     */
    private record OwnerChoice(@Nullable ConversationOwner owner, @Nullable Response error) {
    }

    /**
     * Chooses the owner whose conversation a request uses: the given one, or the caller if none is given. A caller
     * that may not see the conversations of the given owner gets the same response as for a missing conversation.
     */
    private static OwnerChoice chooseOwner(SecurityContext securityContext, @Nullable String owner,
            String notFoundMessage) {
        if (owner == null) {
            return new OwnerChoice(getCaller(securityContext), null);
        }
        ConversationOwner conversationOwner;
        try {
            conversationOwner = ConversationOwner.parse(owner);
        } catch (IllegalArgumentException e) {
            return new OwnerChoice(null, JSONResponse.createErrorResponse(Status.BAD_REQUEST, e.getMessage()));
        }
        if (!maySee(securityContext, conversationOwner)) {
            return new OwnerChoice(null, JSONResponse.createErrorResponse(Status.NOT_FOUND, notFoundMessage));
        }
        return new OwnerChoice(conversationOwner, null);
    }

    /**
     * Every caller may see the conversations of clients without credentials, as they belong to no single person, and
     * its own. Only administrators may see the conversations of other users and those without an owner, which belong
     * to rules, the console and dialog registrations.
     */
    private static boolean maySee(SecurityContext securityContext, @Nullable ConversationOwner owner) {
        return securityContext.isUserInRole(Role.ADMIN)
                || owner != null && (owner.anonymous() || owner.equals(getCaller(securityContext)));
    }

    private static ConversationOwner getCaller(SecurityContext securityContext) {
        Principal principal = securityContext.getUserPrincipal();
        return principal != null ? ConversationOwner.user(principal.getName()) : ConversationOwner.ANONYMOUS;
    }
}
