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
package org.openhab.core.audio.internal;

import static java.util.Comparator.comparing;

import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.text.ParseException;
import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.OpenHAB;
import org.openhab.core.audio.AudioException;
import org.openhab.core.audio.AudioFormat;
import org.openhab.core.audio.AudioManager;
import org.openhab.core.audio.AudioSink;
import org.openhab.core.audio.AudioSinkRegistry;
import org.openhab.core.audio.AudioSource;
import org.openhab.core.audio.AudioSourceRegistry;
import org.openhab.core.audio.AudioStream;
import org.openhab.core.audio.FileAudioStream;
import org.openhab.core.audio.URLAudioStream;
import org.openhab.core.audio.UnsupportedAudioFormatException;
import org.openhab.core.audio.UnsupportedAudioStreamException;
import org.openhab.core.audio.transcode.AudioTranscoder;
import org.openhab.core.audio.transcode.AudioTranscodingException;
import org.openhab.core.audio.utils.AudioFormatMatcher;
import org.openhab.core.audio.utils.AudioWaveUtils;
import org.openhab.core.audio.utils.ToneSynthesizer;
import org.openhab.core.common.Disposable;
import org.openhab.core.config.core.ConfigOptionProvider;
import org.openhab.core.config.core.ConfigurableService;
import org.openhab.core.config.core.ParameterOption;
import org.openhab.core.library.types.PercentType;
import org.osgi.framework.Constants;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * This service provides functionality around audio services and is the central service to be used directly by others.
 *
 * @author Karel Goderis - Initial contribution
 * @author Kai Kreuzer - removed unwanted dependencies
 * @author Christoph Weitkamp - Added getSupportedStreams() and UnsupportedAudioStreamException
 * @author Christoph Weitkamp - Added parameter to adjust the volume
 * @author Wouter Born - Sort audio sink and source options
 * @author Miguel Álvarez - Add record from source
 * @author Florian Hotze - Track audio sinks and sources using {@link AudioSinkRegistry} and {@link AudioSourceRegistry}
 * @author Dan Cunningham - Keep sound file names inside the sounds folder
 */
@NonNullByDefault
@Component(immediate = true, configurationPid = "org.openhab.audio", //
        property = Constants.SERVICE_PID + "=org.openhab.audio")
@ConfigurableService(category = "system", label = "Audio", description_uri = AudioManagerImpl.CONFIG_URI)
public class AudioManagerImpl implements AudioManager, ConfigOptionProvider {

    // constants for the configuration properties
    static final String CONFIG_URI = "system:audio";
    static final String CONFIG_DEFAULT_SINK = "defaultSink";
    static final String CONFIG_DEFAULT_SOURCE = "defaultSource";

    private final Logger logger = LoggerFactory.getLogger(AudioManagerImpl.class);

    private final AudioSinkRegistry audioSinkRegistry;
    private final AudioSourceRegistry audioSourceRegistry;

    /**
     * default settings filled through the service configuration
     */
    private @Nullable String defaultSource;
    private @Nullable String defaultSink;

    @Activate
    public AudioManagerImpl(final @Reference AudioSinkRegistry audioSinkRegistry,
            final @Reference AudioSourceRegistry audioSourceRegistry) {
        this.audioSinkRegistry = audioSinkRegistry;
        this.audioSourceRegistry = audioSourceRegistry;
    }

    @Activate
    protected void activate(Map<String, Object> config) {
        modified(config);
    }

    @Deactivate
    protected void deactivate() {
    }

    @Modified
    void modified(@Nullable Map<String, Object> config) {
        if (config != null) {
            this.defaultSource = config.get(CONFIG_DEFAULT_SOURCE) instanceof Object source ? source.toString() : null;
            this.defaultSink = config.get(CONFIG_DEFAULT_SINK) instanceof Object sink ? sink.toString() : null;
        }
    }

    @Override
    public void play(@Nullable AudioStream audioStream) {
        play(audioStream, (String) null);
    }

    @Override
    public void play(@Nullable AudioStream audioStream, @Nullable String sinkId) {
        play(audioStream, sinkId, null);
    }

    @Override
    public void play(@Nullable AudioStream audioStream, @Nullable String sinkId, @Nullable PercentType volume) {
        AudioSink sink = getSink(sinkId);
        if (sink != null) {
            play(audioStream, sink, volume);
        } else {
            closeQuietly(audioStream);
            logger.warn("Failed playing audio stream '{}' as no audio sink was found.", audioStream);
        }
    }

    @Override
    public void play(@Nullable AudioStream audioStream, AudioSink sink, @Nullable PercentType volume) {
        playAndComplete(audioStream, sink, volume);
    }

    @Override
    public CompletableFuture<@Nullable Void> playAndComplete(@Nullable AudioStream audioStream, AudioSink sink,
            @Nullable PercentType volume) {
        AudioStream streamCandidate = audioStream;
        if (audioStream != null) {
            boolean isFormatSupported = sink.getSupportedFormats().stream()
                    .anyMatch(format -> format.isCompatible(audioStream.getFormat()));
            boolean isStreamSupported = sink.getSupportedStreams().stream()
                    .anyMatch(clazz -> clazz.isInstance(audioStream));
            if (!isFormatSupported || !isStreamSupported) {
                try {
                    logger.debug("Transcoding stream '{}' for sink '{}'...", audioStream, sink.getId());
                    streamCandidate = AudioTranscoder.transcodeToSupported(audioStream, sink.getSupportedFormats(),
                            sink.getSupportedStreams());
                } catch (AudioTranscodingException e) {
                    closeQuietly(audioStream);
                    logger.warn("Failed transcoding audio stream '{}' for sink '{}': {}", audioStream, sink.getId(),
                            e.getMessage());
                    return CompletableFuture.failedFuture(e);
                }
            }
        }
        final AudioStream streamToPlay = streamCandidate;
        Runnable restoreVolume = handleVolumeCommand(volume, sink);
        return sink.processAndComplete(streamToPlay).whenComplete((result, throwable) -> {
            if (streamToPlay instanceof Disposable disposable) {
                try {
                    disposable.dispose();
                } catch (IOException | RuntimeException ignored) {
                }
            }

            if (throwable instanceof UnsupportedAudioFormatException
                    || throwable instanceof UnsupportedAudioStreamException) {
                logger.warn("Error playing '{}': {}", streamToPlay, throwable.getMessage());
            } else if (throwable != null) {
                logger.warn("Error playing '{}': {}", streamToPlay, throwable.getMessage(), throwable);
            }

            try {
                restoreVolume.run();
            } catch (RuntimeException e) {
                logger.warn("Failed to restore volume after playing '{}': {}", streamToPlay, e.getMessage(), e);
            }
        });
    }

    @Override
    public void playFile(String fileName) throws AudioException {
        playFile(fileName, null, null);
    }

    @Override
    public void playFile(String fileName, @Nullable PercentType volume) throws AudioException {
        playFile(fileName, null, volume);
    }

    @Override
    public void playFile(String fileName, @Nullable String sinkId) throws AudioException {
        playFile(fileName, sinkId, null);
    }

    @Override
    public void playFile(String fileName, @Nullable String sinkId, @Nullable PercentType volume) throws AudioException {
        Objects.requireNonNull(fileName, "File cannot be played as fileName is null.");
        FileAudioStream is = new FileAudioStream(getSoundFile(fileName));
        play(is, sinkId, volume);
    }

    /**
     * Resolves a file name against the "sounds" folder.
     *
     * @param fileName the file name relative to the "sounds" folder
     * @return the file inside of the "sounds" folder
     * @throws AudioException if the file name is not valid or leads outside of the "sounds" folder
     */
    private static File getSoundFile(String fileName) throws AudioException {
        Path soundsFolder = Path.of(OpenHAB.getConfigFolder(), SOUND_DIR).toAbsolutePath().normalize();
        Path file;
        try {
            file = Path.of(soundsFolder.toString(), fileName).normalize();
        } catch (InvalidPathException e) {
            throw new AudioException("File '" + fileName + "' is not a valid file name.");
        }
        if (!file.startsWith(soundsFolder)) {
            throw new AudioException("File '" + fileName + "' is not inside of the sounds folder.");
        }
        return file.toFile();
    }

    @Override
    public void stream(@Nullable String url) throws AudioException {
        stream(url, null);
    }

    @Override
    public void stream(@Nullable String url, @Nullable String sinkId) throws AudioException {
        AudioStream audioStream = url != null ? new URLAudioStream(url) : null;
        play(audioStream, sinkId, null);
    }

    @Override
    public void playMelody(String melody) {
        playMelody(melody, null);
    }

    @Override
    public void playMelody(String melody, @Nullable String sinkId) {
        playMelody(melody, sinkId, null);
    }

    @Override
    public void playMelody(String melody, @Nullable String sinkId, @Nullable PercentType volume) {
        AudioSink sink = getSink(sinkId);
        if (sink == null) {
            logger.warn("Failed playing melody as no audio sink {} was found.", sinkId);
            return;
        }
        var synthesizerFormat = AudioFormatMatcher.getBestMatchWithTranscoding(ToneSynthesizer.getSupportedFormats(),
                sink.getSupportedFormats());
        if (synthesizerFormat == null) {
            logger.warn("Failed playing melody as sink {} does not support wav.", sinkId);
            return;
        }
        try {
            var audioStream = new ToneSynthesizer(synthesizerFormat).getStream(ToneSynthesizer.parseMelody(melody));
            play(audioStream, sinkId, volume);
        } catch (IOException | ParseException e) {
            logger.warn("Failed playing melody: {}", e.getMessage());
        }
    }

    @Override
    public void record(int seconds, String filename, @Nullable String sourceId) throws AudioException {
        String recordFilename = filename.endsWith(".wav") ? filename : filename + ".wav";
        File recordFile = getSoundFile(recordFilename);
        var audioSource = sourceId != null ? getSource(sourceId) : getSource();
        if (audioSource == null) {
            throw new AudioException("Audio source '" + (sourceId != null ? sourceId : "default") + "' not available");
        }
        var audioFormat = AudioFormatMatcher.getBestMatch(audioSource.getSupportedFormats(),
                Set.of(AudioFormat.PCM_SIGNED, AudioFormat.WAV));
        if (audioFormat == null) {
            throw new AudioException("Unable to find valid audio format");
        }
        javax.sound.sampled.AudioFormat jAudioFormat = new javax.sound.sampled.AudioFormat(
                Objects.requireNonNull(audioFormat.getFrequency()), Objects.requireNonNull(audioFormat.getBitDepth()),
                Objects.requireNonNull(audioFormat.getChannels()), true, false);
        int secondByteLength = ((int) jAudioFormat.getSampleRate() * jAudioFormat.getFrameSize());
        int targetByteLength = secondByteLength * seconds;
        ByteBuffer recordBuffer = ByteBuffer.allocate(targetByteLength);
        try (var audioStream = audioSource.getInputStream(audioFormat)) {
            if (AudioFormatMatcher.isWaveFormat(audioFormat)) {
                AudioWaveUtils.removeFMT(audioStream);
            }
            while (true) {
                try {
                    var bytes = audioStream.readNBytes(secondByteLength);
                    if (bytes.length == 0) {
                        logger.debug("End of input audio stream reached");
                        break;
                    }
                    if (recordBuffer.position() + bytes.length > recordBuffer.limit()) {
                        logger.debug("Recording limit reached");
                        break;
                    }
                    recordBuffer.put(bytes);
                } catch (IOException e) {
                    logger.warn("Reading audio data failed");
                }
            }
        } catch (IOException e) {
            logger.warn("IOException while reading audioStream: {}", e.getMessage());
        }
        logger.info("Saving record file: {}", recordFilename);
        byte[] audioBytes = new byte[recordBuffer.position()];
        logger.info("Saving bytes: {}", audioBytes.length);
        recordBuffer.rewind();
        recordBuffer.get(audioBytes);
        try (FileOutputStream fileOutputStream = new FileOutputStream(recordFile)) {
            AudioSystem.write(
                    new AudioInputStream(new ByteArrayInputStream(audioBytes), jAudioFormat,
                            (long) Math.ceil(((double) audioBytes.length) / jAudioFormat.getFrameSize())), //
                    AudioFileFormat.Type.WAVE, //
                    fileOutputStream //
            );
            fileOutputStream.flush();
        } catch (IOException e) {
            logger.warn("IOException while saving record file: {}", e.getMessage());
        }
    }

    @Override
    public PercentType getVolume(@Nullable String sinkId) throws IOException {
        AudioSink sink = getSink(sinkId);

        if (sink != null) {
            return sink.getVolume();
        }
        return PercentType.ZERO;
    }

    @Override
    public void setVolume(PercentType volume, @Nullable String sinkId) throws IOException {
        AudioSink sink = getSink(sinkId);

        if (sink != null) {
            sink.setVolume(volume);
        }
    }

    @Override
    public @Nullable String getSourceId() {
        return defaultSource;
    }

    @Override
    public @Nullable AudioSource getSource() {
        AudioSource source;
        String sourceId = defaultSource;
        if (sourceId != null) {
            source = audioSourceRegistry.get(sourceId);
            if (source == null) {
                logger.warn("Default AudioSource service '{}' not available!", sourceId);
            }
        } else {
            source = audioSourceRegistry.stream().findFirst().orElse(null);
            if (source == null) {
                logger.debug("No AudioSource service available!");
            }
        }
        return source;
    }

    @Override
    public Set<AudioSource> getAllSources() {
        return new HashSet<>(audioSourceRegistry.getAll());
    }

    @Override
    public @Nullable AudioSource getSource(@Nullable String sourceId) {
        return (sourceId == null) ? getSource() : audioSourceRegistry.get(sourceId);
    }

    @Override
    public Set<String> getSourceIds(String pattern) {
        String regex = pattern.replace("?", ".?").replace("*", ".*?");
        Set<String> matchedSources = new HashSet<>();

        for (AudioSource aSource : audioSourceRegistry.getAll()) {
            if (aSource.getId().matches(regex)) {
                matchedSources.add(aSource.getId());
            }
        }

        return matchedSources;
    }

    @Override
    public @Nullable String getSinkId() {
        return defaultSink;
    }

    @Override
    public @Nullable AudioSink getSink() {
        AudioSink sink;
        String sinkId = defaultSink;
        if (sinkId != null) {
            sink = audioSinkRegistry.get(sinkId);
            if (sink == null) {
                logger.warn("Default AudioSink service '{}' not available!", sinkId);
            }
        } else {
            sink = audioSinkRegistry.stream().findFirst().orElse(null);
            if (sink == null) {
                logger.debug("No AudioSink service available!");
            }
        }
        return sink;
    }

    @Override
    public Set<AudioSink> getAllSinks() {
        return new HashSet<>(audioSinkRegistry.getAll());
    }

    @Override
    public @Nullable AudioSink getSink(@Nullable String sinkId) {
        return (sinkId == null) ? getSink() : audioSinkRegistry.get(sinkId);
    }

    @Override
    public Set<String> getSinkIds(String pattern) {
        String regex = pattern.replace("?", ".?").replace("*", ".*?");
        Set<String> matchedSinkIds = new HashSet<>();

        for (AudioSink sink : audioSinkRegistry.getAll()) {
            if (sink.getId().matches(regex)) {
                matchedSinkIds.add(sink.getId());
            }
        }

        return matchedSinkIds;
    }

    @Override
    public @Nullable Collection<ParameterOption> getParameterOptions(URI uri, String param, @Nullable String context,
            @Nullable Locale locale) {
        if (CONFIG_URI.equals(uri.toString())) {
            final Locale safeLocale = locale != null ? locale : Locale.getDefault();
            if (CONFIG_DEFAULT_SOURCE.equals(param)) {
                return audioSourceRegistry.stream().sorted(comparing(s -> s.getLabel(safeLocale)))
                        .map(s -> new ParameterOption(s.getId(), s.getLabel(safeLocale))).toList();
            } else if (CONFIG_DEFAULT_SINK.equals(param)) {
                return audioSinkRegistry.stream().sorted(comparing(s -> s.getLabel(safeLocale)))
                        .map(s -> new ParameterOption(s.getId(), s.getLabel(safeLocale))).toList();
            }
        }
        return null;
    }

    @Override
    public Runnable handleVolumeCommand(@Nullable PercentType volume, AudioSink sink) {
        boolean volumeChanged = false;
        PercentType oldVolume = null;

        Runnable toRunWhenProcessFinished = () -> {
        };

        if (volume == null) {
            return toRunWhenProcessFinished;
        }

        // set notification sound volume
        try {
            // get current volume
            oldVolume = sink.getVolume();
        } catch (IOException | UnsupportedOperationException e) {
            logger.debug("An exception occurred while getting the volume of sink '{}' : {}", sink.getId(),
                    e.getMessage(), e);
        }

        if (!volume.equals(oldVolume) || oldVolume == null) {
            try {
                sink.setVolume(volume);
                volumeChanged = true;
            } catch (IOException | UnsupportedOperationException e) {
                logger.debug("An exception occurred while setting the volume of sink '{}' : {}", sink.getId(),
                        e.getMessage(), e);
            }
        }

        final PercentType oldVolumeFinal = oldVolume;
        // restore volume only if it was set before
        if (volumeChanged && oldVolumeFinal != null) {
            toRunWhenProcessFinished = () -> {
                try {
                    sink.setVolume(oldVolumeFinal);
                } catch (IOException | UnsupportedOperationException e) {
                    logger.debug("An exception occurred while setting the volume of sink '{}' : {}", sink.getId(),
                            e.getMessage(), e);
                }
            };
        }

        return toRunWhenProcessFinished;
    }

    private void closeQuietly(@Nullable Closeable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (IOException ignored) {
            }
            if (closeable instanceof Disposable disposable) {
                try {
                    disposable.dispose();
                } catch (IOException ignored) {
                }
            }
        }
    }
}
