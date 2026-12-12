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
package org.openhab.core.audio;

import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.Socket;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.audio.utils.AudioStreamUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * This is an AudioStream from a URL. Note that some sinks, like Sonos, can directly handle URL
 * based streams, and therefore can/should call getURL() to get a direct reference to the URL.
 * <p>
 * Only {@code http} and {@code https} URLs are opened. This also applies to the entry of an {@code .m3u} or
 * {@code .pls} playlist and to the target of a redirect. Local files have to be played as {@link FileAudioStream}.
 *
 * @author Karel Goderis - Initial contribution
 * @author Kai Kreuzer - Refactored to not require a source
 * @author Christoph Weitkamp - Refactored use of filename extension
 * @author Dan Cunningham - Limit the URLs that are opened, add timeouts and keep credentials out of the log
 */
@NonNullByDefault
public class URLAudioStream extends AudioStream implements ClonableAudioStream {

    private static final Pattern PLS_STREAM_PATTERN = Pattern.compile("^File[0-9]=(.+)$");
    private static final Set<String> SUPPORTED_SCHEMES = Set.of("http", "https");
    private static final int MAX_PLAYLIST_BYTES = 1024 * 1024;
    private static final int DEFAULT_TIMEOUT_MILLIS = 10_000;

    public static final String M3U_EXTENSION = "m3u";
    public static final String PLS_EXTENSION = "pls";

    private final Logger logger = LoggerFactory.getLogger(URLAudioStream.class);

    private final AudioFormat audioFormat;
    private final InputStream inputStream;
    private final int timeoutMillis;
    private String url;

    private @Nullable Socket shoutCastSocket;

    /**
     * Opens the stream at the given URL. If the URL ends with {@code .m3u} or {@code .pls}, the first entry of the
     * playlist is opened instead.
     *
     * @param url an {@code http} or {@code https} URL
     * @throws AudioException if the URL is not supported or the stream cannot be opened
     */
    public URLAudioStream(String url) throws AudioException {
        this(url, DEFAULT_TIMEOUT_MILLIS);
    }

    URLAudioStream(String url, int timeoutMillis) throws AudioException {
        this.url = url;
        this.timeoutMillis = timeoutMillis;
        this.audioFormat = new AudioFormat(AudioFormat.CONTAINER_NONE, AudioFormat.CODEC_MP3, false, 16, null, null,
                null);
        this.inputStream = createInputStream();
    }

    private InputStream createInputStream() throws AudioException {
        try {
            String extension = AudioStreamUtils.getExtension(url.toLowerCase(Locale.ROOT));
            if (M3U_EXTENSION.equals(extension) || PLS_EXTENSION.equals(extension)) {
                resolvePlaylist(extension);
            }
            URL streamUrl = toStreamUrl(url);
            URLConnection connection = openConnection(streamUrl);
            if ("unknown/unknown".equals(connection.getContentType())) {
                // Java does not parse non-standard headers used by SHOUTCast
                int port = streamUrl.getPort() > 0 ? streamUrl.getPort() : 80;
                // Manipulate User-Agent to receive a stream
                Socket socket = new Socket();
                shoutCastSocket = socket;
                socket.setSoTimeout(timeoutMillis);
                socket.connect(new InetSocketAddress(streamUrl.getHost(), port), timeoutMillis);

                OutputStream os = socket.getOutputStream();
                String userAgent = "WinampMPEG/5.09";
                String req = "GET / HTTP/1.0\r\nuser-agent: " + userAgent
                        + "\r\nIcy-MetaData: 1\r\nConnection: keep-alive\r\n\r\n";
                os.write(req.getBytes(StandardCharsets.US_ASCII));
                return socket.getInputStream();
            } else {
                // getInputStream() method is more error-proof than openStream(),
                // because openStream() does openConnection().getInputStream(),
                // which opens a new connection and does not reuse the old one.
                return connection.getInputStream();
            }
        } catch (MalformedURLException | URISyntaxException e) {
            closeShoutCastSocket();
            logger.error("URL '{}' is not a valid url: {}", toLoggableUrl(url), describe(e));
            throw new AudioException("URL not valid");
        } catch (IOException e) {
            closeShoutCastSocket();
            logger.error("Cannot set up stream '{}': {}", toLoggableUrl(url), describe(e));
            throw new AudioException("IO Error");
        }
    }

    /**
     * Replaces the url with the first entry of the playlist it points to, if there is one.
     */
    private void resolvePlaylist(String extension) throws IOException, URISyntaxException {
        URLConnection playlist = openConnection(toStreamUrl(url));
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(3L * timeoutMillis);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new LimitedInputStream(playlist.getInputStream(), deadline), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String entry = null;
                if (M3U_EXTENSION.equals(extension)) {
                    if (!line.isEmpty() && !line.startsWith("#")) {
                        entry = line;
                    }
                } else if (line.startsWith("File")) {
                    Matcher matcher = PLS_STREAM_PATTERN.matcher(line);
                    if (matcher.find()) {
                        entry = matcher.group(1);
                    }
                }
                if (entry != null) {
                    url = entry;
                    return;
                }
            }
        }
    }

    private static URL toStreamUrl(String url) throws MalformedURLException, URISyntaxException {
        URI uri = new URI(url);
        String scheme = uri.getScheme();
        if (scheme == null || !SUPPORTED_SCHEMES.contains(scheme.toLowerCase(Locale.ROOT))) {
            throw new UnsupportedUrlException("Only http and https URLs are supported");
        }
        URL streamUrl = uri.toURL();
        // The URI has no host for names with an underscore, which some local servers use, so the URL's host is checked.
        if (streamUrl.getHost().isEmpty()) {
            throw new UnsupportedUrlException("The URL has no host");
        }
        if (streamUrl.getPort() > 65535) {
            throw new UnsupportedUrlException("The port of the URL is out of range");
        }
        return streamUrl;
    }

    private URLConnection openConnection(URL url) throws IOException {
        URLConnection connection = url.openConnection();
        connection.setConnectTimeout(timeoutMillis);
        connection.setReadTimeout(timeoutMillis);
        // Java's exception for an error status repeats the whole URL, so the status is reported here instead.
        if (connection instanceof HttpURLConnection httpConnection) {
            int status = httpConnection.getResponseCode();
            if (status >= 400) {
                httpConnection.disconnect();
                throw new RefusedStreamException("HTTP status " + status);
            }
        }
        return connection;
    }

    /**
     * Reduces a URL to its scheme, host and port. Stream URLs often carry passwords or tokens in the other parts.
     */
    private static String toLoggableUrl(String url) {
        try {
            URI uri = new URI(url);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme != null && host != null) {
                return scheme + "://" + host + (uri.getPort() >= 0 ? ":" + uri.getPort() : "") + "/...";
            } else if (scheme != null) {
                return scheme + ":...";
            }
        } catch (URISyntaxException e) {
            // A URL that cannot be parsed may have a password anywhere in it, so none of it is logged.
        }
        return "...";
    }

    /**
     * Describes an exception for the log. The messages of most exceptions are left out, since they often repeat the
     * whole URL.
     */
    private static String describe(Exception e) {
        if (e instanceof RefusedStreamException || e instanceof UnsupportedUrlException) {
            return String.valueOf(e.getMessage());
        } else if (e instanceof URISyntaxException uriSyntaxException) {
            return uriSyntaxException.getReason();
        }
        return e.getClass().getSimpleName();
    }

    private void closeShoutCastSocket() {
        if (shoutCastSocket instanceof Socket socket) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    @Override
    public AudioFormat getFormat() {
        return audioFormat;
    }

    @Override
    public int read() throws IOException {
        return inputStream.read();
    }

    @Override
    public int read(byte @Nullable [] b, int off, int len) throws IOException {
        return inputStream.read(b, off, len);
    }

    public String getURL() {
        return url;
    }

    @Override
    public void close() throws IOException {
        inputStream.close();
        if (shoutCastSocket instanceof Socket socket) {
            socket.close();
        }
    }

    /**
     * Returns the scheme, host and port of the URL, for log messages. Use {@link #getURL()} to get the whole URL.
     */
    @Override
    public String toString() {
        return toLoggableUrl(url);
    }

    @Override
    public InputStream getClonedStream() throws AudioException {
        return new URLAudioStream(url, timeoutMillis);
    }

    /**
     * Thrown for a URL that is not opened. Its message contains no part of the URL.
     */
    private static class UnsupportedUrlException extends MalformedURLException {
        private static final long serialVersionUID = 1L;

        UnsupportedUrlException(String message) {
            super(message);
        }
    }

    /**
     * Thrown when a stream is not opened. Its message contains no part of a URL that could hold a password or token.
     */
    private static class RefusedStreamException extends IOException {
        private static final long serialVersionUID = 1L;

        RefusedStreamException(String message) {
            super(message);
        }
    }

    /**
     * Limits the size of a playlist and the time it may take to read it.
     */
    private static class LimitedInputStream extends FilterInputStream {
        private final long deadline;
        private long count;

        LimitedInputStream(InputStream in, long deadline) {
            super(in);
            this.deadline = deadline;
        }

        @Override
        public int read() throws IOException {
            checkDeadline();
            int b = super.read();
            if (b >= 0) {
                count(1);
            }
            return b;
        }

        @Override
        public int read(byte @Nullable [] b, int off, int len) throws IOException {
            checkDeadline();
            int read = super.read(b, off, len);
            if (read > 0) {
                count(read);
            }
            return read;
        }

        private void checkDeadline() throws IOException {
            if (System.nanoTime() - deadline > 0) {
                throw new RefusedStreamException("Reading the playlist took too long");
            }
        }

        private void count(int bytes) throws IOException {
            count += bytes;
            if (count > MAX_PLAYLIST_BYTES) {
                throw new RefusedStreamException("The playlist is larger than " + MAX_PLAYLIST_BYTES + " bytes");
            }
        }
    }
}
