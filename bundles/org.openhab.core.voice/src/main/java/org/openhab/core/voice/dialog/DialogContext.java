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
package org.openhab.core.voice.dialog;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.audio.AudioSink;
import org.openhab.core.audio.AudioSource;
import org.openhab.core.voice.dialog.trigger.DTService;
import org.openhab.core.voice.dialog.trigger.ks.KSService;
import org.openhab.core.voice.stt.STTService;
import org.openhab.core.voice.text.HumanLanguageInterpreter;
import org.openhab.core.voice.text.conversation.Conversation;
import org.openhab.core.voice.text.interpreter.llm.LLMTool;
import org.openhab.core.voice.tts.TTSService;
import org.openhab.core.voice.tts.Voice;

/**
 * Describes dialog configured services and options.
 *
 * @author Miguel Álvarez - Initial contribution
 */
@NonNullByDefault
public record DialogContext(@Nullable DialogListener listener, @Nullable DTService dt, @Nullable String keyword,
        STTService stt, TTSService tts, @Nullable Voice voice, List<HumanLanguageInterpreter> hlis, AudioSource source,
        AudioSink sink, Locale locale, @Nullable String dialogGroup, @Nullable String locationItem,
        @Nullable String listeningItem, @Nullable String listeningMelody, Conversation conversation,
        Collection<LLMTool> llmTools, @Nullable String systemPrompt) {

    /**
     * Builder for {@link DialogContext}
     * Allows to describe a dialog context without requiring the involved services to be loaded
     */
    public static class Builder {
        // services
        private @Nullable AudioSource source;
        private @Nullable AudioSink sink;
        private @Nullable DTService dt;
        private @Nullable STTService stt;
        private @Nullable TTSService tts;
        private @Nullable Voice voice;
        private List<HumanLanguageInterpreter> hlis = List.of();
        private Collection<LLMTool> llmTools = List.of();
        // state
        private Conversation conversation = new Conversation("", null, Clock.systemUTC());
        // options
        private @Nullable String dialogGroup;
        private @Nullable String locationItem;
        private @Nullable String listeningItem;
        private @Nullable String listeningMelody;
        private String keyword;
        private Locale locale;
        private @Nullable String systemPrompt;
        private @Nullable DialogListener listener;

        public Builder(String keyword, Locale locale) {
            this.keyword = keyword;
            this.locale = locale;
        }

        /**
         * Sets the listener for the events of the dialog started with this context.
         * <p>
         * Only dialogs started with {@link org.openhab.core.voice.VoiceManager#startDialog(DialogContext)} support a
         * listener. {@link org.openhab.core.voice.VoiceManager#listenAndAnswer(DialogContext)} does not, so the
         * listener may not be notified there.
         *
         * @param listener the listener, or null for none
         * @return this builder
         */
        public Builder withListener(@Nullable DialogListener listener) {
            this.listener = listener;
            return this;
        }

        public Builder withSource(@Nullable AudioSource source) {
            this.source = source;
            return this;
        }

        public Builder withSink(@Nullable AudioSink sink) {
            this.sink = sink;
            return this;
        }

        public Builder withKS(@Nullable KSService service) {
            if (service != null) {
                this.dt = service;
            }
            return this;
        }

        public Builder withDT(@Nullable DTService service) {
            if (service != null) {
                this.dt = service;
            }
            return this;
        }

        public Builder withSTT(@Nullable STTService service) {
            if (service != null) {
                this.stt = service;
            }
            return this;
        }

        public Builder withTTS(@Nullable TTSService service) {
            if (service != null) {
                this.tts = service;
            }
            return this;
        }

        public Builder withHLI(@Nullable HumanLanguageInterpreter service) {
            if (service != null) {
                this.hlis = List.of(service);
            }
            return this;
        }

        public Builder withHLIs(Collection<HumanLanguageInterpreter> services) {
            return withHLIs(new ArrayList<>(services));
        }

        public Builder withHLIs(List<HumanLanguageInterpreter> services) {
            if (!services.isEmpty()) {
                this.hlis = services;
            }
            return this;
        }

        public Builder withKeyword(@Nullable String keyword) {
            if (keyword != null && !keyword.isBlank()) {
                this.keyword = keyword;
            }
            return this;
        }

        public Builder withVoice(@Nullable Voice voice) {
            if (voice != null) {
                this.voice = voice;
            }
            return this;
        }

        public Builder withConversation(@Nullable Conversation conversation) {
            if (conversation != null) {
                this.conversation = conversation;
            }
            return this;
        }

        public Builder withLLMTools(Collection<LLMTool> llmTools) {
            this.llmTools = llmTools;
            return this;
        }

        public Builder withDialogGroup(@Nullable String dialogGroup) {
            if (dialogGroup != null) {
                this.dialogGroup = dialogGroup.isBlank() ? null : dialogGroup;
            }
            return this;
        }

        public Builder withLocationItem(@Nullable String locationItem) {
            if (locationItem != null) {
                this.locationItem = locationItem;
            }
            return this;
        }

        public Builder withListeningItem(@Nullable String listeningItem) {
            if (listeningItem != null) {
                this.listeningItem = listeningItem;
            }
            return this;
        }

        public Builder withMelody(@Nullable String listeningMelody) {
            if (listeningMelody != null) {
                this.listeningMelody = listeningMelody;
            }
            return this;
        }

        public Builder withLocale(@Nullable Locale locale) {
            if (locale != null) {
                this.locale = locale;
            }
            return this;
        }

        public Builder withSystemPrompt(@Nullable String systemPrompt) {
            if (systemPrompt != null) {
                this.systemPrompt = systemPrompt;
            }
            return this;
        }

        /**
         * Creates a new {@link DialogContext}
         *
         * @return a {@link DialogContext} with the configured components and options
         * @throws IllegalStateException if a required dialog component is missing
         */
        public DialogContext build() throws IllegalStateException {
            DTService dtService = dt;
            STTService sttService = stt;
            TTSService ttsService = tts;
            List<HumanLanguageInterpreter> hliServices = hlis;
            AudioSource audioSource = source;
            AudioSink audioSink = sink;
            if (sttService == null || ttsService == null || hliServices.isEmpty() || audioSource == null
                    || audioSink == null) {
                List<String> errors = new ArrayList<>();
                if (sttService == null) {
                    errors.add("missing stt service");
                }
                if (ttsService == null) {
                    errors.add("missing tts service");
                }
                if (hliServices.isEmpty()) {
                    errors.add("missing interpreters");
                }
                if (audioSource == null) {
                    errors.add("missing audio source");
                }
                if (audioSink == null) {
                    errors.add("missing audio sink");
                }
                throw new IllegalStateException("Cannot build dialog context: " + String.join(", ", errors) + ".");
            } else {
                return new DialogContext(listener, dtService, keyword, sttService, ttsService, voice, hliServices,
                        audioSource, audioSink, locale, dialogGroup, locationItem, listeningItem, listeningMelody,
                        conversation, llmTools, systemPrompt);
            }
        }
    }
}
