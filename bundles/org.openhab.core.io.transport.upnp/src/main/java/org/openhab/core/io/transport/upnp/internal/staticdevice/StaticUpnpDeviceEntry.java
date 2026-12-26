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
package org.openhab.core.io.transport.upnp.internal.staticdevice;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.jupnp.model.types.UDN;

/**
 * Represents a configured static UPnP device entry: a descriptor URI and an optional explicit UDN pin.
 *
 * <p>
 * Accepted formats:
 * <ul>
 * <li>{@code <descriptor-url>} (pins the root UDN on first contact)</li>
 * <li>{@code <udn>|<descriptor-url>} (pins the specified UDN explicitly; {@code uuid:} prefix is optional)</li>
 * </ul>
 *
 * @author Pauli Anttila - Initial contribution
 */
@NonNullByDefault
public record StaticUpnpDeviceEntry(URI descriptorUri, @Nullable String explicitUdn) {

    static StaticUpnpDeviceEntry parse(String input) {
        String trimmed = input.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Static UPnP device entry must not be blank");
        }
        int pipeIdx = trimmed.indexOf('|');
        if (pipeIdx < 0) {
            return new StaticUpnpDeviceEntry(validateDescriptorUri(trimmed), null);
        }
        String udn = parseUdn(trimmed.substring(0, pipeIdx));
        URI uri = validateDescriptorUri(trimmed.substring(pipeIdx + 1).trim());
        return new StaticUpnpDeviceEntry(uri, udn);
    }

    static String stripUuidPrefix(String input) {
        String trimmed = input.trim();
        if (trimmed.toLowerCase(Locale.ROOT).startsWith("uuid:")) {
            trimmed = trimmed.substring("uuid:".length()).trim();
        }
        return trimmed;
    }

    static String parseUdn(String input) {
        String trimmed = stripUuidPrefix(input);
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Pinned UDN must not be blank");
        }
        UDN parsed = UDN.valueOf(trimmed);
        String id = parsed.getIdentifierString();
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Pinned UDN is empty: " + input);
        }
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            boolean valid = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-'
                    || c == '_' || c == '.' || c == ':';
            if (!valid) {
                throw new IllegalArgumentException("Pinned UDN has invalid character '" + c + "': " + input);
            }
        }
        return id;
    }

    public static URI validateDescriptorUri(String rawUrl) {
        if (rawUrl.isBlank()) {
            throw new IllegalArgumentException("Descriptor URL must not be blank");
        }
        URI candidate;
        try {
            candidate = new URI(rawUrl);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid descriptor URL syntax: " + rawUrl, e);
        }
        if (!StaticUpnpHttpClient.isAllowedScheme(candidate.getScheme())) {
            throw new IllegalArgumentException("Unsupported descriptor URL scheme (expected http/https): " + rawUrl);
        }
        if (candidate.getRawUserInfo() != null || candidate.getRawFragment() != null) {
            throw new IllegalArgumentException("Descriptor URL must not contain userinfo or fragment: " + rawUrl);
        }
        String host = candidate.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("Descriptor URL is missing a valid host: " + rawUrl);
        }
        int port = candidate.getPort();
        if (port == 0 || port > 65_535) {
            throw new IllegalArgumentException("Descriptor URL port must be in range 1..65535: " + rawUrl);
        }
        return candidate;
    }
}
