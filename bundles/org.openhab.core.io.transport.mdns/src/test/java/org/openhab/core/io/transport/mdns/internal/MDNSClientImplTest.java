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
package org.openhab.core.io.transport.mdns.internal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.jmdns.JmDNS;
import javax.jmdns.ServiceListener;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.openhab.core.net.NetworkAddressService;

/**
 * Tests for {@link MDNSClientImpl}.
 *
 * @author Holger Friedrich - Initial contribution
 * @author Kai Kreuzer - Cover concurrent listener removal and re-add during replay
 */
@ExtendWith(MockitoExtension.class)
@NonNullByDefault
public class MDNSClientImplTest {

    private static final String SERVICE_TYPE = "_hap._tcp.local.";
    private static final int TIMEOUT_SECONDS = 10;

    private @Mock @NonNullByDefault({}) NetworkAddressService networkAddressService;
    private @Mock @NonNullByDefault({}) ServiceListener listener;
    private @Mock @NonNullByDefault({}) JmDNS replayInstance;

    private @NonNullByDefault({}) TestMDNSClient client;
    private @NonNullByDefault({}) InetAddress address1;
    private @NonNullByDefault({}) InetAddress address2;

    @BeforeEach
    public void setUp() throws UnknownHostException {
        address1 = InetAddress.getByName("192.168.1.10");
        address2 = InetAddress.getByName("192.168.1.20");
        client = new TestMDNSClient(networkAddressService);
    }

    @AfterEach
    public void tearDown() {
        client.deactivate();
    }

    @Test
    public void listenerIsAddedToInstanceCreatedWhenNetworkBecomesAvailable() {
        client.activate();
        client.addServiceListener(SERVICE_TYPE, listener);
        assertTrue(client.getClientInstances().isEmpty());

        client.addresses = Set.of(address1);
        client.onChanged(List.of(), List.of());

        verify(client.instance(address1)).addServiceListener(SERVICE_TYPE, listener);
    }

    @Test
    public void removedListenerIsNotAddedToInstanceCreatedLater() {
        client.activate();
        client.addServiceListener(SERVICE_TYPE, listener);
        client.removeServiceListener(SERVICE_TYPE, listener);

        client.addresses = Set.of(address1);
        client.onChanged(List.of(), List.of());

        verify(client.instance(address1), never()).addServiceListener(any(), any());
    }

    @Test
    public void listenerMovesToNewInstanceWhenAddressChanges() throws IOException {
        client.addresses = Set.of(address1);
        client.activate();
        client.addServiceListener(SERVICE_TYPE, listener);
        JmDNS oldInstance = client.instance(address1);
        verify(oldInstance).addServiceListener(SERVICE_TYPE, listener);

        client.addresses = Set.of(address2);
        client.onChanged(List.of(), List.of());

        verify(client.instance(address2)).addServiceListener(SERVICE_TYPE, listener);
        verify(oldInstance).close();
        assertEquals(Set.of(client.instance(address2)), client.getClientInstances());
    }

    @Test
    public void listenerReaddedDuringReplayRemainsRegistered() throws Exception {
        client = spy(client);
        doReturn(replayInstance).when(client).createJmDNS(address1);
        AtomicBoolean registered = new AtomicBoolean();
        CountDownLatch replayAdded = new CountDownLatch(1);
        CountDownLatch finishReplayAdd = new CountDownLatch(1);
        CountDownLatch replayRemoving = new CountDownLatch(1);
        CountDownLatch finishReplayRemoval = new CountDownLatch(1);

        doAnswer(invocation -> {
            registered.set(true);
            replayAdded.countDown();
            assertTrue(finishReplayAdd.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            return null;
        }).doAnswer(invocation -> {
            registered.set(true);
            return null;
        }).when(replayInstance).addServiceListener(SERVICE_TYPE, listener);

        doAnswer(invocation -> {
            registered.set(false);
            return null;
        }).doAnswer(invocation -> {
            replayRemoving.countDown();
            assertTrue(finishReplayRemoval.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            registered.set(false);
            return null;
        }).when(replayInstance).removeServiceListener(SERVICE_TYPE, listener);

        client.activate();
        client.addServiceListener(SERVICE_TYPE, listener);
        client.addresses = Set.of(address1);

        Runnable refreshAddresses = () -> client.onChanged(List.of(), List.of());
        FutureTask<@Nullable Void> replay = new FutureTask<>(refreshAddresses, null);
        Thread.ofVirtual().start(replay);
        try {
            assertTrue(replayAdded.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "Replay did not attach the listener");
            client.removeServiceListener(SERVICE_TYPE, listener);
            finishReplayAdd.countDown();

            assertTrue(replayRemoving.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "Replay did not start cleanup");
            client.addServiceListener(SERVICE_TYPE, listener);
            finishReplayRemoval.countDown();

            replay.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            assertTrue(registered.get(), "Replay cleanup removed the re-added listener");
        } finally {
            finishReplayAdd.countDown();
            finishReplayRemoval.countDown();
            replay.cancel(true);
        }
    }

    // MDNSClientImpl is not null-annotated, so the overrides must not be either
    @NonNullByDefault({})
    private static class TestMDNSClient extends MDNSClientImpl {
        volatile Set<InetAddress> addresses = Set.of();
        private final Map<InetAddress, JmDNS> createdInstances = new ConcurrentHashMap<>();

        TestMDNSClient(NetworkAddressService networkAddressService) {
            super(networkAddressService);
        }

        @Override
        Set<InetAddress> getAllInetAddresses() {
            return addresses;
        }

        @Override
        JmDNS createJmDNS(InetAddress address) {
            JmDNS jmdns = mock(JmDNS.class);
            createdInstances.put(address, jmdns);
            return jmdns;
        }

        JmDNS instance(InetAddress address) {
            JmDNS jmdns = createdInstances.get(address);
            assertNotNull(jmdns, "no JmDNS instance created for " + address);
            return jmdns;
        }
    }
}
