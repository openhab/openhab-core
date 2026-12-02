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

import javax.jmdns.JmDNS;
import javax.jmdns.ServiceListener;

import org.eclipse.jdt.annotation.NonNullByDefault;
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
 */
@ExtendWith(MockitoExtension.class)
@NonNullByDefault
public class MDNSClientImplTest {

    private static final String SERVICE_TYPE = "_hap._tcp.local.";

    private @Mock @NonNullByDefault({}) NetworkAddressService networkAddressService;
    private @Mock @NonNullByDefault({}) ServiceListener listener;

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
