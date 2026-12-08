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
package org.openhab.core.model.lsp.internal;

import java.io.File;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.util.URI;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.xtext.ide.server.UriExtensions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link UriExtensions} implementation.
 *
 * It takes into account the fact that although language server and client both operate on the same set of files, their
 * file system location might be different due to remote access via SMB, SSH and the like.
 *
 * @author Simon Kaufmann - Initial contribution
 * @author Dan Cunningham - Keep mapped paths inside the config folder
 */
@NonNullByDefault
public class MappingUriExtensions extends UriExtensions {

    // Mapping a long URI is slow, and real paths are far shorter.
    private static final int MAX_URI_LENGTH = 4096;
    // Config files are never this deep in the config folder, and every step of a guess costs time.
    private static final int MAX_GUESSED_DEPTH = 16;

    private final Logger logger = LoggerFactory.getLogger(MappingUriExtensions.class);

    private final String rawConfigFolder;
    private final String serverLocation;
    private final String decodedServerLocation;
    private final Path serverPath;

    // The client's name for the config folder, decoded like the URIs it is compared with.
    private volatile @Nullable String clientLocation;
    private boolean clientRootSet;

    public MappingUriExtensions(String configFolder) {
        this.rawConfigFolder = configFolder;
        this.serverLocation = calcServerLocation(configFolder);
        this.decodedServerLocation = decode(serverLocation);
        this.serverPath = Path.of(java.net.URI.create(serverLocation)).normalize();
        logger.debug("The language server is using '{}' as its workspace", serverLocation);
    }

    protected String calcServerLocation(String configFolder) {
        Path configPath = Path.of(configFolder);
        Path absoluteConfigPath = configPath.toAbsolutePath().normalize();
        java.net.URI configPathURI = absoluteConfigPath.toUri();
        return removeTrailingSlash(configPathURI.toString());
    }

    /**
     * Sets the client's name for the config folder from the workspace folders it sent with initialize. A single folder
     * is taken as it is. Of several folders only the server's own config folder is taken, and otherwise the name is
     * guessed from the first document found in the config folder. Only the first call counts.
     */
    synchronized void setClientRoot(List<String> rootUris) {
        if (clientRootSet) {
            return;
        }
        clientRootSet = true;
        List<String> roots = new ArrayList<>();
        for (String rootUri : rootUris) {
            try {
                String decodedRootUri = decodeAndCheck(rootUri);
                if (hasPath(decodedRootUri)) {
                    roots.add(removeTrailingSlash(decodedRootUri));
                    continue;
                }
            } catch (IllegalArgumentException e) {
                // Requests for this root fail later, since it is not taken as the client's name for the config folder.
            }
            logger.debug("Ignoring the client root '{}'", rootUri);
        }
        if (roots.size() == 1) {
            clientLocation = roots.getFirst();
        } else if (roots.contains(decodedServerLocation)) {
            clientLocation = decodedServerLocation;
        }
    }

    /**
     * Returns the config folder in the form that client folders are mapped to.
     */
    URI getConfigFolderUri() {
        return URI.createURI(toPathAsInXtext212(serverPath.toUri()));
    }

    @Override
    public URI toUri(@NonNullByDefault({}) String pathWithScheme) {
        try {
            String decodedPathWithScheme = decodeAndCheck(pathWithScheme);
            String localClientLocation = clientLocation;
            return localClientLocation == null ? guessAndMap(decodedPathWithScheme)
                    : mapInFolder(decodedPathWithScheme, localClientLocation);
        } catch (UnmappableUriException e) {
            throw e;
        } catch (IllegalArgumentException e) {
            // Such as a wrong escape sequence or a NUL character. Xtext would log each of these requests as an error.
            throw new UnmappableUriException("URI is not valid", e);
        }
    }

    private URI mapInFolder(String decodedPathWithScheme, String localClientLocation) {
        if (!isInFolder(decodedPathWithScheme, localClientLocation)) {
            throw new UnmappableUriException("URI is outside of the client's config folder");
        }
        return map(decodedPathWithScheme, localClientLocation);
    }

    private synchronized URI guessAndMap(String decodedPathWithScheme) {
        String localClientLocation = clientLocation;
        if (localClientLocation != null) {
            return mapInFolder(decodedPathWithScheme, localClientLocation);
        }
        String guessedLocation = guessClientPath(decodedPathWithScheme);
        if (guessedLocation == null || !hasPath(guessedLocation)) {
            throw new UnmappableUriException("URI is outside of the client workspace");
        }
        URI mapped = map(decodedPathWithScheme, guessedLocation);
        logger.debug("Identified client workspace as '{}'", guessedLocation);
        clientLocation = guessedLocation;
        return mapped;
    }

    @Override
    public String toUriString(@NonNullByDefault({}) URI uri) {
        String localClientLocation = clientLocation;
        if (localClientLocation == null) {
            return uri.toString();
        }
        return mapToClientPath(uri.toString(), localClientLocation);
    }

    @Override
    public String toUriString(@NonNullByDefault({}) java.net.URI uri) {
        return toUriString(URI.createURI(uri.toString()));
    }

    private String mapToClientPath(String pathWithScheme, String localClientLocation) {
        String decodedPath = decode(pathWithScheme);
        String clientUri = isInFolder(decodedPath, decodedServerLocation)
                ? localClientLocation + decodedPath.substring(decodedServerLocation.length())
                : decodedPath;
        java.net.URI encodedClientUri = encode(clientUri);
        // A client path on another host, such as a Windows share, is not a path the server can resolve.
        String clientPath = encodedClientUri.getRawAuthority() != null ? encodedClientUri.toString()
                : toPathAsInXtext212(encodedClientUri);
        logger.trace("Mapping server path {} to client path {}", pathWithScheme, clientPath);
        return clientPath;
    }

    private String decodeAndCheck(String pathWithScheme) {
        String decodedPathWithScheme = URLDecoder.decode(pathWithScheme, StandardCharsets.UTF_8);
        if (decodedPathWithScheme.length() > MAX_URI_LENGTH) {
            throw new UnmappableUriException("URI exceeds the maximum length of " + MAX_URI_LENGTH + " characters");
        }
        // Editors send normalized paths, and a parent folder reached through a symbolic link can be outside conf.
        if (List.of(decodedPathWithScheme.split("/")).contains("..")) {
            throw new UnmappableUriException("URI must not contain '..' segments");
        }
        return decodedPathWithScheme;
    }

    private static boolean isInFolder(String uri, String folder) {
        return uri.equals(folder) || uri.startsWith(folder.endsWith("/") ? folder : folder + "/");
    }

    /**
     * Decodes a URI of the server into the form that client URIs are compared in.
     */
    private static String decode(String uri) {
        try {
            java.net.URI javaNetUri = java.net.URI.create(uri);
            String authority = javaNetUri.getAuthority();
            String path = javaNetUri.getPath();
            if (path != null) {
                return javaNetUri.getScheme() + "://" + (authority == null ? "" : authority) + path;
            }
        } catch (IllegalArgumentException e) {
            // Not a URI of the server, so it is used as it is.
        }
        return uri;
    }

    /**
     * Checks that a client folder has a path, since a folder such as file:// cannot be mapped back.
     */
    private static boolean hasPath(String location) {
        try {
            String path = encode(location).getPath();
            return path != null && path.length() > 1;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Turns a decoded URI back into a valid one, so names with spaces and the like work in both directions.
     */
    private static java.net.URI encode(String decodedUri) {
        int colon = decodedUri.indexOf(':');
        if (colon <= 0) {
            throw new IllegalArgumentException("URI has no scheme");
        }
        String rest = decodedUri.substring(colon + 1);
        String authority = null;
        String path = rest;
        if (rest.startsWith("//")) {
            int pathStart = rest.indexOf('/', 2);
            authority = pathStart < 0 ? rest.substring(2) : rest.substring(2, pathStart);
            path = pathStart < 0 ? "" : rest.substring(pathStart);
        }
        try {
            return new java.net.URI(decodedUri.substring(0, colon), authority, path, null, null);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }

    protected final String removeTrailingSlash(String path) {
        if (path.endsWith("/")) {
            return path.substring(0, path.length() - 1);
        } else {
            return path;
        }
    }

    /**
     * Guess the client path.
     *
     * It works as follows: It starts with replacing the full clients path with the path of the config folder.
     * In the next iteration it shortens the path to be replaced by one subfolder.
     * It repeats that until the resulting filename exists.
     *
     * @param pathWithScheme the filename as coming from the client
     * @return the substring which needs to be replaced with the runtime's config folder path
     */
    protected @Nullable String guessClientPath(String pathWithScheme) {
        if (isPointingToConfigFolder(pathWithScheme)) {
            return removeTrailingSlash(pathWithScheme);
        } else if (isFolder(pathWithScheme)) {
            return removeTrailingSlash(pathWithScheme);
        }

        String currentPath = pathWithScheme;
        int nextIndex = getLastPathSegmentIndex(currentPath);
        for (int depth = 0; nextIndex > -1 && depth < MAX_GUESSED_DEPTH; depth++) {
            currentPath = currentPath.substring(0, nextIndex);
            java.net.URI uri = toURI(pathWithScheme, currentPath);
            if (isInConfigFolder(Path.of(uri)) && new File(uri).exists()) {
                return currentPath;
            }

            nextIndex = getLastPathSegmentIndex(currentPath);
        }

        return null;
    }

    private boolean isFolder(String currentPath) {
        return !currentPath.substring(getLastPathSegmentIndex(currentPath)).contains(".");
    }

    private boolean isPointingToConfigFolder(String currentPath) {
        return currentPath.endsWith("/" + rawConfigFolder);
    }

    private int getLastPathSegmentIndex(String currentPath) {
        return removeTrailingSlash(currentPath).lastIndexOf("/");
    }

    private URI map(String pathWithScheme, String location) {
        java.net.URI javaNetUri = toURI(pathWithScheme, location);
        logger.trace("Going to map path {}", javaNetUri);
        Path path = Path.of(javaNetUri);
        if (!isInConfigFolder(path)) {
            throw new UnmappableUriException("URI points outside of the config folder");
        }
        URI ret = URI.createURI(toPathAsInXtext212(path.normalize().toUri()));
        logger.trace("Mapped path {} to {}", pathWithScheme, ret);
        return ret;
    }

    private boolean isInConfigFolder(Path path) {
        for (Path name : path) {
            if ("..".equals(name.toString())) {
                return false;
            }
        }
        return path.normalize().startsWith(serverPath);
    }

    private java.net.URI toURI(String pathWithScheme, String currentPath) {
        return encode(decodedServerLocation + pathWithScheme.substring(currentPath.length()));
    }

    private String toPathAsInXtext212(java.net.URI uri) {
        // org.eclipse.xtext.ide.server.UriExtensions:
        // In Xtext 2.14 the method "String toPath(java.netURI)" has been deprecated but still exist.
        // It delegate the logic internally to the new method "String toUriString(java.net.URI uri)".
        // That new method seems to return a different result for folder / directories with respect to
        // the present / absent of a trailing slash.

        // The old logic removes trailing slashes if it has been present in the input.
        // The new logic keeps trailing slashes if it has been present in the input.

        // input: file:///d/
        // output old: file:///d
        // output new: file:///d

        // input: file:///d/
        // output old: file:///d
        // output new: file:///d/

        // We use this method now to keep the old behavior.
        return Path.of(uri).toUri().toString();
    }

    /**
     * Thrown for a client URI that is not valid or does not map into the client's config folder.
     */
    static class UnmappableUriException extends IllegalArgumentException {

        private static final long serialVersionUID = 1L;

        UnmappableUriException(String message) {
            super(message);
        }

        UnmappableUriException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
