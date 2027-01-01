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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link StaticUpnpDeviceEntry} and {@link StaticUpnpConfig}.
 *
 * @author Pauli Anttila - Initial contribution
 */
@NonNullByDefault
class StaticUpnpDeviceEntryTest {

    @Test
    void parsesUrlOnlyEntryWithoutExplicitUdn() {
        StaticUpnpDeviceEntry entry = StaticUpnpDeviceEntry.parse("http://192.0.2.10:1400/xml/device_description.xml");
        assertEquals(URI.create("http://192.0.2.10:1400/xml/device_description.xml"), entry.descriptorUri());
        assertEquals("192.0.2.10", entry.descriptorUri().getHost());
        assertNull(entry.explicitUdn());
    }

    @Test
    void parsesPinnedUdnEntryAndStripsUuidPrefix() {
        StaticUpnpDeviceEntry entry = StaticUpnpDeviceEntry
                .parse("uuid:RINCON_000123456789|http://192.0.2.10:1400/device.xml");
        assertEquals("RINCON_000123456789", entry.explicitUdn());
        assertEquals(URI.create("http://192.0.2.10:1400/device.xml"), entry.descriptorUri());

        StaticUpnpDeviceEntry upper = StaticUpnpDeviceEntry
                .parse("UUID:RINCON_000123456789|http://192.0.2.10:1400/device.xml");
        assertEquals("RINCON_000123456789", upper.explicitUdn());
    }

    @Test
    void rejectsInvalidEntries() {
        assertThrows(IllegalArgumentException.class, () -> StaticUpnpDeviceEntry.parse(""));
        assertThrows(IllegalArgumentException.class, () -> StaticUpnpDeviceEntry.parse("ftp://192.0.2.10/device.xml"));
        assertThrows(IllegalArgumentException.class,
                () -> StaticUpnpDeviceEntry.parse("http://user:pass@192.0.2.10/device.xml"));
        assertThrows(IllegalArgumentException.class,
                () -> StaticUpnpDeviceEntry.parse("http://192.0.2.10/device.xml#frag"));
        assertThrows(IllegalArgumentException.class,
                () -> StaticUpnpDeviceEntry.parse("http://192.0.2.10:0/device.xml"));
        assertThrows(IllegalArgumentException.class,
                () -> StaticUpnpDeviceEntry.parse("http://192.0.2.10:70000/device.xml"));
        assertThrows(IllegalArgumentException.class,
                () -> StaticUpnpDeviceEntry.parse("bad udn|http://192.0.2.10/device.xml"));
    }

    @Test
    void configValidatesConstraintsAndDuplicates() {
        StaticUpnpConfig defaults = StaticUpnpConfig.defaults();
        assertEquals(300, defaults.refreshInterval);
        assertEquals(1800, defaults.registryTtl);
        assertEquals(2, defaults.failureThreshold);

        // Accepts List, String[], and comma-separated String
        StaticUpnpConfig fromList = StaticUpnpConfig
                .from(Map.of("devices", List.of("http://192.0.2.10/a.xml", "UDN1|http://192.0.2.11/b.xml")));
        assertEquals(2, fromList.deviceEntries().size());

        StaticUpnpConfig fromArray = StaticUpnpConfig
                .from(Map.of("devices", new String[] { "http://192.0.2.10/a.xml", "UDN1|http://192.0.2.11/b.xml" }));
        assertEquals(2, fromArray.deviceEntries().size());

        StaticUpnpConfig fromCsv = StaticUpnpConfig
                .from(Map.of("devices", "http://192.0.2.10/a.xml, UDN1|http://192.0.2.11/b.xml"));
        assertEquals(2, fromCsv.deviceEntries().size());

        // Preserves commas inside URLs when provided as a List and ignores null elements
        StaticUpnpConfig fromListWithComma = StaticUpnpConfig
                .from(Map.of("devices", Arrays.asList("http://192.0.2.10/a.xml?x=1,2", null)));
        assertEquals(1, fromListWithComma.deviceEntries().size());
        assertEquals(URI.create("http://192.0.2.10/a.xml?x=1,2"),
                fromListWithComma.deviceEntries().get(0).descriptorUri());

        // Rejects duplicate URLs
        assertThrows(IllegalArgumentException.class, () -> StaticUpnpConfig
                .from(Map.of("devices", List.of("http://192.0.2.10/a.xml", "http://192.0.2.10/a.xml"))));

        // Rejects duplicate explicit UDNs
        assertThrows(IllegalArgumentException.class, () -> StaticUpnpConfig
                .from(Map.of("devices", List.of("UDN1|http://192.0.2.10/a.xml", "UDN1|http://192.0.2.11/b.xml"))));

        // Rejects refresh * 2 > ttl
        assertThrows(IllegalArgumentException.class,
                () -> StaticUpnpConfig.from(Map.of("refreshInterval", 1000, "registryTtl", 1800)));

        // Rejects maxRetryInterval < refreshInterval
        assertThrows(IllegalArgumentException.class,
                () -> StaticUpnpConfig.from(Map.of("refreshInterval", 300, "maxRetryInterval", 60)));
    }
}
