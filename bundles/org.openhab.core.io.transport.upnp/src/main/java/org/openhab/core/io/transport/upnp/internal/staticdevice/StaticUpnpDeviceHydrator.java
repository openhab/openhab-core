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

import java.io.IOException;
import java.io.StringReader;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.jupnp.UpnpService;
import org.jupnp.UpnpServiceConfiguration;
import org.jupnp.binding.xml.DescriptorBindingException;
import org.jupnp.model.ValidationException;
import org.jupnp.model.meta.Icon;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.meta.RemoteService;
import org.jupnp.model.types.ServiceType;
import org.jupnp.model.types.UDN;

/**
 * Performs single-fetch validation and JUPnP hydration of static UPnP device descriptors and SCPD service documents.
 *
 * <p>
 * Unlike JUPnP's {@code RetrieveRemoteDescriptors}, this hydrator fetches the device XML once via
 * {@link StaticUpnpHttpClient}, validates its root UDN, {@code URLBase}, and all advertised service URLs before binding
 * the exact same bytes directly through JUPnP's {@code DeviceDescriptorBinder} and {@code ServiceDescriptorBinder}.
 * This eliminates time-of-check/time-of-use (TOCTOU) double fetches and prevents redirect bypasses.
 *
 * @author Pauli Anttila - Initial contribution
 */
@NonNullByDefault
public class StaticUpnpDeviceHydrator {

    private static final Set<String> SERVICE_URL_ELEMENTS = Set.of("SCPDURL", "controlURL", "eventSubURL");

    /**
     * Validated metadata extracted from a fetched UPnP device descriptor.
     */
    public record ProbedDescriptor(String udn, String friendlyName, String xml, int serviceCount) {
    }

    /**
     * Fetches, parses, and validates a UPnP device descriptor from {@code descriptorUri}.
     *
     * @throws IOException if the fetch fails, XML is malformed/unsafe, UDN is missing, or any URL leaves the host
     */
    public ProbedDescriptor probe(URI descriptorUri, StaticUpnpHttpClient client) throws IOException {
        String expectedHost = descriptorUri.getHost();
        if (expectedHost == null || expectedHost.isBlank()) {
            throw new IOException(
                    "Descriptor URI has no host: " + StaticUpnpHttpClient.sanitizeForLog(descriptorUri.toString()));
        }

        String xml = client.fetchXml(descriptorUri, expectedHost);
        ParsedDescriptorSummary summary = scanDescriptorXml(xml);

        String rawUdn = summary.rootUdn();
        if (rawUdn == null) {
            throw new IOException("UPnP descriptor is missing a root device UDN");
        }
        String udn = StaticUpnpDeviceEntry.stripUuidPrefix(rawUdn);
        if (udn.isEmpty()) {
            throw new IOException("UPnP descriptor contains an empty root device UDN");
        }
        if (StaticUpnpHttpClient.containsControlChars(udn)) {
            throw new IOException("UPnP descriptor contains control characters in root device UDN: "
                    + StaticUpnpHttpClient.sanitizeForLog(udn));
        }

        URI effectiveBase = descriptorUri;
        for (String rawUrlBase : summary.urlBases()) {
            URI resolvedBase = resolveAndCheckHost(descriptorUri, rawUrlBase, expectedHost, "URLBase");
            effectiveBase = resolvedBase;
        }
        for (String rawServiceUrl : summary.serviceUrls()) {
            resolveAndCheckHost(effectiveBase, rawServiceUrl, expectedHost, "service URL");
        }

        String rawFriendlyName = summary.friendlyName();
        String friendlyName = rawFriendlyName != null ? StaticUpnpHttpClient.sanitizeForLog(rawFriendlyName.trim())
                : "";
        return new ProbedDescriptor(udn, friendlyName, xml, summary.serviceCount());
    }

    /**
     * Hydrates a previously probed descriptor into a complete JUPnP {@link RemoteDevice} (including recursive embedded
     * devices and SCPD service descriptions) using {@code client} for all SCPD fetches.
     */
    RemoteDevice hydrate(ProbedDescriptor probed, URI descriptorUri, int ttlSeconds, @Nullable InetAddress localAddress,
            StaticUpnpHttpClient client, UpnpService upnpService)
            throws IOException, DescriptorBindingException, ValidationException {
        String expectedHost = descriptorUri.getHost();
        if (expectedHost == null || expectedHost.isBlank()) {
            throw new IOException("Descriptor URI has no host");
        }

        URL descriptorUrl = descriptorUri.toURL();
        RemoteDeviceIdentity identity = new RemoteDeviceIdentity(new UDN(probed.udn()), ttlSeconds, descriptorUrl, null,
                localAddress);
        RemoteDevice stub = new RemoteDevice(identity);

        UpnpServiceConfiguration config = upnpService.getConfiguration();
        RemoteDevice described = config.getDeviceDescriptorBinderUDA10().describe(stub, probed.xml());
        Map<URI, String> scpdCache = new HashMap<>();
        RemoteDevice hydrated = describeDeviceTree(described, expectedHost, config, client, scpdCache);

        if (!allServicesStayOnHost(hydrated, expectedHost)) {
            throw new IOException("Hydrated device contains a service URL outside configured host '"
                    + StaticUpnpHttpClient.sanitizeForLog(expectedHost) + "'");
        }
        return hydrated;
    }

    private RemoteDevice describeDeviceTree(RemoteDevice device, String expectedHost, UpnpServiceConfiguration config,
            StaticUpnpHttpClient client, Map<URI, String> scpdCache)
            throws IOException, DescriptorBindingException, ValidationException {
        List<RemoteService> filteredServices = filterExclusiveServices(device.getServices(),
                config.getExclusiveServiceTypes());
        List<RemoteService> describedServices = new ArrayList<>(filteredServices.size());

        for (RemoteService service : filteredServices) {
            URI scpdUri = resolveScpdUri(device, service);
            if (!StaticUpnpHttpClient.isAllowedTargetUri(scpdUri, expectedHost)) {
                throw new IOException(
                        "SCPD URL leaves configured host '" + StaticUpnpHttpClient.sanitizeForLog(expectedHost) + "': "
                                + StaticUpnpHttpClient.sanitizeForLog(scpdUri.toString()));
            }
            String scpdXml = scpdCache.get(scpdUri);
            if (scpdXml == null) {
                scpdXml = client.fetchXml(scpdUri, expectedHost);
                scpdCache.put(scpdUri, scpdXml);
            }
            try {
                RemoteService describedService = config.getServiceDescriptorBinderUDA10().describe(service, scpdXml);
                describedServices.add(describedService);
            } catch (DescriptorBindingException e) {
                throw new DescriptorBindingException("Failed to bind SCPD for service '"
                        + StaticUpnpHttpClient.sanitizeForLog(String.valueOf(service.getServiceId())) + "' from "
                        + StaticUpnpHttpClient.sanitizeForLog(scpdUri.toString()) + ": "
                        + StaticUpnpHttpClient.sanitizeForLog(e.getMessage()), e);
            }
        }

        List<RemoteDevice> describedEmbedded = new ArrayList<>();
        RemoteDevice[] embeddedDevices = device.getEmbeddedDevices();
        if (embeddedDevices != null) {
            for (RemoteDevice embedded : embeddedDevices) {
                describedEmbedded.add(describeDeviceTree(embedded, expectedHost, config, client, scpdCache));
            }
        }

        return device.newInstance(device.getIdentity().getUdn(), device.getVersion(), device.getType(),
                device.getDetails(), copyIcons(device.getIcons()), describedServices.toArray(new RemoteService[0]),
                describedEmbedded);
    }

    private static Icon[] copyIcons(Icon @Nullable [] icons) {
        if (icons == null || icons.length == 0) {
            return new Icon[0];
        }
        Icon[] copies = new Icon[icons.length];
        for (int i = 0; i < icons.length; i++) {
            copies[i] = icons[i].deepCopy();
        }
        return copies;
    }

    private static URI resolveScpdUri(RemoteDevice device, RemoteService service) throws IOException {
        URI descriptorUri = service.getDescriptorURI();
        if (descriptorUri == null) {
            throw new IOException("Service '"
                    + StaticUpnpHttpClient.sanitizeForLog(String.valueOf(service.getServiceId())) + "' has no SCPDURL");
        }
        URL normalized = device.normalizeURI(descriptorUri);
        try {
            return normalized.toURI();
        } catch (URISyntaxException e) {
            throw new IOException("Unusable SCPDURL for service '"
                    + StaticUpnpHttpClient.sanitizeForLog(String.valueOf(service.getServiceId())) + "': "
                    + StaticUpnpHttpClient.sanitizeForLog(normalized.toString()), e);
        }
    }

    private static List<RemoteService> filterExclusiveServices(RemoteService @Nullable [] services,
            ServiceType @Nullable [] exclusiveTypes) {
        if (services == null || services.length == 0) {
            return List.of();
        }
        if (exclusiveTypes == null || exclusiveTypes.length == 0) {
            return Arrays.asList(services);
        }
        List<RemoteService> matched = new ArrayList<>();
        for (RemoteService service : services) {
            for (ServiceType exclusive : exclusiveTypes) {
                if (service.getServiceType().implementsVersion(exclusive)) {
                    matched.add(service);
                    break;
                }
            }
        }
        return matched;
    }

    static boolean allServicesStayOnHost(RemoteDevice device, String expectedHost) {
        RemoteService[] services = device.findServices();
        if (services == null) {
            return true;
        }
        for (RemoteService service : services) {
            RemoteDevice owner = service.getDevice() != null ? service.getDevice() : device;
            if (!serviceUriStaysOnHost(owner, service.getDescriptorURI(), expectedHost)
                    || !serviceUriStaysOnHost(owner, service.getControlURI(), expectedHost)
                    || !serviceUriStaysOnHost(owner, service.getEventSubscriptionURI(), expectedHost)) {
                return false;
            }
        }
        return true;
    }

    private static boolean serviceUriStaysOnHost(RemoteDevice owner, @Nullable URI uri, String expectedHost) {
        if (uri == null) {
            return true;
        }
        if (!StaticUpnpHttpClient.isAllowedTargetUri(uri, expectedHost)) {
            return false;
        }
        try {
            URL normalized = owner.normalizeURI(uri);
            return StaticUpnpHttpClient.isAllowedTargetUri(normalized.toURI(), expectedHost);
        } catch (IllegalArgumentException | URISyntaxException e) {
            return false;
        }
    }

    private record ParsedDescriptorSummary(@Nullable String rootUdn, @Nullable String friendlyName,
            List<String> urlBases, List<String> serviceUrls, int serviceCount) {
    }

    private static ParsedDescriptorSummary scanDescriptorXml(String xml) throws IOException {
        XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, Boolean.TRUE);
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, Boolean.FALSE);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, Boolean.FALSE);
        factory.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, Boolean.FALSE);

        XMLStreamReader reader = null;
        try {
            reader = factory.createXMLStreamReader(new StringReader(xml));
            Deque<String> openElements = new ArrayDeque<>();
            String rootUdn = null;
            String friendlyName = null;
            List<String> urlBases = new ArrayList<>();
            List<String> serviceUrls = new ArrayList<>();
            int deviceDepth = 0;
            int serviceCount = 0;

            while (reader.hasNext()) {
                int event = reader.next();
                if (event == XMLStreamConstants.DTD) {
                    throw new IOException("DOCTYPE declarations are not allowed in UPnP descriptors");
                }
                if (event == XMLStreamConstants.START_ELEMENT) {
                    String localName = reader.getLocalName();
                    String parent = openElements.peek();
                    boolean isRootDeviceChild = deviceDepth == 1 && "device".equals(parent);

                    if (isRootDeviceChild && "UDN".equals(localName) && rootUdn == null) {
                        rootUdn = reader.getElementText();
                    } else if (isRootDeviceChild && "friendlyName".equals(localName) && friendlyName == null) {
                        friendlyName = reader.getElementText();
                    } else if ("URLBase".equals(localName)) {
                        String text = reader.getElementText().trim();
                        if (!text.isEmpty()) {
                            urlBases.add(text);
                        }
                    } else if ("service".equals(parent) && SERVICE_URL_ELEMENTS.contains(localName)) {
                        String text = reader.getElementText().trim();
                        if (!text.isEmpty()) {
                            serviceUrls.add(text);
                        }
                    } else {
                        openElements.push(localName);
                        if ("device".equals(localName)) {
                            deviceDepth++;
                        } else if ("service".equals(localName)) {
                            serviceCount++;
                        }
                    }
                } else if (event == XMLStreamConstants.END_ELEMENT && !openElements.isEmpty()) {
                    String closed = openElements.pop();
                    if ("device".equals(closed)) {
                        deviceDepth--;
                    }
                }
            }
            return new ParsedDescriptorSummary(rootUdn, friendlyName, urlBases, serviceUrls, serviceCount);
        } catch (XMLStreamException e) {
            throw new IOException("Invalid UPnP descriptor XML: " + StaticUpnpHttpClient.sanitizeForLog(e.getMessage()),
                    e);
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (XMLStreamException ignored) {
                    // Best-effort cleanup of in-memory StringReader stream
                }
            }
        }
    }

    private static URI resolveAndCheckHost(URI base, String rawReference, String expectedHost, String label)
            throws IOException {
        final URI ref;
        try {
            ref = new URI(rawReference);
        } catch (URISyntaxException e) {
            throw new IOException(
                    "UPnP descriptor has malformed " + label + ": " + StaticUpnpHttpClient.sanitizeForLog(rawReference),
                    e);
        }
        if (ref.getRawUserInfo() != null || ref.getRawFragment() != null) {
            throw new IOException("UPnP descriptor has disallowed " + label + ": "
                    + StaticUpnpHttpClient.sanitizeForLog(rawReference));
        }
        URI resolved = base.resolve(ref);
        if (!StaticUpnpHttpClient.isAllowedTargetUri(resolved, expectedHost) || resolved.getHost() == null) {
            throw new IOException("UPnP descriptor " + label + " points outside configured host '"
                    + StaticUpnpHttpClient.sanitizeForLog(expectedHost) + "': "
                    + StaticUpnpHttpClient.sanitizeForLog(resolved.toString()));
        }
        return resolved;
    }
}
