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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.config.core.Configuration;

/**
 * Configuration bean for static UPnP device registration, mapped via openHAB's {@link Configuration#as(Class)}.
 *
 * @author Pauli Anttila - Initial contribution
 */
@NonNullByDefault
public class StaticUpnpConfig {

    public List<String> devices = List.of();
    public int refreshInterval = 300;
    public int registryTtl = 1800;
    public int failureThreshold = 2;
    public int maxRetryInterval = 900;
    public int connectTimeout = 5000;
    public int readTimeout = 10000;
    public int maxDescriptorSize = 1_048_576;

    private List<StaticUpnpDeviceEntry> parsedDevices = List.of();

    public static StaticUpnpConfig defaults() {
        StaticUpnpConfig config = new StaticUpnpConfig();
        config.validate();
        return config;
    }

    private static final Set<String> KNOWN_KEYS = Set.of("devices", "refreshInterval", "registryTtl",
            "failureThreshold", "maxRetryInterval", "connectTimeout", "readTimeout", "maxDescriptorSize");

    static StaticUpnpConfig from(@Nullable Map<String, Object> properties) {
        if (properties == null || properties.isEmpty()) {
            return defaults();
        }
        Map<String, Object> normalized = new HashMap<>();
        for (Map.Entry<String, Object> entry : properties.entrySet()) {
            String key = entry.getKey();
            if (!KNOWN_KEYS.contains(key)) {
                continue;
            }
            Object value = entry.getValue();
            if ("devices".equals(key) && value instanceof String csv) {
                normalized.put(key, Arrays.asList(csv.split(",")));
            } else if (value instanceof String[] array) {
                normalized.put(key, Arrays.stream(array).filter(Objects::nonNull).toList());
            } else if (value instanceof Collection<?> collection) {
                normalized.put(key, collection.stream().filter(Objects::nonNull).toList());
            } else {
                normalized.put(key, value);
            }
        }
        StaticUpnpConfig config = new Configuration(normalized).as(StaticUpnpConfig.class);
        config.validate();
        return config;
    }

    List<StaticUpnpDeviceEntry> deviceEntries() {
        return parsedDevices;
    }

    private void validate() {
        checkBounds(refreshInterval, 5, 86_400, "refreshInterval");
        checkBounds(registryTtl, 60, 86_400, "registryTtl");
        checkBounds(failureThreshold, 1, 10, "failureThreshold");
        checkBounds(maxRetryInterval, 10, 86_400, "maxRetryInterval");
        checkBounds(connectTimeout, 500, 60_000, "connectTimeout");
        checkBounds(readTimeout, 500, 60_000, "readTimeout");
        checkBounds(maxDescriptorSize, 1_024, 8_388_608, "maxDescriptorSize");

        if (refreshInterval * 2L > registryTtl) {
            throw new IllegalArgumentException("refreshInterval (" + refreshInterval
                    + "s) must be at most half of registryTtl (" + registryTtl + "s)");
        }
        if (maxRetryInterval < refreshInterval) {
            throw new IllegalArgumentException("maxRetryInterval (" + maxRetryInterval
                    + "s) must be at least refreshInterval (" + refreshInterval + "s)");
        }

        List<StaticUpnpDeviceEntry> entries = parseDeviceList(devices);
        Set<URI> uniqueUris = new HashSet<>();
        Set<String> uniqueUdns = new HashSet<>();
        for (StaticUpnpDeviceEntry entry : entries) {
            if (!uniqueUris.add(entry.descriptorUri())) {
                throw new IllegalArgumentException("Duplicate static UPnP descriptor URL: " + entry.descriptorUri());
            }
            String udn = entry.explicitUdn();
            if (udn != null && !uniqueUdns.add(udn)) {
                throw new IllegalArgumentException("Duplicate static UPnP UDN pin: " + udn);
            }
        }
        this.parsedDevices = List.copyOf(entries);
    }

    private static List<StaticUpnpDeviceEntry> parseDeviceList(@Nullable List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<StaticUpnpDeviceEntry> entries = new ArrayList<>();
        for (String item : raw) {
            if (!item.isBlank()) {
                entries.add(StaticUpnpDeviceEntry.parse(item));
            }
        }
        return entries;
    }

    private static void checkBounds(int value, int min, int max, String param) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(
                    "Parameter '" + param + "' out of range [" + min + ".." + max + "]: " + value);
        }
    }
}
