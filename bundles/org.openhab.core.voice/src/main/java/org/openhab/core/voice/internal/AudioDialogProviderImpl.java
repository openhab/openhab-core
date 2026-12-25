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

import java.util.Locale;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.audio.AudioDialogProvider;
import org.openhab.core.audio.AudioFormat;
import org.openhab.core.audio.AudioSink;
import org.openhab.core.audio.AudioSource;
import org.openhab.core.audio.AudioStream;
import org.openhab.core.voice.VoiceManager;
import org.openhab.core.voice.dialog.DialogListener;
import org.openhab.core.voice.dialog.trigger.BasicDTService;
import org.openhab.core.voice.dialog.trigger.DTListener;
import org.openhab.core.voice.dialog.trigger.DTServiceHandle;
import org.openhab.core.voice.dialog.trigger.DTTriggeredEvent;
import org.openhab.core.voice.dialog.trigger.ks.KSException;
import org.openhab.core.voice.dialog.trigger.ks.KSListener;
import org.openhab.core.voice.dialog.trigger.ks.KSService;
import org.openhab.core.voice.dialog.trigger.ks.KSServiceHandle;
import org.openhab.core.voice.text.interpreter.llm.LLMToolRegistry;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * Allows the audio bundle to register a dialog that can be triggered programmatically or by the default keyword
 * spotter.
 *
 * @author Miguel Álvarez - Initial contribution
 * @author Dan Cunningham - Keyword spotting dialogs
 */
@Component(service = AudioDialogProvider.class)
@NonNullByDefault
public class AudioDialogProviderImpl implements AudioDialogProvider {
    private final VoiceManager voiceManager;
    private final LLMToolRegistry llmToolRegistry;

    @Activate
    public AudioDialogProviderImpl(@Reference VoiceManager voiceManager, @Reference LLMToolRegistry llmToolRegistry) {
        this.voiceManager = voiceManager;
        this.llmToolRegistry = llmToolRegistry;
    }

    @Override
    public @Nullable Runnable startDialog(AudioSink audioSink, AudioSource audioSource, @Nullable String locationItem,
            @Nullable String listeningItem, @Nullable Runnable onAbort) {
        return startDialog(audioSink, audioSource, locationItem, listeningItem, onAbort, null);
    }

    @Override
    public @Nullable Runnable startDialog(AudioSink audioSink, AudioSource audioSource, @Nullable String locationItem,
            @Nullable String listeningItem, @Nullable Runnable onAbort, @Nullable Runnable onIdle) {
        TriggerService triggerService = new TriggerService(onAbort);
        DTServiceHandle handle = voiceManager.startDialog( //
                voiceManager.getDialogContextBuilder() //
                        .withSource(audioSource) //
                        .withSink(audioSink) //
                        .withLocationItem(locationItem) //
                        .withListeningItem(listeningItem) //
                        .withDT(triggerService) //
                        .withLLMTools(llmToolRegistry.getAll()) //
                        .withListener(new CallbackListener(onIdle)) //
                        .build() //
        );
        return handle != null ? triggerService::trigger : null;
    }

    @Override
    public boolean startKeywordSpottingDialog(AudioSink audioSink, AudioSource audioSource,
            @Nullable String locationItem, @Nullable String listeningItem, @Nullable Runnable onAbort) {
        return startKeywordSpottingDialog(audioSink, audioSource, locationItem, listeningItem, onAbort, null);
    }

    @Override
    public boolean startKeywordSpottingDialog(AudioSink audioSink, AudioSource audioSource,
            @Nullable String locationItem, @Nullable String listeningItem, @Nullable Runnable onAbort,
            @Nullable Runnable onIdle) {
        KSService ks = voiceManager.getKS();
        // the builder starts with the default magic word
        return voiceManager.startDialog( //
                voiceManager.getDialogContextBuilder() //
                        .withSource(audioSource) //
                        .withSink(audioSink) //
                        .withLocationItem(locationItem) //
                        .withListeningItem(listeningItem) //
                        .withKS(ks != null ? new AbortNotifyingKSService(ks, onAbort) : null) //
                        .withListener(new CallbackListener(onIdle)) //
                        .build() //
        ) != null;
    }

    /**
     * Passes the dialog's events to callbacks.
     */
    private record CallbackListener(@Nullable Runnable idleCallback) implements DialogListener {
        @Override
        public void onIdle() {
            Runnable callback = idleCallback;
            if (callback != null) {
                callback.run();
            }
        }
    }

    private static class TriggerService implements BasicDTService {
        @Nullable
        Runnable onAbort;
        private volatile @Nullable TriggerServiceHandle handle;

        public TriggerService(@Nullable Runnable onAbort) {
            this.onAbort = onAbort;
        }

        @Override
        public DTServiceHandle registerListener(DTListener dtListener) {
            TriggerServiceHandle handle = new TriggerServiceHandle(dtListener, onAbort);
            this.handle = handle;
            return handle;
        }

        /**
         * Triggers the dialog that registered its listener.
         */
        public void trigger() {
            TriggerServiceHandle handle = this.handle;
            if (handle != null) {
                handle.trigger();
            }
        }

        @Override
        public String getId() {
            return "audiodialog::anonymous::trigger";
        }

        @Override
        public String getLabel(@Nullable Locale locale) {
            // never shown
            return "Anonymous";
        }
    }

    /**
     * Wraps a keyword spotter to run {@code onAbort} when the dialog stops.
     */
    private static class AbortNotifyingKSService implements KSService {
        private final KSService ks;
        private final @Nullable Runnable onAbort;

        AbortNotifyingKSService(KSService ks, @Nullable Runnable onAbort) {
            this.ks = ks;
            this.onAbort = onAbort;
        }

        @Override
        public String getId() {
            return ks.getId();
        }

        @Override
        public String getLabel(@Nullable Locale locale) {
            return ks.getLabel(locale);
        }

        @Override
        public Set<Locale> getSupportedLocales() {
            return ks.getSupportedLocales();
        }

        @Override
        public Set<AudioFormat> getSupportedFormats() {
            return ks.getSupportedFormats();
        }

        @Override
        public KSServiceHandle spot(KSListener ksListener, AudioStream audioStream, Locale locale, String keyword)
                throws KSException {
            KSServiceHandle handle = ks.spot(ksListener, audioStream, locale, keyword);
            return new KSServiceHandle() {
                @Override
                public void abort() {
                    handle.abort();
                    Runnable onAbort = AbortNotifyingKSService.this.onAbort;
                    if (onAbort != null) {
                        onAbort.run();
                    }
                }
            };
        }
    }

    private static class TriggerServiceHandle implements DTServiceHandle {
        private final DTListener dtListener;
        private @Nullable Runnable abortCallback;

        public TriggerServiceHandle(DTListener dtListener, @Nullable Runnable abortCallback) {
            this.dtListener = dtListener;
            this.abortCallback = abortCallback;
        }

        public void trigger() {
            dtListener.dtEventReceived(new DTTriggeredEvent());
        }

        @Override
        public void abort() {
            var abortCallback = this.abortCallback;
            if (abortCallback != null) {
                abortCallback.run();
                this.abortCallback = null;
            }
        }
    }
}
