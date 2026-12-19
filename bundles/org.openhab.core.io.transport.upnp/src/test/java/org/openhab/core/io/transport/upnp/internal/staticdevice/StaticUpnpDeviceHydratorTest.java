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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jupnp.UpnpService;
import org.jupnp.UpnpServiceConfiguration;
import org.jupnp.binding.xml.UDA10DeviceDescriptorBinderImpl;
import org.jupnp.binding.xml.UDA10ServiceDescriptorBinderImpl;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteService;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * Unit tests for {@link StaticUpnpDeviceHydrator} covering single-fetch JUPnP 4 hydration, embedded devices, and
 * security checks.
 *
 * @author Pauli Anttila - Initial contribution
 */
@NonNullByDefault
class StaticUpnpDeviceHydratorTest {

    private static final String MINIMAL_SCPD = """
            <?xml version="1.0" encoding="UTF-8"?>
            <scpd xmlns="urn:schemas-upnp-org:service-1-0">
              <specVersion><major>1</major><minor>0</minor></specVersion>
              <actionList>
                <action><name>GetStatus</name></action>
              </actionList>
              <serviceStateTable>
                <stateVariable sendEvents="no"><name>Status</name><dataType>string</dataType></stateVariable>
              </serviceStateTable>
            </scpd>
            """;

    private @NonNullByDefault({}) HttpServer server;
    private String baseUrl = "";
    private final StaticUpnpDeviceHydrator hydrator = new StaticUpnpDeviceHydrator();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "text/xml; charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    @Test
    void hydratesRootAndEmbeddedDevicesWithSingleDeviceDescriptorFetch() throws Exception {
        AtomicInteger deviceHits = new AtomicInteger();
        AtomicInteger scpdHits = new AtomicInteger();

        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <root xmlns="urn:schemas-upnp-org:device-1-0">
                  <specVersion><major>1</major><minor>0</minor></specVersion>
                  <device>
                    <deviceType>urn:schemas-upnp-org:device:ZonePlayer:1</deviceType>
                    <friendlyName>Living Room</friendlyName>
                    <manufacturer>Test</manufacturer>
                    <modelName>Speaker</modelName>
                    <UDN>uuid:ROOT-DEVICE-001</UDN>
                    <iconList>
                      <icon>
                        <mimetype>image/png</mimetype>
                        <width>48</width>
                        <height>48</height>
                        <depth>24</depth>
                        <url>/img/icon-48.png</url>
                      </icon>
                    </iconList>
                    <serviceList>
                      <service>
                        <serviceType>urn:schemas-upnp-org:service:DeviceProperties:1</serviceType>
                        <serviceId>urn:upnp-org:serviceId:DeviceProperties</serviceId>
                        <SCPDURL>/scpd/shared.xml</SCPDURL>
                        <controlURL>/control/dp</controlURL>
                        <eventSubURL>/event/dp</eventSubURL>
                      </service>
                    </serviceList>
                    <deviceList>
                      <device>
                        <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
                        <friendlyName>Living Room Renderer</friendlyName>
                        <manufacturer>Test</manufacturer>
                        <modelName>Speaker</modelName>
                        <UDN>uuid:EMBEDDED-DEVICE-001</UDN>
                        <serviceList>
                          <service>
                            <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                            <serviceId>urn:upnp-org:serviceId:AVTransport</serviceId>
                            <SCPDURL>/scpd/shared.xml</SCPDURL>
                            <controlURL>/control/avt</controlURL>
                            <eventSubURL>/event/avt</eventSubURL>
                          </service>
                        </serviceList>
                      </device>
                    </deviceList>
                  </device>
                </root>
                """;

        server.createContext("/device.xml", exchange -> {
            deviceHits.incrementAndGet();
            respond(exchange, 200, xml);
        });
        server.createContext("/scpd/shared.xml", exchange -> {
            scpdHits.incrementAndGet();
            respond(exchange, 200, MINIMAL_SCPD);
        });

        UpnpService upnpService = mock(UpnpService.class);
        UpnpServiceConfiguration config = mock(UpnpServiceConfiguration.class);
        when(upnpService.getConfiguration()).thenReturn(config);
        when(config.getDeviceDescriptorBinderUDA10()).thenReturn(new UDA10DeviceDescriptorBinderImpl());
        when(config.getServiceDescriptorBinderUDA10()).thenReturn(new UDA10ServiceDescriptorBinderImpl());
        when(config.getExclusiveServiceTypes()).thenReturn(null);

        URI descriptorUri = URI.create(baseUrl + "/device.xml");
        InetAddress localAddr = InetAddress.getByName("127.0.0.1");

        try (StaticUpnpHttpClient client = new StaticUpnpHttpClient(1000, 2000, 65_536, null)) {
            StaticUpnpDeviceHydrator.ProbedDescriptor probed = hydrator.probe(descriptorUri, client);
            assertEquals("ROOT-DEVICE-001", probed.udn());
            assertEquals("Living Room", probed.friendlyName());
            assertEquals(2, probed.serviceCount());

            RemoteDevice hydrated = hydrator.hydrate(probed, descriptorUri, 1800, localAddr, client, upnpService);
            assertEquals("ROOT-DEVICE-001", hydrated.getIdentity().getUdn().getIdentifierString());
            assertEquals(localAddr, hydrated.getIdentity().getDiscoveredOnLocalAddress());
            assertEquals(1800, hydrated.getIdentity().getMaxAgeSeconds());

            RemoteService[] allServices = hydrated.findServices();
            assertEquals(2, allServices.length);
            for (RemoteService svc : allServices) {
                assertNotNull(svc.getAction("GetStatus"));
            }

            // Single device XML fetch (no TOCTOU double-fetch) and deduplicated SCPD fetch!
            assertEquals(1, deviceHits.get());
            assertEquals(1, scpdHits.get());
        }
    }

    @Test
    void extractsRootUdnEvenWhenEmbeddedDeviceAppearsFirst() throws Exception {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <root xmlns="urn:schemas-upnp-org:device-1-0">
                  <device>
                    <deviceList><device><UDN>uuid:EMBEDDED-FIRST</UDN></device></deviceList>
                    <UDN>uuid:ACTUAL-ROOT</UDN>
                  </device>
                </root>
                """;
        server.createContext("/ordered.xml", exchange -> respond(exchange, 200, xml));

        try (StaticUpnpHttpClient client = new StaticUpnpHttpClient(1000, 2000, 65_536, null)) {
            StaticUpnpDeviceHydrator.ProbedDescriptor probed = hydrator.probe(URI.create(baseUrl + "/ordered.xml"),
                    client);
            assertEquals("ACTUAL-ROOT", probed.udn());
        }
    }

    @Test
    void rejectsForeignUrlBaseEvenWithoutServicesAndRejectsDoctype() {
        String foreignUrlBaseXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <root xmlns="urn:schemas-upnp-org:device-1-0">
                  <URLBase>http://198.51.100.7:1400/</URLBase>
                  <device><UDN>uuid:TEST-1</UDN></device>
                </root>
                """;
        String xxeXml = "<?xml version=\"1.0\"?><!DOCTYPE d [<!ENTITY e SYSTEM \"file:///etc/passwd\">]>"
                + "<root><device><UDN>&e;</UDN></device></root>";
        String multiUrlBaseXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <root xmlns="urn:schemas-upnp-org:device-1-0">
                  <URLBase>%s/</URLBase>
                  <URLBase>http://198.51.100.7:1400/</URLBase>
                  <device><UDN>uuid:TEST-2</UDN></device>
                </root>
                """.formatted(baseUrl);
        String controlCharUdnXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <root xmlns="urn:schemas-upnp-org:device-1-0">
                  <device><UDN>uuid:TEST\nINJECT</UDN></device>
                </root>
                """;
        String embeddedForeignServiceXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <root xmlns="urn:schemas-upnp-org:device-1-0">
                  <device>
                    <UDN>uuid:ROOT-OK</UDN>
                    <deviceList>
                      <device>
                        <UDN>uuid:EMBEDDED-BAD</UDN>
                        <serviceList>
                          <service>
                            <SCPDURL>/ok.xml</SCPDURL>
                            <controlURL>http://198.51.100.9:80/evil</controlURL>
                            <eventSubURL>/ev</eventSubURL>
                          </service>
                        </serviceList>
                      </device>
                    </deviceList>
                  </device>
                </root>
                """;

        server.createContext("/urlbase.xml", exchange -> respond(exchange, 200, foreignUrlBaseXml));
        server.createContext("/xxe.xml", exchange -> respond(exchange, 200, xxeXml));
        server.createContext("/multi-urlbase.xml", exchange -> respond(exchange, 200, multiUrlBaseXml));
        server.createContext("/ctrl-udn.xml", exchange -> respond(exchange, 200, controlCharUdnXml));
        server.createContext("/embedded-foreign.xml", exchange -> respond(exchange, 200, embeddedForeignServiceXml));

        try (StaticUpnpHttpClient client = new StaticUpnpHttpClient(1000, 2000, 65_536, null)) {
            assertThrows(IOException.class, () -> hydrator.probe(URI.create(baseUrl + "/urlbase.xml"), client));
            assertThrows(IOException.class, () -> hydrator.probe(URI.create(baseUrl + "/xxe.xml"), client));
            assertThrows(IOException.class, () -> hydrator.probe(URI.create(baseUrl + "/multi-urlbase.xml"), client));
            assertThrows(IOException.class, () -> hydrator.probe(URI.create(baseUrl + "/ctrl-udn.xml"), client));
            assertThrows(IOException.class,
                    () -> hydrator.probe(URI.create(baseUrl + "/embedded-foreign.xml"), client));
        }
    }
}
