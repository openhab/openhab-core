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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jupnp.UpnpService;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.types.UDN;
import org.jupnp.registry.Registry;
import org.openhab.core.io.transport.upnp.internal.staticdevice.StaticUpnpDeviceManager.DeviceStatusState;
import org.openhab.core.net.NetworkAddressService;
import org.openhab.core.storage.Storage;

/**
 * Unit tests for {@link StaticUpnpDeviceManager} covering TOFU UDN pinning, pin mismatch & reset, orphan pruning,
 * renewal, and failureThreshold backoff.
 *
 * @author Pauli Anttila - Initial contribution
 */
@NonNullByDefault
class StaticUpnpDeviceManagerTest {

    private @NonNullByDefault({}) UpnpService upnpService;
    private @NonNullByDefault({}) Registry registry;
    private @NonNullByDefault({}) NetworkAddressService networkAddressService;
    private @NonNullByDefault({}) ScheduledExecutorService scheduler;
    private @NonNullByDefault({}) StaticUpnpDeviceHydrator hydrator;
    private InMemoryStorage pinStorage = new InMemoryStorage();

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        upnpService = mock(UpnpService.class);
        registry = mock(Registry.class);
        networkAddressService = mock(NetworkAddressService.class);
        scheduler = mock(ScheduledExecutorService.class);
        hydrator = mock(StaticUpnpDeviceHydrator.class);
        pinStorage = new InMemoryStorage();

        when(upnpService.getRegistry()).thenReturn(registry);
        when(networkAddressService.getPrimaryIpv4HostAddress()).thenReturn("192.0.2.5");
        when(scheduler.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class)))
                .thenReturn(mock(ScheduledFuture.class));
    }

    @Test
    void pinsUdnOnFirstUseRenewsOnSubsequentCallsAndRejectsPinMismatch() throws Exception {
        URI uri = URI.create("http://192.0.2.10:1400/device.xml");
        StaticUpnpDeviceManager manager = new StaticUpnpDeviceManager(
                Map.of("devices", List.of(uri.toString()), "refreshInterval", 60, "registryTtl", 600,
                        "failureThreshold", 2, "maxRetryInterval", 120),
                upnpService, networkAddressService, pinStorage, scheduler, hydrator);

        StaticUpnpDeviceHydrator.ProbedDescriptor firstProbe = new StaticUpnpDeviceHydrator.ProbedDescriptor("UDN-A",
                "Speaker A", "<root/>", 1);
        RemoteDevice hydrated = mock(RemoteDevice.class);
        when(hydrator.probe(eq(uri), any())).thenReturn(firstProbe);
        when(registry.getRemoteDevice(new UDN("UDN-A"), true)).thenReturn(null);
        when(hydrator.hydrate(eq(firstProbe), eq(uri), eq(600), any(), any(), eq(upnpService))).thenReturn(hydrated);

        StaticUpnpDeviceManager.ManagedDevice managed = manager.getManagedDevice(uri);
        assertNotNull(managed);

        // 1. First contact: TOFU pins UDN-A and hydrates
        long delay1 = manager.reconcileDevice(managed);
        assertEquals(60, delay1);
        assertEquals("UDN-A", pinStorage.get(uri.toString()));
        assertEquals(DeviceStatusState.REGISTERED, manager.getDeviceStatuses().get(0).state());
        verify(registry).addDevice(hydrated);

        // 2. Subsequent contact: device is in registry -> renew via update() without re-hydrating
        when(registry.getRemoteDevice(new UDN("UDN-A"), true)).thenReturn(hydrated);
        when(registry.update(any(RemoteDeviceIdentity.class))).thenReturn(true);
        long delay2 = manager.reconcileDevice(managed);
        assertEquals(60, delay2);
        verify(registry, times(1)).update(any(RemoteDeviceIdentity.class));
        verify(hydrator, times(1)).hydrate(any(), any(), anyInt(), any(), any(), any());

        // 3. Device replaced with different UDN -> PIN_MISMATCH, maxBackoff, no registry update
        StaticUpnpDeviceHydrator.ProbedDescriptor replacedProbe = new StaticUpnpDeviceHydrator.ProbedDescriptor("UDN-B",
                "Speaker B", "<root/>", 1);
        when(hydrator.probe(eq(uri), any())).thenReturn(replacedProbe);
        long delay3 = manager.reconcileDevice(managed);
        assertEquals(120, delay3);
        assertEquals(DeviceStatusState.PIN_MISMATCH, manager.getDeviceStatuses().get(0).state());
        verify(registry, times(1)).update(any(RemoteDeviceIdentity.class));

        // 4. Reset pin allows new UDN-B to be pinned
        assertTrue(manager.resetPin(uri.toString()));
        assertFalse(manager.resetPin(uri.toString()));
        assertNull(pinStorage.get(uri.toString()));

        manager.deactivate();
    }

    @Test
    void appliesFailureThresholdAndBackoffAndPrunesOrphanPinsOnModified() throws Exception {
        URI uri = URI.create("http://192.0.2.20:1400/device.xml");
        pinStorage.put("http://192.0.2.99:1400/orphan.xml", "OLD-UDN");

        StaticUpnpDeviceManager manager = new StaticUpnpDeviceManager(
                Map.of("devices", List.of("UDN-20|" + uri), "refreshInterval", 60, "registryTtl", 600,
                        "failureThreshold", 2, "maxRetryInterval", 300),
                upnpService, networkAddressService, pinStorage, scheduler, hydrator);

        // Existing pins are preserved on @Activate (e.g. before ConfigAdmin binds optional config)
        assertEquals("OLD-UDN", pinStorage.get("http://192.0.2.99:1400/orphan.xml"));

        // Orphaned pins ARE pruned on @Modified
        manager.modified(Map.of("devices", List.of("UDN-20|" + uri), "refreshInterval", 60, "registryTtl", 600,
                "failureThreshold", 2, "maxRetryInterval", 300));
        assertNull(pinStorage.get("http://192.0.2.99:1400/orphan.xml"));

        when(hydrator.probe(eq(uri), any())).thenThrow(new IOException("Connection refused"));
        StaticUpnpDeviceManager.ManagedDevice managed = manager.getManagedDevice(uri);
        assertNotNull(managed);

        // 1st failure (< threshold=2) -> RETRYING at refreshInterval (60s)
        assertEquals(60, manager.reconcileDevice(managed));
        assertEquals(DeviceStatusState.RETRYING, manager.getDeviceStatuses().get(0).state());

        // 2nd failure (== threshold=2) -> UNAVAILABLE with exponential backoff (120s)
        assertEquals(120, manager.reconcileDevice(managed));
        assertEquals(DeviceStatusState.UNAVAILABLE, manager.getDeviceStatuses().get(0).state());

        // 3rd failure -> 240s backoff
        assertEquals(240, manager.reconcileDevice(managed));

        // Never calls registry.update() on failures
        verify(registry, never()).update(any());

        // Deactivate leaves registry untouched and unregisters network listener
        verify(networkAddressService).addNetworkAddressChangeListener(manager);
        manager.deactivate();
        verify(networkAddressService).removeNetworkAddressChangeListener(manager);
        verify(registry, never()).removeDevice(any(RemoteDevice.class));
        verify(registry, never()).removeDevice(any(UDN.class));
    }

    @Test
    void rehydratesOnPrimaryAddressChangeAndIgnoresStaleGeneration() throws Exception {
        URI uri = URI.create("http://192.0.2.30:1400/device.xml");
        StaticUpnpDeviceManager manager = new StaticUpnpDeviceManager(
                Map.of("devices", List.of("UDN-30|" + uri), "refreshInterval", 60, "registryTtl", 600), upnpService,
                networkAddressService, pinStorage, scheduler, hydrator);

        StaticUpnpDeviceManager.ManagedDevice managed = manager.getManagedDevice(uri);
        assertNotNull(managed);

        // Network address change schedules a debounced re-check
        manager.onPrimaryAddressChanged("192.0.2.5", "192.0.2.6");
        verify(scheduler).schedule(any(Runnable.class), eq(2L), eq(TimeUnit.SECONDS));

        // Existing device registered with old localAddress -> must re-hydrate when primary IP changes
        when(networkAddressService.getPrimaryIpv4HostAddress()).thenReturn("192.0.2.6");
        RemoteDevice existing = mock(RemoteDevice.class);
        RemoteDeviceIdentity oldIdentity = new RemoteDeviceIdentity(new UDN("UDN-30"), 600, uri.toURL(), null,
                InetAddress.getByName("192.0.2.5"));
        when(existing.getIdentity()).thenReturn(oldIdentity);
        when(registry.getRemoteDevice(new UDN("UDN-30"), true)).thenReturn(existing);

        StaticUpnpDeviceHydrator.ProbedDescriptor probed = new StaticUpnpDeviceHydrator.ProbedDescriptor("UDN-30",
                "Speaker 30", "<root/>", 1);
        RemoteDevice rehydrated = mock(RemoteDevice.class);
        when(hydrator.probe(eq(uri), any())).thenReturn(probed);
        when(hydrator.hydrate(eq(probed), eq(uri), eq(600), eq(InetAddress.getByName("192.0.2.6")), any(),
                eq(upnpService))).thenReturn(rehydrated);

        manager.reconcileDevice(managed);
        verify(registry, never()).update(any());
        verify(registry).removeDevice(existing);
        verify(registry).addDevice(rehydrated);

        // After @Modified, the old ManagedDevice generation must not touch registry or storage
        manager.modified(Map.of("devices", List.of()));
        manager.reconcileDevice(managed);
        verify(registry, times(1)).addDevice(any(RemoteDevice.class));

        manager.deactivate();
    }

    @Test
    void rehydratesWhenDescriptorUrlChangesAndRejectsDuplicateUdnOwner() throws Exception {
        URI oldUri = URI.create("http://192.0.2.40:1400/old.xml");
        URI newUri = URI.create("http://192.0.2.40:1401/new.xml");
        URI duplicateUri = URI.create("http://192.0.2.41:1400/dup.xml");

        StaticUpnpDeviceManager manager = new StaticUpnpDeviceManager(Map.of("devices",
                List.of(newUri.toString(), duplicateUri.toString()), "refreshInterval", 60, "registryTtl", 600),
                upnpService, networkAddressService, pinStorage, scheduler, hydrator);

        StaticUpnpDeviceManager.ManagedDevice primary = manager.getManagedDevice(newUri);
        StaticUpnpDeviceManager.ManagedDevice duplicate = manager.getManagedDevice(duplicateUri);
        assertNotNull(primary);
        assertNotNull(duplicate);

        // Existing device registered under old port/path on same host & same localAddress -> must replace
        RemoteDevice existing = mock(RemoteDevice.class);
        RemoteDeviceIdentity oldIdentity = new RemoteDeviceIdentity(new UDN("UDN-40"), 600, oldUri.toURL(), null,
                InetAddress.getByName("192.0.2.5"));
        when(existing.getIdentity()).thenReturn(oldIdentity);
        when(registry.getRemoteDevice(new UDN("UDN-40"), true)).thenReturn(existing);

        StaticUpnpDeviceHydrator.ProbedDescriptor probed = new StaticUpnpDeviceHydrator.ProbedDescriptor("UDN-40",
                "Speaker 40", "<root/>", 1);
        RemoteDevice rehydrated = mock(RemoteDevice.class);
        when(hydrator.probe(eq(newUri), any())).thenReturn(probed);
        when(hydrator.probe(eq(duplicateUri), any())).thenReturn(probed);
        when(hydrator.hydrate(eq(probed), eq(newUri), eq(600), eq(InetAddress.getByName("192.0.2.5")), any(),
                eq(upnpService))).thenReturn(rehydrated);

        manager.reconcileDevice(primary);
        verify(registry, never()).update(any());
        verify(registry).removeDevice(existing);
        verify(registry).addDevice(rehydrated);

        // Second URL-only entry resolving to the same root UDN must be rejected as a conflict
        manager.reconcileDevice(duplicate);
        assertNull(pinStorage.get(duplicateUri.toString()));
        verify(registry, times(1)).addDevice(any(RemoteDevice.class));
        assertTrue(manager.getDeviceStatuses().stream().anyMatch(s -> {
            String err = s.lastError();
            return s.descriptorUri().equals(duplicateUri) && s.state() == DeviceStatusState.RETRYING && err != null
                    && err.contains("already owned");
        }));

        manager.deactivate();
    }

    @Test
    void recordsConfigurationErrorOnInvalidConfig() {
        StaticUpnpDeviceManager manager = new StaticUpnpDeviceManager(
                Map.of("devices", List.of("ftp://192.0.2.10/a.xml")), upnpService, networkAddressService, pinStorage,
                scheduler, hydrator);
        assertTrue(manager.getConfigurationError() != null);
        assertTrue(manager.getDeviceStatuses().isEmpty());
        manager.deactivate();
    }

    private static final class InMemoryStorage implements Storage<String> {
        private final Map<String, String> data = new ConcurrentHashMap<>();

        @Override
        public @Nullable String put(String key, @Nullable String value) {
            if (value == null) {
                return data.remove(key);
            }
            return data.put(key, value);
        }

        @Override
        public @Nullable String remove(String key) {
            return data.remove(key);
        }

        @Override
        public boolean containsKey(String key) {
            return data.containsKey(key);
        }

        @Override
        public @Nullable String get(String key) {
            return data.get(key);
        }

        @Override
        public Collection<String> getKeys() {
            return data.keySet();
        }

        @Override
        public Collection<@Nullable String> getValues() {
            return new java.util.ArrayList<>(data.values());
        }
    }
}
