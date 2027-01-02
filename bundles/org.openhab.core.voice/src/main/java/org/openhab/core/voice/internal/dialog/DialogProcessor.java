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
package org.openhab.core.voice.internal.dialog;

import java.time.Duration;
import java.util.HashSet;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.assistant.interpreter.InterpretationException;
import org.openhab.core.assistant.interpreter.InterpretationExecutor;
import org.openhab.core.common.ThreadPoolManager;
import org.openhab.core.voice.dialog.DialogContext;
import org.openhab.core.voice.dialog.DialogListener;
import org.openhab.core.voice.dialog.trigger.DTErrorEvent;
import org.openhab.core.voice.dialog.trigger.DTEvent;
import org.openhab.core.voice.dialog.trigger.DTException;
import org.openhab.core.voice.dialog.trigger.DTServiceHandle;
import org.openhab.core.voice.dialog.trigger.DTTriggeredEvent;
import org.openhab.core.voice.dialog.trigger.ks.KSEvent;
import org.openhab.core.voice.dialog.trigger.ks.KSListener;
import org.openhab.core.voice.dialog.trigger.ks.KSpottedEvent;
import org.openhab.core.voice.internal.VoiceI18nProvider;
import org.openhab.core.voice.internal.tts.SpeechSynthesizer;
import org.openhab.core.voice.stt.RecognitionStartEvent;
import org.openhab.core.voice.stt.RecognitionStopEvent;
import org.openhab.core.voice.stt.STTEvent;
import org.openhab.core.voice.stt.STTException;
import org.openhab.core.voice.stt.STTListener;
import org.openhab.core.voice.stt.SpeechRecognitionErrorEvent;
import org.openhab.core.voice.stt.SpeechRecognitionEvent;
import org.openhab.core.voice.tts.TTSException;
import org.openhab.core.voice.tts.Voice;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Handles a dialog with the user as a pure state machine orchestrating trigger listening, speech recognition,
 * human language interpretation, and speech synthesis.
 * <p>
 * The processor operates through the following states:
 * <ul>
 * <li>{@link DialogState#IDLE}: The initial state and the resting state for one-shot (simple) dialogs. Also reached
 * when the dialog is explicitly stopped.</li>
 * <li>{@link DialogState#WAITING_FOR_TRIGGER}: Active state for persistent dialogs waiting for keyword spotting or
 * an external dialog trigger.</li>
 * <li>{@link DialogState#LISTENING}: Speech-to-text recognition is actively listening and streaming audio from the
 * audio source.</li>
 * <li>{@link DialogState#INTERPRETING}: Audio stream is closed; the recognized transcription text is being processed
 * by the {@link InterpretationExecutor} across configured human language interpreters and LLM tools.</li>
 * <li>{@link DialogState#SPEAKING}: The interpretation result or an error message is synthesized and played to the
 * audio sink via {@link SpeechSynthesizer}.</li>
 * </ul>
 * <p>
 * <b>State Transitions:</b>
 * 
 * <pre>
 *                 +---------------------+
 *                 |        IDLE         |&lt;--------------------------+
 *                 +---------------------+                           |
 *                    | (start)     | (startSimpleDialog)            |
 *                    v             v                                |
 *   +---------------------+   +---------------------+               |
 *   | WAITING_FOR_TRIGGER |   |      LISTENING      |               |
 *   +---------------------+   +---------------------+               |
 *     ^        | (triggered)      ^             |                   |
 *     |        |                  |             |                   |
 *     |        +------------------+             | (STT recognized)  |
 *     |                                         v                   |
 *     |                               +---------------------+       |
 *     |                               |    INTERPRETING     |       |
 *     |                               +---------------------+       |
 *     |                                         | (interpreted)     |
 *     |                                         v                   |
 *     |                               +---------------------+       |
 *     |                               |      SPEAKING       |       |
 *     |                               +---------------------+       |
 *     |                                         |                   |
 *     |                                         v (finishDialog)    |
 *     |                                   [persistent?]             |
 *     |                                      /     \                |
 *     |                              yes    /       \  no           |
 *     +------------------------------------+         +--------------+
 * </pre>
 * 
 * With follow-up listening, a persistent dialog listens again once the answer has played, unless the command
 * couldn't be interpreted, and stops when nothing is heard or the follow-up limit is reached. The trigger is ignored
 * while the answer plays, and
 * starts a new interaction during a follow-up.
 * <p>
 * Any active state transitions immediately to {@link DialogState#IDLE} upon calling {@link #stop()}.
 *
 * @author Kai Kreuzer - Initial contribution
 * @author Yannick Schaus - Send commands to an item to indicate the keyword has been spotted
 * @author Christoph Weitkamp - Added getSupportedStreams() and UnsupportedAudioStreamException
 * @author Christoph Weitkamp - Added parameter to adjust the volume
 * @author Laurent Garnier - Added stop() + null annotations + resources releasing
 * @author Miguel Álvarez - Close audio streams + use RecognitionStartEvent
 * @author Miguel Álvarez - Use dialog context
 * @author Miguel Álvarez - Add sounds
 * @author Miguel Álvarez - Add dialog groups
 * @author Florian Hotze - Refactor into pure state machine
 * @author Dan Cunningham - Start speech recognition where the keyword ended
 * @author Dan Cunningham - Listen for a follow-up command after answering
 */
@NonNullByDefault
public class DialogProcessor {

    /**
     * States of the dialog state machine.
     */
    public enum DialogState {
        IDLE,
        WAITING_FOR_TRIGGER,
        LISTENING,
        INTERPRETING,
        SPEAKING
    }

    // for sinks that never report the end of playback
    static final long MAX_ANSWER_PLAYBACK_SECONDS = 60;
    // for sources that send no audio, which would otherwise hold the dialog group
    static final long MAX_FOLLOW_UP_SECONDS = 30;

    private final Logger logger = LoggerFactory.getLogger(DialogProcessor.class);

    private final DialogContext dialogContext;
    private final DialogAudioDriver audioDriver;
    private final DialogFeedbackService feedbackService;
    private final InterpretationExecutor interpretationExecutor;
    private final SpeechSynthesizer speechSynthesizer;
    private final VoiceI18nProvider i18nProvider;
    private final DialogCoordinator coordinator;
    private final ScheduledExecutorService scheduler;
    private final Executor dialogExecutor;

    private final KSListener ksListener = new KSListener() {
        @Override
        public void dtEventReceived(DTEvent dtEvent) {
            // a trigger ends a follow-up, since some sources stop sending audio once the answer has played
            if (dtEvent instanceof DTTriggeredEvent) {
                endFollowUpOnTrigger();
            }
            // Trigger and error events must only be processed when waiting for triggers so trailing callbacks from
            // aborted streams are discarded when stopped or during an ongoing dialog.
            if (stopped || state != DialogState.WAITING_FOR_TRIGGER) {
                logger.debug("Ignoring {} in state {}", dtEvent.getClass().getSimpleName(), state);
                return;
            }

            if (dtEvent instanceof DTTriggeredEvent) {
                logger.debug("{} event received", dtEvent.getClass().getSimpleName());
                try {
                    startSimpleDialog(dtEvent instanceof KSpottedEvent spotted ? spotted.getAudioAfterKeyword() : null);
                } catch (IllegalStateException e) {
                    logger.warn("{}", e.getMessage());
                }
            } else if (dtEvent instanceof DTErrorEvent dte) {
                logger.debug("{} event received", dte.getClass().getSimpleName());
                String text = i18nProvider.getFormattedText("error.ks-error", dialogContext.locale(), dte.getMessage());
                say(text);
            }
        }

        @Override
        public void ksEventReceived(KSEvent ksEvent) {
            dtEventReceived(ksEvent);
        }
    };

    /**
     * Tracks the lifecycle of an individual speech recognition episode.
     * <p>
     * Atomic cancellation and session invalidation are used to coordinate recognition callbacks with lifecycle
     * transitions:
     * <ul>
     * <li>{@link #stop()} must remain non-blocking so framework deactivation and dialog teardown complete
     * promptly without waiting on long-running interpretation, network, or LLM calls.</li>
     * <li>Locks must not be held across driver calls such as abort to avoid lock-inversion deadlocks with STT
     * audio streaming threads.</li>
     * <li>Dedicated session tokens allow trailing events from aborted streams (such as stream-closed errors) to be
     * correlated and discarded so they do not affect subsequent recognition attempts or stopped processors.</li>
     * </ul>
     */
    private class RecognitionSession implements STTListener {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private final AtomicBoolean terminalHandled = new AtomicBoolean(false);
        // follow-ups since the trigger, 0 for the dialog the trigger started
        private final int followUps;
        private volatile @Nullable ScheduledFuture<?> timeout;

        RecognitionSession(int followUps) {
            this.followUps = followUps;
        }

        boolean isFollowUp() {
            return followUps > 0;
        }

        void invalidate() {
            cancelled.set(true);
            ScheduledFuture<?> timeout = this.timeout;
            if (timeout != null) {
                timeout.cancel(false);
            }
        }

        /**
         * Sets the timeout that ends this session, cancelling the previous one.
         */
        void setTimeout(ScheduledFuture<?> timeout) {
            ScheduledFuture<?> previous = this.timeout;
            this.timeout = timeout;
            if (previous != null) {
                previous.cancel(false);
            }
            // the session may have been invalidated before the timeout was stored
            if (isCancelled()) {
                timeout.cancel(false);
            }
        }

        boolean isCancelled() {
            return cancelled.get();
        }

        @Override
        public void sttEventReceived(STTEvent sttEvent) {
            if (isCancelled()) {
                logger.debug("Ignoring STT event {} for cancelled session", sttEvent.getClass().getSimpleName());
                return;
            }

            switch (sttEvent) {
                case SpeechRecognitionEvent sre -> {
                    if (!terminalHandled.compareAndSet(false, true)) {
                        return;
                    }
                    logger.debug("SpeechRecognitionEvent event received");
                    String question = sre.getTranscript();
                    logger.debug("Text recognized: {}", question);
                    // finishDialog ignores sessions that are no longer current, so it is safe on every path except
                    // the follow-up, which keeps the dialog group and finishes the dialog itself
                    boolean followUp = false;
                    try {
                        try {
                            audioDriver.stopRecognition(this);
                        } finally {
                            feedbackService.setListening(false);
                        }
                        if (!transitionSession(this, DialogState.INTERPRETING)) {
                            logger.debug("Recognition session was cancelled before interpretation, discarding result");
                            return;
                        }
                        coordinator.onBeforeDialogInterpretation(dialogContext);

                        String answer;
                        boolean interpreted = true;
                        try {
                            answer = interpretationExecutor.interpret(question, dialogContext.hlis(),
                                    dialogContext.conversation(), dialogContext.llmTools(), dialogContext.locale(),
                                    dialogContext.locationItem(), dialogContext.systemPrompt());
                        } catch (InterpretationException e) {
                            answer = e.getMessage() != null ? e.getMessage() : "Unexpected error";
                            interpreted = false;
                        }

                        if (!transitionSession(this, DialogState.SPEAKING)) {
                            logger.debug("Recognition session was cancelled during interpretation, discarding result");
                            return;
                        }
                        // so background talk doesn't keep the follow-up going
                        if (interpreted && triggerStarted && coordinator.shouldListenForFollowUp(dialogContext)
                                && hasFollowUpLeft(followUps)) {
                            sayThenListenForFollowUp(this, answer);
                            followUp = true;
                        } else {
                            say(answer);
                        }
                    } finally {
                        if (!followUp) {
                            finishDialog(this);
                        }
                    }
                }
                case RecognitionStartEvent recognitionStartEvent -> {
                    if (!terminalHandled.get()) {
                        logger.debug("RecognitionStartEvent event received");
                        feedbackService.setListening(true);
                    }
                }
                case RecognitionStopEvent recognitionStopEvent -> {
                    if (!terminalHandled.get()) {
                        logger.debug("RecognitionStopEvent event received");
                        feedbackService.setListening(false);
                    }
                }
                case SpeechRecognitionErrorEvent sre -> {
                    if (!terminalHandled.compareAndSet(false, true)) {
                        return;
                    }
                    String message = sre.getMessage();
                    logger.debug("SpeechRecognitionErrorEvent event received: {}", message);
                    try {
                        audioDriver.stopRecognition(this);
                        feedbackService.setListening(false);
                        // a follow-up normally ends by hearing nothing, so stay quiet
                        if (!isFollowUp() && coordinator.shouldSpeakRecognitionErrors(dialogContext)
                                && transitionSession(this, DialogState.SPEAKING)) {
                            say(message);
                        }
                    } finally {
                        finishDialog(this);
                    }
                }
                default -> logger.debug("Unknown STT event received: {}", sttEvent);
            }
        }
    }

    private final Object stateLock = new Object();
    private volatile DialogState state = DialogState.IDLE;
    private volatile boolean stopped = false;
    // a one-shot dialog can have a trigger in its context without waiting for it
    private volatile boolean triggerStarted = false;
    // the dialog manager releases a group by context, which another processor with an equal context may hold by then
    private final AtomicBoolean groupAcquired = new AtomicBoolean(false);
    private @Nullable RecognitionSession currentSession;

    public DialogProcessor(DialogContext context, DialogAudioDriver audioDriver, DialogFeedbackService feedbackService,
            InterpretationExecutor interpretationExecutor, SpeechSynthesizer speechSynthesizer,
            VoiceI18nProvider i18nProvider, DialogCoordinator coordinator) {
        this(context, audioDriver, feedbackService, interpretationExecutor, speechSynthesizer, i18nProvider,
                coordinator, ThreadPoolManager.getScheduledPool(ThreadPoolManager.THREAD_POOL_NAME_COMMON),
                ThreadPoolManager.getPool("voice-dialog"));
    }

    DialogProcessor(DialogContext context, DialogAudioDriver audioDriver, DialogFeedbackService feedbackService,
            InterpretationExecutor interpretationExecutor, SpeechSynthesizer speechSynthesizer,
            VoiceI18nProvider i18nProvider, DialogCoordinator coordinator, ScheduledExecutorService scheduler,
            Executor dialogExecutor) {
        this.scheduler = scheduler;
        this.dialogExecutor = dialogExecutor;
        this.dialogContext = context;
        this.audioDriver = audioDriver;
        this.feedbackService = feedbackService;
        this.interpretationExecutor = interpretationExecutor;
        this.speechSynthesizer = speechSynthesizer;
        this.i18nProvider = i18nProvider;
        this.coordinator = coordinator;
    }

    /**
     * Returns the current state of the dialog state machine.
     */
    public DialogState getState() {
        return state;
    }

    /**
     * Starts a persistent dialog.
     *
     * A processor that failed to start is stopped and can't be used afterwards.
     *
     * @return {@link DTServiceHandle} or null if dialog fails to start
     * @throws IllegalStateException if keyword spot service is misconfigured
     */
    public @Nullable DTServiceHandle start() throws IllegalStateException {
        synchronized (stateLock) {
            if (stopped) {
                return null;
            }
            state = DialogState.WAITING_FOR_TRIGGER;
            triggerStarted = true;
        }
        // null from the driver means a stop cancelled the start, which already cleaned up
        boolean started = false;
        try {
            feedbackService.playStartSound();
            DTServiceHandle handle = audioDriver.startTrigger(ksListener);
            started = true;
            return handle;
        } catch (DTException e) {
            logger.warn("Failed to start persistent dialog: {}", e.getMessage(), e);
            return null;
        } finally {
            if (!started) {
                // Also on unchecked exceptions, so no keyword spotting stream is left open. The dialog manager discards
                // a processor that failed to start, so an interaction started meanwhile, e.g. by listenAndAnswer, has
                // to end here, as stopDialog can no longer reach it.
                shutDown(false);
            }
        }
    }

    /**
     * Starts a single dialog sequence (trigger spotted or direct listening).
     */
    public void startSimpleDialog() {
        startSimpleDialog(null);
    }

    /**
     * Starts a single dialog sequence.
     *
     * @param audioAfterKeyword how much audio the keyword spotter read after the keyword, or null when unknown
     */
    private void startSimpleDialog(@Nullable Duration audioAfterKeyword) {
        synchronized (stateLock) {
            if (stopped) {
                return;
            }
        }
        if (!coordinator.onAcquireGroup(dialogContext)) {
            logger.warn("Ignoring dialog start event, dialog group '{}' running", dialogContext.dialogGroup());
            // the client that sent the trigger is waiting for a reply
            if (!stopped && state == DialogState.WAITING_FOR_TRIGGER) {
                notifyIdle();
            }
            return;
        }
        groupAcquired.set(true);
        RecognitionSession session = new RecognitionSession(0);
        synchronized (stateLock) {
            if (stopped) {
                session.invalidate();
            } else {
                if (currentSession != null) {
                    currentSession.invalidate();
                }
                currentSession = session;
                state = DialogState.LISTENING;
            }
        }
        if (session.isCancelled()) {
            releaseGroup();
            return;
        }
        boolean started = false;
        try {
            if (audioAfterKeyword != null) {
                audioDriver.startRecognition(session, audioAfterKeyword);
            } else {
                audioDriver.startRecognition(session);
            }
            started = true;
        } catch (STTException e) {
            logger.warn("Failed to start recognition, stopping dialog: {}", e.getMessage(), e);
            if (transitionSession(session, DialogState.SPEAKING)) {
                String text = i18nProvider.getFormattedText("error.stt-exception", dialogContext.locale(),
                        e.getMessage());
                say(text);
            }
        } finally {
            // also on unchecked exceptions, e.g. from the sink speaking the error, so the dialog group is released
            if (!started) {
                finishDialog(session);
            }
        }
        if (!started) {
            return;
        }
        playListeningSound(session);
    }

    /**
     * Stops any dialog execution.
     */
    public void stop() {
        shutDown(true);
    }

    /**
     * @param requested true for {@link #stop()}, false after a failed {@link #start()}, which neither plays the stop
     *            sound nor reports the dialog as stopped, since it never started
     */
    private void shutDown(boolean requested) {
        // Invalidate the active recognition session and commit IDLE state before aborting so any synchronous or
        // asynchronous callbacks emitted during abort are rejected.
        synchronized (stateLock) {
            // a stop during a failed start already cleaned up, and a new dialog for the source may be running by now
            if (stopped && !requested) {
                return;
            }
            stopped = true;
            if (currentSession != null) {
                currentSession.invalidate();
                currentSession = null;
            }
            state = DialogState.IDLE;
        }
        try {
            audioDriver.stopAll();
            feedbackService.setListening(false);
            if (requested) {
                feedbackService.playStopSound();
            }
        } finally {
            releaseGroup();
            if (requested) {
                coordinator.onDialogStopped(dialogContext);
            }
        }
    }

    /**
     * Returns the dialog context used by this processor.
     */
    public DialogContext getContext() {
        return dialogContext;
    }

    /**
     * Indicates if the dialog is actively processing (listening, interpreting, or speaking).
     *
     * @return true if the dialog is in {@link DialogState#LISTENING}, {@link DialogState#INTERPRETING}, or
     *         {@link DialogState#SPEAKING}
     */
    public boolean isProcessing() {
        DialogState s = state;
        return s == DialogState.LISTENING || s == DialogState.INTERPRETING || s == DialogState.SPEAKING;
    }

    private boolean transitionSession(RecognitionSession session, DialogState nextState) {
        synchronized (stateLock) {
            if (stopped || !session.equals(currentSession) || session.isCancelled()) {
                return false;
            }
            state = nextState;
            return true;
        }
    }

    /**
     * Finishes the current dialog turn, unless the session is no longer current.
     */
    private void finishDialog(RecognitionSession session) {
        boolean notifyStopped = false;
        synchronized (stateLock) {
            if (stopped || !session.equals(currentSession)) {
                return;
            }
            session.invalidate();
            currentSession = null;
            if (triggerStarted) {
                state = DialogState.WAITING_FOR_TRIGGER;
            } else {
                state = DialogState.IDLE;
                notifyStopped = true;
            }
        }
        releaseGroup();
        if (notifyStopped) {
            coordinator.onDialogStopped(dialogContext);
            notifyIdle();
        } else if (state == DialogState.WAITING_FOR_TRIGGER) {
            // after releasing the group, so a trigger sent in response can start a new interaction
            notifyIdle();
        }
    }

    private void notifyIdle() {
        DialogListener listener = dialogContext.listener();
        if (listener != null) {
            listener.onIdle();
        }
    }

    /**
     * Releases the dialog group if this processor holds it.
     */
    private void releaseGroup() {
        if (groupAcquired.compareAndSet(true, false)) {
            coordinator.onReleaseGroup(dialogContext);
        }
    }

    /**
     * Speaks the answer, then listens for a follow-up once it has played. Keeps the dialog group until the follow-up
     * ends.
     */
    private void sayThenListenForFollowUp(RecognitionSession session, @Nullable String answer) {
        session.setTimeout(scheduleOnDialogExecutor(() -> {
            logger.debug("Not listening for a follow-up, the answer didn't finish playing within {}s",
                    MAX_ANSWER_PLAYBACK_SECONDS);
            finishDialog(session);
        }, MAX_ANSWER_PLAYBACK_SECONDS));
        CompletableFuture<@Nullable Void> playback;
        try {
            playback = say(answer);
        } catch (RuntimeException e) {
            // a sink may throw instead of failing the future
            playback = CompletableFuture.failedFuture(e);
        }
        playback.whenCompleteAsync((result, error) -> {
            if (error != null) {
                logger.debug("Not listening for a follow-up, playing the answer failed: {}", error.getMessage());
                finishDialog(session);
            } else {
                listenForFollowUp(session);
            }
        }, dialogExecutor);
    }

    /**
     * Runs the task on the dialog executor after the delay, as ending a dialog can block.
     */
    private ScheduledFuture<?> scheduleOnDialogExecutor(Runnable task, long delaySeconds) {
        return scheduler.schedule(() -> dialogExecutor.execute(task), delaySeconds, TimeUnit.SECONDS);
    }

    private boolean hasFollowUpLeft(int followUps) {
        int limit = coordinator.getFollowUpLimit(dialogContext);
        // 0 means no limit
        return limit <= 0 || followUps < limit;
    }

    private void endFollowUpOnTrigger() {
        RecognitionSession session;
        synchronized (stateLock) {
            session = currentSession;
        }
        if (session != null) {
            endFollowUp(session, "Trigger received while listening for a follow-up");
        }
    }

    /**
     * Ends a follow-up that is still listening, without speaking.
     */
    private void endFollowUp(RecognitionSession session, String reason) {
        synchronized (stateLock) {
            if (stopped || !session.equals(currentSession) || !session.isFollowUp()) {
                return;
            }
        }
        // a result from the speech-to-text service may already be ending it
        if (!session.terminalHandled.compareAndSet(false, true)) {
            return;
        }
        logger.debug("{}, ending the follow-up", reason);
        // cancel first, so a recognition that is still starting won't start
        session.invalidate();
        try {
            audioDriver.stopRecognition(session);
            feedbackService.setListening(false);
        } finally {
            finishDialog(session);
        }
    }

    private void listenForFollowUp(RecognitionSession previous) {
        RecognitionSession session = new RecognitionSession(previous.followUps + 1);
        synchronized (stateLock) {
            if (stopped || !previous.equals(currentSession) || previous.isCancelled()) {
                return;
            }
            previous.invalidate();
            currentSession = session;
            state = DialogState.LISTENING;
        }
        logger.debug("Listening for a follow-up command");
        session.setTimeout(scheduleOnDialogExecutor(
                () -> endFollowUp(session, "Nothing recognized within " + MAX_FOLLOW_UP_SECONDS + "s"),
                MAX_FOLLOW_UP_SECONDS));
        try {
            audioDriver.startRecognition(session, null, session::isCancelled);
        } catch (STTException e) {
            logger.debug("Failed to start follow-up recognition: {}", e.getMessage());
            finishDialog(session);
            return;
        } catch (RuntimeException e) {
            logger.warn("Unexpected error starting follow-up recognition: {}", e.getMessage(), e);
            finishDialog(session);
            return;
        }
        playListeningSound(session);
    }

    /**
     * Plays the listening sound in the background, unless the session has ended by then.
     */
    private void playListeningSound(RecognitionSession session) {
        // a keyword spotter may start the recognition from the thread that feeds it
        dialogExecutor.execute(() -> {
            if (state == DialogState.LISTENING && !session.isCancelled()) {
                feedbackService.playListeningSound();
            }
        });
    }

    /**
     * Speaks the passed text via {@link SpeechSynthesizer}.
     *
     * @param text The text to say
     * @return a future that completes when playback has finished, or exceptionally if the text can't be spoken
     */
    protected CompletableFuture<@Nullable Void> say(@Nullable String text) {
        if (text == null || text.isEmpty()) {
            logger.debug("Empty value, nothing to say");
            return CompletableFuture.completedFuture(null);
        }
        Voice voice = null;
        for (Voice currentVoice : dialogContext.tts().getAvailableVoices()) {
            if (!dialogContext.locale().getLanguage().equals(currentVoice.getLocale().getLanguage())) {
                continue;
            }
            var prefVoice = dialogContext.voice();
            if (voice == null || (prefVoice != null && prefVoice.getUID().equals(currentVoice.getUID()))) {
                voice = currentVoice;
            }
        }
        if (voice == null) {
            logger.warn("Unable to find a suitable voice for language {}", dialogContext.locale().getLanguage());
            return CompletableFuture
                    .failedFuture(new TTSException("No voice for language " + dialogContext.locale().getLanguage()));
        }
        return speechSynthesizer.say(text, dialogContext.tts(), voice, dialogContext.sink(), null);
    }

    /**
     * Check if other DialogProcessor instance has the same configuration ignoring keyword spotting configuration.
     *
     * @param dialogProcessor Other DialogProcessor instance
     */
    public boolean isCompatible(DialogProcessor dialogProcessor) {
        return dialogContext.sink().equals(dialogProcessor.dialogContext.sink())
                && dialogContext.source().equals(dialogProcessor.dialogContext.source())
                && dialogContext.stt().equals(dialogProcessor.dialogContext.stt())
                && dialogContext.tts().equals(dialogProcessor.dialogContext.tts())
                && Objects.equals(dialogContext.voice(), dialogProcessor.dialogContext.voice())
                && dialogContext.hlis().size() == dialogProcessor.dialogContext.hlis().size()
                && new HashSet<>(dialogContext.hlis()).containsAll(dialogProcessor.dialogContext.hlis())
                && dialogContext.locale().equals(dialogProcessor.dialogContext.locale())
                && Objects.equals(dialogContext.listeningItem(), dialogProcessor.dialogContext.listeningItem());
    }

    /**
     * Connects a {@link DialogProcessor} to what it shares with other dialogs.
     * <p>
     * A processor runs a single dialog and knows nothing about the others. It asks the coordinator for the dialog
     * group, so
     * that only one dialog in a group is active at a time, and for the current voice settings. It also tells the
     * coordinator
     * when it starts interpreting and when the dialog has stopped.
     * <p>
     * One coordinator serves all dialogs, so its methods can be called from several threads at the same time.
     * Clients that want to listen for state changes and events to their dialog should use {@link DialogListener}
     * instead.
     */
    public interface DialogCoordinator {
        /**
         * Attempts to acquire the dialog group for the dialog interaction.
         *
         * @param context used by the dialog processor
         * @return true if the group was acquired, false if another dialog is already active in that group
         */
        boolean onAcquireGroup(DialogContext context);

        /**
         * Releases the dialog group when an active dialog interaction finishes.
         *
         * @param context used by the dialog processor
         */
        void onReleaseGroup(DialogContext context);

        /**
         * Runs before starting to interpret the transcription result.
         *
         * @param context used by the dialog processor
         */
        void onBeforeDialogInterpretation(DialogContext context);

        /**
         * Tells whether to speak the speech-to-text error when recognition fails.
         *
         * @param context used by the dialog processor
         * @return true to speak the error
         */
        boolean shouldSpeakRecognitionErrors(DialogContext context);

        /**
         * Runs whenever the dialog is stopped.
         *
         * @param context used by the dialog processor
         */
        void onDialogStopped(DialogContext context);

        /**
         * Tells whether a persistent dialog should listen for a follow-up after answering.
         *
         * @param context used by the dialog processor
         * @return true to listen for a follow-up
         */
        boolean shouldListenForFollowUp(DialogContext context);

        /**
         * Tells how many follow-up commands a persistent dialog listens for after the trigger.
         *
         * @param context used by the dialog processor
         * @return the limit, or 0 for no limit
         */
        int getFollowUpLimit(DialogContext context);
    }
}
