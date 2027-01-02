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
package org.openhab.core.voice.internal;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Dictionary;
import java.util.Hashtable;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.audio.AudioDialogProvider;
import org.openhab.core.audio.AudioManager;
import org.openhab.core.audio.AudioSource;
import org.openhab.core.i18n.LocaleProvider;
import org.openhab.core.i18n.TranslationProvider;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.library.items.SwitchItem;
import org.openhab.core.test.java.JavaOSGiTest;
import org.openhab.core.voice.VoiceManager;
import org.openhab.core.voice.dialog.DialogContext;
import org.openhab.core.voice.dialog.DialogRegistration;
import org.openhab.core.voice.dialog.trigger.ks.KSServiceStub;
import org.openhab.core.assistant.internal.tool.FindItemsLLMTool;
import org.openhab.core.voice.stt.STTServiceStub;
import org.openhab.core.assistant.interpreter.HumanLanguageInterpreter;
import org.openhab.core.voice.text.HumanLanguageInterpreterStub;
import org.openhab.core.assistant.interpreter.InterpretationArguments;
import org.openhab.core.assistant.interpreter.InterpretationException;
import org.openhab.core.assistant.interpreter.InterpreterContext;
import org.openhab.core.assistant.interpreter.UnrecoverableInterpretationException;
import org.openhab.core.assistant.conversation.ConversationRole;
import org.openhab.core.voice.tts.TTSServiceStub;
import org.openhab.core.voice.tts.Voice;
import org.openhab.core.voice.tts.VoiceStub;
import org.osgi.framework.BundleContext;
import org.osgi.service.cm.Configuration;
import org.osgi.service.cm.ConfigurationAdmin;

/**
 * Tests for {@link VoiceManagerImpl}
 *
 * @author Mihaela Memova - Initial contribution
 * @author Velin Yordanov - migrated tests from groovy to java
 */
@NonNullByDefault
public class VoiceManagerImplTest extends JavaOSGiTest {
    private static final String CONFIG_DEFAULT_SINK = "defaultSink";
    private static final String CONFIG_DEFAULT_SOURCE = "defaultSource";
    private static final String CONFIG_DEFAULT_HLI = "defaultHLI";
    private static final String CONFIG_DEFAULT_KS = "defaultKS";
    private static final String CONFIG_DEFAULT_STT = "defaultSTT";
    private static final String CONFIG_DEFAULT_VOICE = "defaultVoice";
    private static final String CONFIG_DEFAULT_TTS = "defaultTTS";
    private static final String CONFIG_KEYWORD = "keyword";
    private static final String CONFIG_LANGUAGE = "language";

    private @NonNullByDefault({}) VoiceManagerImpl voiceManager;
    private @NonNullByDefault({}) AudioManager audioManager;
    private @NonNullByDefault({}) LocaleProvider localeProvider;
    private @NonNullByDefault({}) TranslationProvider i18nProvider;
    private @NonNullByDefault({}) SinkStub sink;
    private @NonNullByDefault({}) TTSServiceStub ttsService;
    private @NonNullByDefault({}) VoiceStub voice;
    private @NonNullByDefault({}) HumanLanguageInterpreterStub hliStub;
    private @NonNullByDefault({}) KSServiceStub ksService;
    private @NonNullByDefault({}) STTServiceStub sttService;
    private @NonNullByDefault({}) AudioSourceStub source;

    @BeforeEach
    public void setUp() throws IOException {
        registerVolatileStorageService();
        BundleContext context = bundleContext;
        ttsService = new TTSServiceStub(context);
        sink = new SinkStub();
        voice = new VoiceStub();
        source = new AudioSourceStub();
        registerService(sink);
        registerService(voice);
        registerService(source);
        ConfigurationAdmin configAdmin = super.getService(ConfigurationAdmin.class);

        audioManager = getService(AudioManager.class);
        assertNotNull(audioManager);

        Dictionary<String, Object> audioConfig = new Hashtable<>();
        audioConfig.put(CONFIG_DEFAULT_SINK, sink.getId());
        audioConfig.put(CONFIG_DEFAULT_SOURCE, source.getId());
        Configuration configuration = configAdmin.getConfiguration("org.openhab.audio", null);
        configuration.update(audioConfig);
        configuration.update();

        localeProvider = getService(LocaleProvider.class);
        assertNotNull(localeProvider);

        Dictionary<String, Object> localeConfig = new Hashtable<>();
        localeConfig.put(CONFIG_LANGUAGE, Locale.ENGLISH.getLanguage());
        configuration = configAdmin.getConfiguration("org.openhab.i18n", null);
        configuration.update(localeConfig);
        configuration.update();

        i18nProvider = getService(TranslationProvider.class);
        assertNotNull(i18nProvider);

        voiceManager = getService(VoiceManager.class, VoiceManagerImpl.class);
        assertNotNull(voiceManager);

        Dictionary<String, Object> voiceConfig = new Hashtable<>();
        voiceConfig.put(CONFIG_DEFAULT_TTS, ttsService.getId());
        configuration = configAdmin.getConfiguration(VoiceConfigurationConstants.CONFIGURATION_PID);
        configuration.update(voiceConfig);
    }

    @Test
    public void saySomethingWhenTheDefaultTTSIsSetAndItIsARegisteredService() {
        registerService(ttsService);
        voiceManager.say("hello Jack", null, sink.getId());
        assertTrue(sink.getIsStreamProcessed());
    }

    @Test
    public void saySomethingWithAGivenVoiceIdWhenTheDefaultTTSIsSetAndItIsARegisteredService() {
        registerService(ttsService);
        voiceManager.say("hello John", voice.getUID(), sink.getId());
        assertTrue(sink.getIsStreamProcessed());
    }

    @Test
    public void saySomethingWhenTheVoiceIdIsNotFullyQualifiedTheDefaultTtsIsSetAndItIsARegisteredService() {
        registerService(ttsService);
        voiceManager.say("hello Kate", "anotherVoiceId", sink.getId());
        assertFalse(sink.getIsStreamProcessed());
    }

    @Test
    public void saySomethingWhenTheDefaultTtsIsSetButItIsNotARegisteredService() {
        voiceManager.say("hello Jennifer", null, sink.getId());
        assertFalse(sink.getIsStreamProcessed());
    }

    @Test
    public void interpretSomethingWithGivenHliIdWhenTheHliIsARegisteredService() throws InterpretationException {
        hliStub = new HumanLanguageInterpreterStub();
        registerService(hliStub);
        String result = voiceManager.interpret("something",
                new InterpretationArguments(hliStub.getId(), "", "", "", null));
        assertThat(result, is("Interpreted text"));
    }

    @Test
    public void interpretSomethingWithGivenHliIdEhenTheHliIsNotARegisteredService() throws InterpretationException {
        hliStub = new HumanLanguageInterpreterStub();
        assertThrows(InterpretationException.class, () -> voiceManager.interpret("something",
                new InterpretationArguments(hliStub.getId(), "", "", "", null)));
    }

    @Test
    public void interpretSomethingWhenTheDefaultHliIsSetAndItIsARegisteredService() throws Exception {
        hliStub = new HumanLanguageInterpreterStub();
        registerService(hliStub);

        Dictionary<String, Object> voiceConfig = new Hashtable<>();
        voiceConfig.put("defaultHLI", hliStub.getId());
        ConfigurationAdmin configAdmin = super.getService(ConfigurationAdmin.class);
        Configuration configuration = configAdmin.getConfiguration(VoiceConfigurationConstants.CONFIGURATION_PID);
        configuration.update(voiceConfig);

        // Wait some time to be sure that the configuration will be updated
        Thread.sleep(2000);

        String result = voiceManager.interpret("something");
        assertThat(result, is("Interpreted text"));
    }

    @Test
    public void interpretSomethingWithGivenMultipleHliIdsWhenFirstFails() throws InterpretationException {
        hliStub = new HumanLanguageInterpreterStub("hli1");
        registerService(hliStub);
        hliStub.setExceptionExpected(true);
        var anotherHLIStub = new HumanLanguageInterpreterStub("hli2");
        registerService(anotherHLIStub);
        String result = voiceManager.interpret("something", new InterpretationArguments(
                String.join(",", List.of(hliStub.getId(), anotherHLIStub.getId())), "", "", "", null));
        assertThat(result, is("Interpreted text"));
        assertThat(hliStub.getQuestion(), is("something"));
        assertThat(anotherHLIStub.getQuestion(), is("something"));
    }

    @Test
    public void interpretSomethingWithGivenMultipleHliIdsWhenFirstThrowsUnrecoverableInterpretationException() {
        hliStub = new HumanLanguageInterpreterStub("hli1");
        registerService(hliStub);
        hliStub.setUnrecoverableExceptionExpected(true);
        var anotherHLIStub = new HumanLanguageInterpreterStub("hli2");
        registerService(anotherHLIStub);

        assertThrows(UnrecoverableInterpretationException.class,
                () -> voiceManager.interpret("something", new InterpretationArguments(
                        String.join(",", List.of(hliStub.getId(), anotherHLIStub.getId())), "", "", "", null)));

        assertThat(hliStub.getQuestion(), is("something"));
        assertThat(anotherHLIStub.getQuestion(), is(""));
    }

    @Test
    public void interpretWithConversation() throws InterpretationException {
        hliStub = new HumanLanguageInterpreterStub();
        registerService(hliStub);
        String convId = "conv-1";

        String result = voiceManager.interpret("hello",
                new InterpretationArguments(hliStub.getId(), convId, "", "", null));
        assertThat(result, is("Interpreted text"));

        // Verify conversation was updated
        var conversationManager = getService(org.openhab.core.assistant.conversation.ConversationManager.class);
        assertNotNull(conversationManager, "ConversationManager service should be available");
        var conversation = Objects.requireNonNull(conversationManager.getConversation(convId, null, true));
        assertThat(conversation.getMessages().size(), is(2));
        assertThat(conversation.getMessages().get(0).role(), is(ConversationRole.USER));
        assertThat(conversation.getMessages().get(0).content(), is("hello"));
        assertThat(conversation.getMessages().get(1).role(), is(ConversationRole.OPENHAB));
        assertThat(conversation.getMessages().get(1).content(), is("Interpreted text"));
    }

    @Test
    public void interpretWithInvalidConversationIdThrowsInterpretationException() {
        hliStub = new HumanLanguageInterpreterStub();
        registerService(hliStub);

        assertThrows(InterpretationException.class, () -> voiceManager.interpret("hello",
                new InterpretationArguments(hliStub.getId(), "kitchen.panel", "", "", null)));

        var conversationManager = getService(org.openhab.core.assistant.conversation.ConversationManager.class);
        assertNotNull(conversationManager, "ConversationManager service should be available");
        assertNull(conversationManager.getConversation("kitchen.panel", null, false));
        assertThat(hliStub.getQuestion(), is(""));
    }

    @Test
    public void interpretTooLongConversationIdDoesNotCreateConversation() throws InterpretationException {
        hliStub = new HumanLanguageInterpreterStub();
        registerService(hliStub);
        String tooLongId = "a".repeat(129);

        assertThrows(InterpretationException.class, () -> voiceManager.interpret("hello",
                new InterpretationArguments(hliStub.getId(), tooLongId, "", "", null)));

        var conversationManager = getService(org.openhab.core.assistant.conversation.ConversationManager.class);
        assertNotNull(conversationManager, "ConversationManager service should be available");
        assertNull(conversationManager.getConversation(tooLongId, null, false));
        assertThat(hliStub.getQuestion(), is(""));

        String maxLengthId = "a".repeat(128);
        voiceManager.interpret("hello", new InterpretationArguments(hliStub.getId(), maxLengthId, "", "", null));
        assertNotNull(conversationManager.getConversation(maxLengthId, null, false));
        conversationManager.removeConversation(maxLengthId, null);
    }

    @Test
    public void testMultiTurnConversation() throws InterpretationException {
        hliStub = new HumanLanguageInterpreterStub();
        registerService(hliStub);
        String convId = "multi-turn";

        voiceManager.interpret("turn on light", new InterpretationArguments(hliStub.getId(), convId, "", "", null));
        voiceManager.interpret("and close shutters",
                new InterpretationArguments(hliStub.getId(), convId, "", "", null));

        var conversationManager = getService(org.openhab.core.assistant.conversation.ConversationManager.class);
        assertNotNull(conversationManager, "ConversationManager service should be available");
        var conversation = Objects.requireNonNull(conversationManager.getConversation(convId, null, true));
        assertThat(conversation.getMessages().size(), is(4));
        assertThat(conversation.getMessages().get(0).role(), is(ConversationRole.USER));
        assertThat(conversation.getMessages().get(0).content(), is("turn on light"));
        assertThat(conversation.getMessages().get(1).role(), is(ConversationRole.OPENHAB));
        assertThat(conversation.getMessages().get(1).content(), is("Interpreted text"));
        assertThat(conversation.getMessages().get(2).role(), is(ConversationRole.USER));
        assertThat(conversation.getMessages().get(2).content(), is("and close shutters"));
        assertThat(conversation.getMessages().get(3).role(), is(ConversationRole.OPENHAB));
        assertThat(conversation.getMessages().get(3).content(), is("Interpreted text"));
    }

    @Test
    public void interpretTooLongTextDoesNotCreateConversation() {
        hliStub = new HumanLanguageInterpreterStub();
        registerService(hliStub);
        String convId = "too-long-text";
        String text = "a".repeat(VoiceConfigurationConstants.DEFAULT_MAX_USER_TEXT_LENGTH + 1);

        assertThrows(InterpretationException.class,
                () -> voiceManager.interpret(text, new InterpretationArguments(hliStub.getId(), convId, "", "", null)));

        var conversationManager = getService(org.openhab.core.assistant.conversation.ConversationManager.class);
        assertNotNull(conversationManager, "ConversationManager service should be available");
        assertNull(conversationManager.getConversation(convId, null, false));
        assertThat(hliStub.getQuestion(), is(""));
    }

    @Test
    public void verifyThatADialogIsNotStartedWhenAnyOfTheRequiredServiceIsNull() {
        sttService = new STTServiceStub();
        ksService = new KSServiceStub();
        hliStub = new HumanLanguageInterpreterStub();

        assertThrows(IllegalStateException.class,
                () -> voiceManager.startDialog(voiceManager.getDialogContextBuilder().withSource(source).withSink(sink)
                        .withKS(ksService).withSTT(sttService).withTTS(null).withHLI(hliStub).withLocale(Locale.ENGLISH)
                        .withKeyword("word").build()));

        assertFalse(ksService.isWordSpotted());
        assertFalse(sink.getIsStreamProcessed());
    }

    @Test
    public void verifyThatADialogIsNotStartedWhenLocaleIsNotSupported() {
        sttService = new STTServiceStub();
        ksService = new KSServiceStub();
        hliStub = new HumanLanguageInterpreterStub();

        registerService(sttService);
        registerService(ksService);
        registerService(ttsService);
        registerService(hliStub);

        assertThrows(IllegalStateException.class,
                () -> voiceManager.startDialog(voiceManager.getDialogContextBuilder().withSource(source).withSink(sink)
                        .withKS(ksService).withSTT(sttService).withTTS(ttsService).withHLI(hliStub)
                        .withLocale(Locale.FRENCH).withKeyword("mot").build()));

        assertFalse(ksService.isWordSpotted());
        assertFalse(sink.getIsStreamProcessed());
    }

    @Test
    public void startDialogWhenAllOfTheRequiredServicesAreAvailable() {
        sttService = new STTServiceStub();
        ksService = new KSServiceStub();
        hliStub = new HumanLanguageInterpreterStub();

        registerService(sttService);
        registerService(ksService);
        registerService(ttsService);
        registerService(hliStub);

        voiceManager.startDialog(voiceManager.getDialogContextBuilder().withSource(source).withSink(sink)
                .withKS(ksService).withSTT(sttService).withTTS(ttsService).withHLI(hliStub).withLocale(Locale.ENGLISH)
                .withKeyword("word").build());

        assertTrue(ksService.isWordSpotted());
        assertTrue(sttService.isRecognized());
        assertThat(hliStub.getQuestion(), is("Recognized text"));
        assertThat(hliStub.getAnswer(), is("Interpreted text"));
        assertThat(ttsService.getSynthesized(), is("Interpreted text"));
        assertTrue(sink.getIsStreamProcessed());

        voiceManager.stopDialog(source);

        assertTrue(ksService.isAborted());
    }

    @Test
    public void startDialogAndVerifyThatAKSExceptionIsProperlyHandled() {
        sttService = new STTServiceStub();
        ksService = new KSServiceStub();
        hliStub = new HumanLanguageInterpreterStub();

        registerService(sttService);
        registerService(ksService);
        registerService(ttsService);
        registerService(hliStub);

        ksService.setExceptionExpected(true);

        assertNull(voiceManager.startDialog(voiceManager.getDialogContextBuilder().withSource(source).withSink(sink)
                .withKS(ksService).withSTT(sttService).withTTS(ttsService).withHLI(hliStub).withLocale(Locale.ENGLISH)
                .withKeyword("word").build()));

        assertFalse(ksService.isWordSpotted());
        assertFalse(sttService.isRecognized());
        assertThat(hliStub.getQuestion(), is(""));
        assertThat(hliStub.getAnswer(), is(""));
        assertThat(ttsService.getSynthesized(), is(""));
        assertFalse(sink.getIsStreamProcessed());

        // a dialog whose start failed isn't kept
        assertThrows(IllegalStateException.class, () -> voiceManager.stopDialog(source));

        ksService.setExceptionExpected(false);
        assertNotNull(voiceManager.startDialog(voiceManager.getDialogContextBuilder().withSource(source).withSink(sink)
                .withKS(ksService).withSTT(sttService).withTTS(ttsService).withHLI(hliStub).withLocale(Locale.ENGLISH)
                .withKeyword("word").build()));
        assertTrue(ksService.isWordSpotted());

        voiceManager.stopDialog(source);

        assertTrue(ksService.isAborted());
    }

    @Test
    public void startDialogAndVerifyThatAKSErrorIsProperlyHandled() {
        sttService = new STTServiceStub();
        ksService = new KSServiceStub();
        hliStub = new HumanLanguageInterpreterStub();

        registerService(sttService);
        registerService(ksService);
        registerService(ttsService);
        registerService(hliStub);

        ksService.setErrorExpected(true);

        voiceManager.startDialog(voiceManager.getDialogContextBuilder().withSource(source).withSink(sink)
                .withKS(ksService).withSTT(sttService).withTTS(ttsService).withHLI(hliStub).withLocale(Locale.ENGLISH)
                .withKeyword("word").build());

        assertFalse(ksService.isWordSpotted());
        assertFalse(sttService.isRecognized());
        assertThat(hliStub.getQuestion(), is(""));
        assertThat(hliStub.getAnswer(), is(""));
        assertThat(ttsService.getSynthesized(),
                is("Encountered error while spotting keywords, keyword spotting error"));
        assertTrue(sink.getIsStreamProcessed());

        voiceManager.stopDialog(source);
    }

    @Test
    public void startDialogAndVerifyThatASTTExceptionIsProperlyHandled() {
        sttService = new STTServiceStub();
        ksService = new KSServiceStub();
        hliStub = new HumanLanguageInterpreterStub();

        registerService(sttService);
        registerService(ksService);
        registerService(ttsService);
        registerService(hliStub);

        sttService.setExceptionExpected(true);

        voiceManager.startDialog(voiceManager.getDialogContextBuilder().withSource(source).withSink(sink)
                .withKS(ksService).withSTT(sttService).withTTS(ttsService).withHLI(hliStub).withLocale(Locale.ENGLISH)
                .withKeyword("word").build());

        assertTrue(ksService.isWordSpotted());
        assertFalse(sttService.isRecognized());
        assertThat(hliStub.getQuestion(), is(""));
        assertThat(hliStub.getAnswer(), is(""));
        assertThat(ttsService.getSynthesized(), is("Error during recognition, STT exception"));
        assertTrue(sink.getIsStreamProcessed());

        voiceManager.stopDialog(source);
    }

    @Test
    public void startDialogAndVerifyThatASpeechRecognitionErrorIsProperlyHandled() {
        sttService = new STTServiceStub();
        ksService = new KSServiceStub();
        hliStub = new HumanLanguageInterpreterStub();

        registerService(sttService);
        registerService(ksService);
        registerService(ttsService);
        registerService(hliStub);

        sttService.setErrorExpected(true);

        voiceManager.startDialog(voiceManager.getDialogContextBuilder().withSource(source).withSink(sink)
                .withKS(ksService).withSTT(sttService).withTTS(ttsService).withHLI(hliStub).withLocale(Locale.ENGLISH)
                .withKeyword("word").build());

        assertTrue(ksService.isWordSpotted());
        assertFalse(sttService.isRecognized());
        assertThat(hliStub.getQuestion(), is(""));
        assertThat(hliStub.getAnswer(), is(""));
        assertThat(ttsService.getSynthesized(), is("STT error"));
        assertTrue(sink.getIsStreamProcessed());

        voiceManager.stopDialog(source);
    }

    @Test
    public void startDialogAndVerifyThatAnInterpretationExceptionIsProperlyHandled() {
        sttService = new STTServiceStub();
        ksService = new KSServiceStub();
        hliStub = new HumanLanguageInterpreterStub();

        registerService(sttService);
        registerService(ksService);
        registerService(ttsService);
        registerService(hliStub);

        hliStub.setExceptionExpected(true);

        voiceManager.startDialog(voiceManager.getDialogContextBuilder().withSource(source).withSink(sink)
                .withKS(ksService).withSTT(sttService).withTTS(ttsService).withHLI(hliStub).withLocale(Locale.ENGLISH)
                .withKeyword("word").build());

        assertTrue(ksService.isWordSpotted());
        assertTrue(sttService.isRecognized());
        assertThat(hliStub.getQuestion(), is("Recognized text"));
        assertThat(hliStub.getAnswer(), is(""));
        assertThat(ttsService.getSynthesized(), is("interpretation exception"));
        assertTrue(sink.getIsStreamProcessed());

        voiceManager.stopDialog(source);
    }

    @Test
    public void startDialogWithMultipleHLIsWhenFirstFailsWithInterpretationException() {
        sttService = new STTServiceStub();
        ksService = new KSServiceStub();
        hliStub = new HumanLanguageInterpreterStub("hli1");
        var anotherHLIStub = new HumanLanguageInterpreterStub("hli2");

        registerService(sttService);
        registerService(ksService);
        registerService(ttsService);
        registerService(hliStub);
        registerService(anotherHLIStub);

        hliStub.setExceptionExpected(true);

        voiceManager.startDialog(voiceManager.getDialogContextBuilder().withSource(source).withSink(sink)
                .withKS(ksService).withSTT(sttService).withTTS(ttsService).withHLIs(List.of(hliStub, anotherHLIStub))
                .withLocale(Locale.ENGLISH).withKeyword("word").build());

        assertTrue(ksService.isWordSpotted());
        assertTrue(sttService.isRecognized());
        assertThat(hliStub.getQuestion(), is("Recognized text"));
        assertThat(anotherHLIStub.getQuestion(), is("Recognized text"));
        assertThat(anotherHLIStub.getAnswer(), is("Interpreted text"));
        assertThat(ttsService.getSynthesized(), is("Interpreted text"));
        assertTrue(sink.getIsStreamProcessed());

        voiceManager.stopDialog(source);
    }

    @Test
    public void startDialogWithMultipleHLIsAndVerifyThatAnUnrecoverableInterpretationExceptionReturnsFast() {
        sttService = new STTServiceStub();
        ksService = new KSServiceStub();
        hliStub = new HumanLanguageInterpreterStub("hli1");
        var anotherHLIStub = new HumanLanguageInterpreterStub("hli2");

        registerService(sttService);
        registerService(ksService);
        registerService(ttsService);
        registerService(hliStub);
        registerService(anotherHLIStub);

        hliStub.setUnrecoverableExceptionExpected(true);

        voiceManager.startDialog(voiceManager.getDialogContextBuilder().withSource(source).withSink(sink)
                .withKS(ksService).withSTT(sttService).withTTS(ttsService).withHLIs(List.of(hliStub, anotherHLIStub))
                .withLocale(Locale.ENGLISH).withKeyword("word").build());

        assertTrue(ksService.isWordSpotted());
        assertTrue(sttService.isRecognized());
        assertThat(hliStub.getQuestion(), is("Recognized text"));
        assertThat(anotherHLIStub.getQuestion(), is(""));
        assertThat(ttsService.getSynthesized(), is("unrecoverable interpretation exception"));
        assertTrue(sink.getIsStreamProcessed());

        voiceManager.stopDialog(source);
    }

    @Test
    public void startKeywordSpottingDialogWithTheDefaultServices() throws IOException {
        sttService = new STTServiceStub();
        ksService = new KSServiceStub();
        hliStub = new HumanLanguageInterpreterStub();
        registerService(sttService);
        registerService(ksService);
        registerService(ttsService);
        registerService(hliStub);
        Dictionary<String, Object> config = new Hashtable<>();
        config.put(CONFIG_KEYWORD, "word");
        config.put(CONFIG_DEFAULT_STT, sttService.getId());
        config.put(CONFIG_DEFAULT_KS, ksService.getId());
        config.put(CONFIG_DEFAULT_HLI, hliStub.getId());
        config.put(CONFIG_DEFAULT_VOICE, voice.getUID());
        ConfigurationAdmin configAdmin = super.getService(ConfigurationAdmin.class);
        configAdmin.getConfiguration(VoiceConfigurationConstants.CONFIGURATION_PID).update(config);
        // seeing the keyword proves the configuration was applied, since it has no fallback value
        waitForAssert(() -> {
            try {
                assertThat(voiceManager.getDialogContextBuilder().build().keyword(), is("word"));
            } catch (IllegalStateException e) {
                // the default services are missing until the configuration is applied
                throw new AssertionError(e);
            }
        });
        AudioDialogProvider dialogProvider = getService(AudioDialogProvider.class);
        assertNotNull(dialogProvider);

        AtomicBoolean onAbortCalled = new AtomicBoolean();
        assertTrue(dialogProvider.startKeywordSpottingDialog(sink, source, null, null, () -> onAbortCalled.set(true)));

        assertTrue(ksService.isWordSpotted());
        assertTrue(sttService.isRecognized());
        assertThat(hliStub.getAnswer(), is("Interpreted text"));
        assertThat(ttsService.getSynthesized(), is("Interpreted text"));
        assertFalse(onAbortCalled.get());
        voiceManager.stopDialog(source);
        assertTrue(ksService.isAborted());
        assertTrue(onAbortCalled.get());
    }

    @Test
    public void triggeredDialogReportsIdleAfterEachInteraction() throws IOException {
        sttService = new STTServiceStub();
        hliStub = new HumanLanguageInterpreterStub();
        registerService(sttService);
        registerService(ttsService);
        registerService(hliStub);
        Dictionary<String, Object> config = new Hashtable<>();
        config.put(CONFIG_KEYWORD, "word");
        config.put(CONFIG_DEFAULT_STT, sttService.getId());
        config.put(CONFIG_DEFAULT_HLI, hliStub.getId());
        config.put(CONFIG_DEFAULT_VOICE, voice.getUID());
        ConfigurationAdmin configAdmin = super.getService(ConfigurationAdmin.class);
        configAdmin.getConfiguration(VoiceConfigurationConstants.CONFIGURATION_PID).update(config);
        // seeing the keyword proves the configuration was applied, since it has no fallback value
        waitForAssert(() -> {
            try {
                assertThat(voiceManager.getDialogContextBuilder().build().keyword(), is("word"));
            } catch (IllegalStateException e) {
                // the default services are missing until the configuration is applied
                throw new AssertionError(e);
            }
        });
        AudioDialogProvider dialogProvider = getService(AudioDialogProvider.class);
        assertNotNull(dialogProvider);

        AtomicInteger idleCount = new AtomicInteger();
        Runnable trigger = dialogProvider.startDialog(sink, source, null, null, null, idleCount::incrementAndGet);
        assertNotNull(trigger);
        assertThat(idleCount.get(), is(0));

        trigger.run();
        waitForAssert(() -> assertThat(idleCount.get(), is(1)));
        assertTrue(sttService.isRecognized());
        assertThat(ttsService.getSynthesized(), is("Interpreted text"));

        trigger.run();
        waitForAssert(() -> assertThat(idleCount.get(), is(2)));

        voiceManager.stopDialog(source);
        assertThat(idleCount.get(), is(2));
    }

    @Test
    public void keywordSpottingDialogNeedsAKeywordSpotter() {
        sttService = new STTServiceStub();
        hliStub = new HumanLanguageInterpreterStub();
        registerService(sttService);
        registerService(hliStub);
        AudioDialogProvider dialogProvider = getService(AudioDialogProvider.class);
        assertNotNull(dialogProvider);

        assertThrows(IllegalStateException.class,
                () -> dialogProvider.startKeywordSpottingDialog(sink, source, null, null, null));
    }

    @Test
    public void startDialogWithoutPassingAnyParameters() throws Exception {
        sttService = new STTServiceStub();
        ksService = new KSServiceStub();
        hliStub = new HumanLanguageInterpreterStub();

        registerService(sttService);
        registerService(ksService);
        registerService(ttsService);
        registerService(hliStub);

        Dictionary<String, Object> config = new Hashtable<>();
        config.put(CONFIG_KEYWORD, "word");
        config.put(CONFIG_DEFAULT_STT, sttService.getId());
        config.put(CONFIG_DEFAULT_KS, ksService.getId());
        config.put(CONFIG_DEFAULT_HLI, hliStub.getId());
        config.put(CONFIG_DEFAULT_VOICE, voice.getUID());

        ConfigurationAdmin configAdmin = super.getService(ConfigurationAdmin.class);
        Configuration configuration = configAdmin.getConfiguration(VoiceConfigurationConstants.CONFIGURATION_PID);
        configuration.update(config);

        // Wait some time to be sure that the configuration will be updated
        Thread.sleep(2000);

        DialogContext context = voiceManager.getDialogContextBuilder().build();
        voiceManager.startDialog(context);

        assertThat(voiceManager.getLastDialogContext(), is(context));
        assertTrue(ksService.isWordSpotted());
        assertTrue(sttService.isRecognized());
        assertThat(hliStub.getQuestion(), is("Recognized text"));
        assertThat(hliStub.getAnswer(), is("Interpreted text"));
        assertThat(ttsService.getSynthesized(), is("Interpreted text"));
        assertTrue(sink.getIsStreamProcessed());

        voiceManager.stopDialog((AudioSource) null);

        assertTrue(ksService.isAborted());
    }

    @Test
    public void verifyThatOnlyOneDialogPerSourceIsPossible() {
        sttService = new STTServiceStub();
        ksService = new KSServiceStub();
        hliStub = new HumanLanguageInterpreterStub();

        registerService(sttService);
        registerService(ksService);
        registerService(ttsService);
        registerService(hliStub);

        voiceManager.startDialog(voiceManager.getDialogContextBuilder().withSource(source).withSink(sink)
                .withKS(ksService).withSTT(sttService).withTTS(ttsService).withHLI(hliStub).withLocale(Locale.ENGLISH)
                .withKeyword("word").build());

        assertTrue(ksService.isWordSpotted());

        assertThrows(IllegalStateException.class,
                () -> voiceManager.startDialog(voiceManager.getDialogContextBuilder().withSource(source).withSink(sink)
                        .withKS(ksService).withSTT(sttService).withTTS(ttsService).withHLI(hliStub)
                        .withLocale(Locale.ENGLISH).withKeyword("word").build()));

        voiceManager.stopDialog(source);

        assertTrue(ksService.isAborted());

        assertThrows(IllegalStateException.class, () -> voiceManager.stopDialog(source));
    }

    @Test
    public void getPreferredVoiceOfAvailableTTSService() {
        Voice voice = voiceManager.getPreferredVoice(ttsService.getAvailableVoices());
        assertNotNull(voice);
    }

    @Test
    public void getPreferredVoiceOfEmptySet() {
        Voice voice = voiceManager.getPreferredVoice(Set.of());
        assertNull(voice);
    }

    @Test
    public void registerDialog() throws IOException, InterruptedException {
        // register services
        sttService = new STTServiceStub();
        ksService = new KSServiceStub();
        hliStub = new HumanLanguageInterpreterStub();
        registerService(sttService);
        registerService(ksService);
        registerService(ttsService);
        registerService(hliStub);
        // configure
        Dictionary<String, Object> config = new Hashtable<>();
        config.put(CONFIG_KEYWORD, "word");
        config.put(CONFIG_DEFAULT_STT, sttService.getId());
        config.put(CONFIG_DEFAULT_KS, ksService.getId());
        config.put(CONFIG_DEFAULT_HLI, hliStub.getId());
        config.put(CONFIG_DEFAULT_VOICE, voice.getUID());
        ConfigurationAdmin configAdmin = super.getService(ConfigurationAdmin.class);
        Configuration configuration = configAdmin.getConfiguration(VoiceConfigurationConstants.CONFIGURATION_PID);
        configuration.update(config);
        // Wait some time to be sure that the configuration will be updated
        Thread.sleep(2000);
        // Add a dialog registration
        var dialogRegistration = new DialogRegistration(source.getId(), sink.getId());
        dialogRegistration.conversationId = "registered-dialog-conversation";
        voiceManager.registerDialog(dialogRegistration);
        // Wait some time to be sure dialog build has been fired and check dialog has been started
        Thread.sleep(6000);
        // Assert registration is available and running
        var registrations = voiceManager.getDialogRegistrations();
        assertThat(registrations.size(), is(1));
        assertTrue(registrations.stream().findAny().map(r -> r.running).orElse(false));
        // Assert dialog has been stated
        assertTrue(ksService.isWordSpotted());
        assertTrue(sttService.isRecognized());
        assertThat(hliStub.getQuestion(), is("Recognized text"));
        assertThat(hliStub.getAnswer(), is("Interpreted text"));
        assertThat(ttsService.getSynthesized(), is("Interpreted text"));
        assertTrue(sink.getIsStreamProcessed());
        var conversationManager = getService(org.openhab.core.assistant.conversation.ConversationManager.class);
        assertNotNull(conversationManager, "ConversationManager service should be available");
        var conversation = Objects
                .requireNonNull(conversationManager.getConversation("registered-dialog-conversation", null, true));
        assertThat(conversation.getMessages().size(), is(2));
        assertThat(conversation.getMessages().get(0).role(), is(ConversationRole.USER));
        assertThat(conversation.getMessages().get(0).content(), is("Recognized text"));
        assertThat(conversation.getMessages().get(1).role(), is(ConversationRole.OPENHAB));
        assertThat(conversation.getMessages().get(1).content(), is("Interpreted text"));
        // Remove the dialog registration
        voiceManager.unregisterDialog(dialogRegistration);
        // Assert dialog has been stopped
        assertTrue(ksService.isAborted());
    }

    @Test
    public void testSystemPromptEnrichment() throws Exception {
        ItemRegistry itemRegistry = getService(ItemRegistry.class);
        assertNotNull(itemRegistry);

        // Add a test item
        SwitchItem testItem = new SwitchItem("TestSwitch");
        testItem.setLabel("Test Switch Label");

        // Setup a custom HumanLanguageInterpreter to capture InterpreterContext
        final String[] capturedPrompt = new String[1];
        HumanLanguageInterpreter customHli = new HumanLanguageInterpreter() {
            @Override
            public String getId() {
                return "customHli";
            }

            @Override
            public String getLabel(@Nullable Locale locale) {
                return "Custom HLI";
            }

            @Override
            public String interpret(Locale locale, String text) throws InterpretationException {
                return "Interpreted";
            }

            @Override
            public String interpret(Locale locale, InterpreterContext interpreterContext)
                    throws InterpretationException {
                capturedPrompt[0] = interpreterContext.systemPrompt();
                return "Interpreted Context";
            }

            @Override
            public @Nullable String getGrammar(Locale locale, String format) {
                return null;
            }

            @Override
            public Set<Locale> getSupportedLocales() {
                return Set.of(Locale.ENGLISH);
            }

            @Override
            public Set<String> getSupportedGrammarFormats() {
                return Set.of();
            }
        };

        try {
            itemRegistry.add(testItem);
            registerService(customHli);
            // Configure VoiceManager configuration to use this HLI and have a base system prompt
            Dictionary<String, Object> config = new Hashtable<>();
            config.put("defaultHLI", "customHli");
            config.put("systemPrompt", "You are an assistant.");
            ConfigurationAdmin configAdmin = super.getService(ConfigurationAdmin.class);
            Configuration configuration = configAdmin.getConfiguration(VoiceConfigurationConstants.CONFIGURATION_PID);
            configuration.update(config);

            // Wait until the configuration update is effective
            waitForAssert(() -> {
                try {
                    voiceManager.interpret("hello", new InterpretationArguments("customHli", "", "", "", null));
                } catch (InterpretationException e) {
                    throw new AssertionError(e);
                }
                assertNotNull(capturedPrompt[0]);
                assertTrue(capturedPrompt[0].contains("You are an assistant."));
                assertTrue(capturedPrompt[0].contains("Available items:"));
                assertTrue(capturedPrompt[0].contains("TestSwitch"));
                assertTrue(capturedPrompt[0].contains("Test Switch Label"));
            });
        } finally {
            // Clean up item and service
            itemRegistry.remove("TestSwitch");
        }
    }

    @Test
    public void testPromptListsOnlySemanticItemsAndOffersFindItems() throws Exception {
        ItemRegistry itemRegistry = getService(ItemRegistry.class);
        assertNotNull(itemRegistry);

        SwitchItem semanticItem = new SwitchItem("SemanticLamp");
        semanticItem.addTag("Switch");
        SwitchItem helperItem = new SwitchItem("HelperSwitch");

        final String[] capturedPrompt = new String[1];
        final List<String> capturedTools = new ArrayList<>();
        HumanLanguageInterpreter customHli = new HumanLanguageInterpreter() {
            @Override
            public String getId() {
                return "promptHli";
            }

            @Override
            public String getLabel(@Nullable Locale locale) {
                return "Prompt HLI";
            }

            @Override
            public String interpret(Locale locale, String text) throws InterpretationException {
                return "Interpreted";
            }

            @Override
            public String interpret(Locale locale, InterpreterContext interpreterContext)
                    throws InterpretationException {
                capturedPrompt[0] = interpreterContext.systemPrompt();
                capturedTools.clear();
                interpreterContext.tools().forEach(tool -> capturedTools.add(tool.getUID()));
                return "Interpreted Context";
            }

            @Override
            public @Nullable String getGrammar(Locale locale, String format) {
                return null;
            }

            @Override
            public Set<Locale> getSupportedLocales() {
                return Set.of(Locale.ENGLISH);
            }

            @Override
            public Set<String> getSupportedGrammarFormats() {
                return Set.of();
            }
        };

        try {
            itemRegistry.add(semanticItem);
            itemRegistry.add(helperItem);
            registerService(customHli);
            ConfigurationAdmin configAdmin = super.getService(ConfigurationAdmin.class);
            Configuration configuration = configAdmin.getConfiguration(VoiceConfigurationConstants.CONFIGURATION_PID);

            Dictionary<String, Object> config = new Hashtable<>();
            config.put("defaultHLI", "promptHli");
            config.put("systemPrompt", "You are an assistant.");
            config.put(VoiceConfigurationConstants.CONFIG_PROMPT_ITEMS,
                    VoiceConfigurationConstants.PROMPT_ITEMS_SEMANTIC);
            configuration.update(config);

            waitForAssert(() -> {
                interpretWithAllTools();
                assertNotNull(capturedPrompt[0]);
                assertTrue(capturedPrompt[0].contains("SemanticLamp"));
                assertFalse(capturedPrompt[0].contains("HelperSwitch"));
                assertTrue(capturedPrompt[0].contains(FindItemsLLMTool.ID));
                assertTrue(capturedTools.contains(FindItemsLLMTool.ID));
            });

            config.put(VoiceConfigurationConstants.CONFIG_PROMPT_ITEMS, VoiceConfigurationConstants.PROMPT_ITEMS_ALL);
            configuration.update(config);

            waitForAssert(() -> {
                interpretWithAllTools();
                assertTrue(capturedPrompt[0].contains("SemanticLamp"));
                assertTrue(capturedPrompt[0].contains("HelperSwitch"));
                assertFalse(capturedPrompt[0].contains(FindItemsLLMTool.ID));
                assertFalse(capturedTools.contains(FindItemsLLMTool.ID));
                assertFalse(capturedTools.isEmpty());
            });
        } finally {
            itemRegistry.remove("SemanticLamp");
            itemRegistry.remove("HelperSwitch");
        }
    }

    @Test
    public void interpretSomethingWithDefaultHliChainFallsBackToNextInterpreter() throws Exception {
        HumanLanguageInterpreterStub failingHli = new HumanLanguageInterpreterStub("failingHli");
        failingHli.setExceptionExpected(true);
        HumanLanguageInterpreterStub answeringHli = new HumanLanguageInterpreterStub("answeringHli");
        registerService(failingHli);
        registerService(answeringHli);

        Dictionary<String, Object> voiceConfig = new Hashtable<>();
        voiceConfig.put("defaultHLI", "failingHli,answeringHli");
        ConfigurationAdmin configAdmin = super.getService(ConfigurationAdmin.class);
        Configuration configuration = configAdmin.getConfiguration(VoiceConfigurationConstants.CONFIGURATION_PID);
        configuration.update(voiceConfig);

        waitForAssert(() -> assertThat(voiceManager.getDefaultHLIs(), is(List.of(failingHli, answeringHli))));
        assertThat(voiceManager.interpret("something"), is("Interpreted text"));
        assertThat(failingHli.getQuestion(), is("something"));
        assertThat(answeringHli.getQuestion(), is("something"));
    }

    private void interpretWithAllTools() {
        try {
            voiceManager.interpret("hello", new InterpretationArguments("promptHli", "", "*", "", null));
        } catch (InterpretationException e) {
            throw new AssertionError(e);
        }
    }
}
