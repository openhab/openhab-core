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
package org.openhab.core.io.transport.upnp.internal.console;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jupnp.UpnpService;
import org.jupnp.model.meta.DeviceDetails;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.types.UDN;
import org.jupnp.registry.Registry;
import org.jupnp.registry.RegistryListener;
import org.mockito.ArgumentCaptor;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.io.console.Console;
import org.openhab.core.io.transport.upnp.internal.staticdevice.StaticUpnpDeviceHydrator;
import org.openhab.core.io.transport.upnp.internal.staticdevice.StaticUpnpDeviceManager;
import org.openhab.core.io.transport.upnp.internal.staticdevice.StaticUpnpDeviceManager.DeviceStatus;
import org.openhab.core.io.transport.upnp.internal.staticdevice.StaticUpnpDeviceManager.DeviceStatusState;

/**
 * Unit tests for {@link UpnpConsoleCommandExtension}.
 *
 * @author Pauli Anttila - Initial contribution
 */
@NonNullByDefault
class UpnpConsoleCommandExtensionTest {

    private @NonNullByDefault({}) UpnpService upnpService;
    private @NonNullByDefault({}) Registry registry;
    private @NonNullByDefault({}) StaticUpnpDeviceManager manager;
    private @NonNullByDefault({}) UpnpConsoleCommandExtension extension;
    private final List<String> output = new ArrayList<>();
    private final Console console = new Console() {
        @Override
        public void print(String s) {
            output.add(s);
        }

        @Override
        public void println(String s) {
            output.add(s);
        }

        @Override
        public void printUsage(String s) {
            output.add(s);
        }
    };

    @BeforeEach
    void setUp() {
        output.clear();
        upnpService = mock(UpnpService.class);
        registry = mock(Registry.class);
        manager = mock(StaticUpnpDeviceManager.class);
        when(upnpService.getRegistry()).thenReturn(registry);

        TimeZoneProvider tzProvider = () -> ZoneOffset.UTC;
        extension = new UpnpConsoleCommandExtension(upnpService, tzProvider);
        extension.setStaticDeviceManager(manager);
    }

    @Test
    void listsRegistryDevicesWithAddedAndLastSeenTimestamps() throws Exception {
        ArgumentCaptor<RegistryListener> listenerCaptor = ArgumentCaptor.forClass(RegistryListener.class);
        verify(registry).addListener(listenerCaptor.capture());

        RemoteDevice device = mock(RemoteDevice.class);
        RemoteDeviceIdentity identity = new RemoteDeviceIdentity(new UDN("RINCON_1234"), 1800,
                URI.create("http://192.0.2.10:1400/device.xml").toURL(), null, null);
        when(device.getIdentity()).thenReturn(identity);
        when(device.getDetails()).thenReturn(new DeviceDetails("Kitchen Speaker"));
        when(registry.getRemoteDevices()).thenReturn(List.of(device));

        listenerCaptor.getValue().remoteDeviceAdded(registry, device);
        listenerCaptor.getValue().remoteDeviceUpdated(registry, device);

        extension.execute(new String[] { "devices" }, console);

        assertTrue(output.stream()
                .anyMatch(l -> l.contains("RINCON_1234") && l.contains("Kitchen Speaker") && l.contains("1800s")));

        extension.deactivate();
        verify(registry).removeListener(listenerCaptor.getValue());
    }

    @Test
    void listsStaticDevicesProbesAndResetsPin() throws Exception {
        URI uri = URI.create("http://192.0.2.10:1400/device.xml");
        when(manager.getDeviceStatuses())
                .thenReturn(List.of(new DeviceStatus(uri, "RINCON_1234", DeviceStatusState.REGISTERED, 0, null,
                        Instant.parse("2026-12-19T11:00:00Z"), Instant.parse("2026-12-19T12:00:00Z"))));

        extension.execute(new String[] { "static" }, console);
        assertTrue(output.stream().anyMatch(l -> l.contains("Failures")));
        assertTrue(output.stream().anyMatch(l -> l.contains(uri.toString()) && l.contains("RINCON_1234")
                && l.contains("REGISTERED") && l.contains("2026-12-19 11:00:00") && l.contains("2026-12-19 12:00:00")));

        output.clear();
        when(manager.probe(uri))
                .thenReturn(new StaticUpnpDeviceHydrator.ProbedDescriptor("RINCON_1234", "Kitchen", "<root/>", 3));
        extension.execute(new String[] { "probe", uri.toString() }, console);
        assertTrue(output.stream().anyMatch(l -> l.contains("RINCON_1234|" + uri)));

        output.clear();
        when(manager.resetPin(uri.toString())).thenReturn(true);
        extension.execute(new String[] { "reset-pin", uri.toString() }, console);
        assertTrue(output.stream().anyMatch(l -> l.contains("Cleared pinned UDN")));

        // Tab completion for subcommands and reset-pin URLs
        List<String> subcmds = new ArrayList<>();
        extension.complete(new String[] { "" }, 0, 0, subcmds);
        List<String> trimmed = subcmds.stream().map(String::trim).toList();
        assertTrue(trimmed.containsAll(List.of("devices", "static", "probe", "reset-pin")));

        List<String> urls = new ArrayList<>();
        extension.complete(new String[] { "reset-pin", "" }, 1, 0, urls);
        assertTrue(urls.stream().map(String::trim).toList().contains(uri.toString()));
    }
}
