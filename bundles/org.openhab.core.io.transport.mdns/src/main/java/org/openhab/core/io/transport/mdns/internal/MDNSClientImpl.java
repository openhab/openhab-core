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

import java.io.IOException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import javax.jmdns.JmDNS;
import javax.jmdns.ServiceInfo;
import javax.jmdns.ServiceListener;

import org.openhab.core.io.transport.mdns.MDNSClient;
import org.openhab.core.io.transport.mdns.ServiceDescription;
import org.openhab.core.net.CidrAddress;
import org.openhab.core.net.NetworkAddressChangeListener;
import org.openhab.core.net.NetworkAddressService;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * This class starts the JmDNS and implements interface to register and unregister services.
 *
 * @author Victor Belov - Initial contribution
 * @author Gary Tse - Add NetworkAddressChangeListener to handle interface changes
 * @author Holger Friedrich - Keep service listeners on JmDNS instances created later on
 * @author Kai Kreuzer - Reconcile concurrent listener changes during replay
 */
@Component(immediate = true, service = MDNSClient.class)
public class MDNSClientImpl implements MDNSClient, NetworkAddressChangeListener {
    private static final int MAX_LABEL_LENGTH = 63;
    private static final Pattern IP_LITERAL = Pattern.compile("^[0-9.]+$|.*:.*");

    private final Logger logger = LoggerFactory.getLogger(MDNSClientImpl.class);

    private final Map<InetAddress, JmDNS> jmdnsInstances = new ConcurrentHashMap<>();

    private final Set<ServiceDescription> activeServices = ConcurrentHashMap.newKeySet();

    /**
     * Service listeners by service type, replayed on JmDNS instances created later on, e.g. when the network becomes
     * available after startup. Keep each type's set so that concurrent adds and removes use the same set.
     */
    private final Map<String, Set<ServiceListener>> serviceListeners = new ConcurrentHashMap<>();

    private final NetworkAddressService networkAddressService;

    /**
     * System host name (first DNS label) that is used as host name for all JmDNS instances, or null if it could not be
     * determined. If null, JmDNS derives the name itself from a reverse lookup of the interface address and falls back
     * to the IP address literal (e.g. 192-168-1-50.local.) if that lookup fails.
     */
    private final String hostName;

    @Activate
    public MDNSClientImpl(final @Reference NetworkAddressService networkAddressService) {
        this.networkAddressService = networkAddressService;
        this.hostName = determineHostName();
        logger.debug("mDNS host name: {}", hostName != null ? hostName : "<derived by JmDNS>");
    }

    /**
     * Determines the system host name without domain part.
     *
     * @return the host name or null if none could be determined or if it is only an IP address or "localhost"
     */
    static String determineHostName() {
        String name = null;
        try {
            name = InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException e) {
            // fall through to environment
        }
        if (!isUsableHostName(name)) {
            name = System.getenv("HOSTNAME");
        }
        if (!isUsableHostName(name)) {
            name = System.getenv("COMPUTERNAME");
        }
        if (!isUsableHostName(name)) {
            return null;
        }
        name = name.trim();
        int dot = name.indexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static boolean isUsableHostName(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        String lower = name.trim().toLowerCase(Locale.ROOT);
        int dot = lower.indexOf('.');
        if ((dot > 0 ? dot : lower.length()) > MAX_LABEL_LENGTH) {
            return false;
        }
        return !lower.equals("localhost") && !lower.startsWith("localhost.") && !IP_LITERAL.matcher(lower).matches();
    }

    Set<InetAddress> getAllInetAddresses() {
        final Set<InetAddress> addresses = new HashSet<>();
        Enumeration<NetworkInterface> itInterfaces;
        try {
            itInterfaces = NetworkInterface.getNetworkInterfaces();
        } catch (final SocketException e) {
            return addresses;
        }
        while (itInterfaces.hasMoreElements()) {
            final NetworkInterface iface = itInterfaces.nextElement();
            try {
                if (!iface.isUp() || iface.isLoopback() || iface.isPointToPoint()) {
                    continue;
                }
            } catch (final SocketException ex) {
                continue;
            }

            InetAddress primaryIPv4HostAddress = null;

            if (networkAddressService.isUseOnlyOneAddress()
                    && networkAddressService.getPrimaryIpv4HostAddress() != null) {
                final Enumeration<InetAddress> itAddresses = iface.getInetAddresses();
                while (itAddresses.hasMoreElements()) {
                    final InetAddress address = itAddresses.nextElement();
                    if (address.getHostAddress().equals(networkAddressService.getPrimaryIpv4HostAddress())) {
                        primaryIPv4HostAddress = address;
                        break;
                    }
                }
            }

            final Enumeration<InetAddress> itAddresses = iface.getInetAddresses();
            boolean ipv4addressAdded = false;
            boolean ipv6addressAdded = false;
            while (itAddresses.hasMoreElements()) {
                final InetAddress address = itAddresses.nextElement();
                if (address.isLoopbackAddress() || address.isLinkLocalAddress()
                        || (!networkAddressService.isUseIPv6() && address instanceof Inet6Address)) {
                    continue;
                }
                if (networkAddressService.isUseOnlyOneAddress()) {
                    // add only one address per interface and family
                    if (address instanceof Inet4Address) {
                        if (!ipv4addressAdded) {
                            if (primaryIPv4HostAddress != null) {
                                // use configured primary address instead of first one
                                addresses.add(primaryIPv4HostAddress);
                            } else {
                                addresses.add(address);
                            }
                            ipv4addressAdded = true;
                        }
                    } else if (address instanceof Inet6Address) {
                        if (!ipv6addressAdded) {
                            addresses.add(address);
                            ipv6addressAdded = true;
                        }
                    }
                } else {
                    addresses.add(address);
                }
            }
        }
        return addresses;
    }

    @Override
    public Set<JmDNS> getClientInstances() {
        return new HashSet<>(jmdnsInstances.values());
    }

    @Activate
    protected void activate() {
        networkAddressService.addNetworkAddressChangeListener(this);
        start();
    }

    private void start() {
        for (InetAddress address : getAllInetAddresses()) {
            createJmDNSByAddress(address);
        }
        for (ServiceDescription description : activeServices) {
            try {
                registerServiceInternal(description);
            } catch (IOException e) {
                logger.warn("Exception while registering service {}", description, e);
            }
        }
    }

    @Deactivate
    public void deactivate() {
        // stop network changes first, they would create new JmDNS instances after close()
        networkAddressService.removeNetworkAddressChangeListener(this);
        close();
        activeServices.clear();
        serviceListeners.clear();
    }

    @Override
    public void addServiceListener(String type, ServiceListener listener) {
        String serviceType = normalizeServiceType(type);
        Objects.requireNonNull(serviceListeners.computeIfAbsent(serviceType, t -> ConcurrentHashMap.newKeySet()))
                .add(listener);
        jmdnsInstances.values().forEach(jmdns -> updateServiceListener(jmdns, serviceType, listener));
    }

    @Override
    public void removeServiceListener(String type, ServiceListener listener) {
        String serviceType = normalizeServiceType(type);
        Set<ServiceListener> listeners = serviceListeners.get(serviceType);
        if (listeners != null) {
            listeners.remove(listener);
        }
        jmdnsInstances.values().forEach(jmdns -> updateServiceListener(jmdns, serviceType, listener));
    }

    /**
     * JmDNS keeps its service listeners by lower case type, so the replayed listeners must be kept the same way.
     */
    private static String normalizeServiceType(String type) {
        return type.toLowerCase(Locale.ROOT);
    }

    private void addServiceListeners(JmDNS jmdns) {
        serviceListeners.forEach((type, listeners) -> listeners.forEach(listener -> {
            // JmDNS reports cached services to the listener within this call, so a failing listener must not stop
            // the replay of the other listeners and the registration of the active services
            try {
                updateServiceListener(jmdns, type, listener);
            } catch (RuntimeException e) {
                logger.warn("Failed adding mDNS service listener for {} to {}", type, jmdns.getName(), e);
            }
        }));
    }

    private void updateServiceListener(JmDNS jmdns, String type, ServiceListener listener) {
        // JmDNS can call back into listeners synchronously. Apply without a lock, then check whether the
        // registration changed during the call, including while removing a listener. JmDNS adds the listener before
        // reporting the cached services, so the check is also needed if the listener fails on them.
        RuntimeException failure = null;
        boolean shouldRegister;
        do {
            shouldRegister = serviceListeners.getOrDefault(type, Set.of()).contains(listener);
            try {
                if (shouldRegister) {
                    jmdns.addServiceListener(type, listener);
                } else {
                    jmdns.removeServiceListener(type, listener);
                }
            } catch (RuntimeException e) {
                if (failure == null) {
                    failure = e;
                } else if (!failure.equals(e)) {
                    failure.addSuppressed(e);
                }
            }
        } while (shouldRegister != serviceListeners.getOrDefault(type, Set.of()).contains(listener));
        if (failure != null) {
            throw failure;
        }
    }

    @Override
    public void registerService(ServiceDescription description) throws IOException {
        activeServices.add(description);
        registerServiceInternal(description);
    }

    private void registerServiceInternal(ServiceDescription description) throws IOException {
        for (JmDNS instance : jmdnsInstances.values()) {
            logger.debug("Registering new service {} at {}:{} ({})", description.serviceType,
                    instance.getInetAddress().getHostAddress(), description.servicePort, instance.getName());
            // Create one ServiceInfo object for each JmDNS instance
            ServiceInfo serviceInfo = ServiceInfo.create(description.serviceType, description.serviceName,
                    description.servicePort, 0, 0, description.serviceProperties);
            instance.registerService(serviceInfo);
        }
    }

    @Override
    public void unregisterService(ServiceDescription description) {
        activeServices.remove(description);
        unregisterServiceInternal(description);
    }

    private void unregisterServiceInternal(ServiceDescription description) {
        for (JmDNS instance : jmdnsInstances.values()) {
            try {
                logger.debug("Unregistering service {} at {}:{} ({})", description.serviceType,
                        instance.getInetAddress().getHostAddress(), description.servicePort, instance.getName());
            } catch (IOException e) {
                logger.debug("Unregistering service {} ({})", description.serviceType, instance.getName());
            }
            ServiceInfo serviceInfo = ServiceInfo.create(description.serviceType, description.serviceName,
                    description.servicePort, 0, 0, description.serviceProperties);
            instance.unregisterService(serviceInfo);
        }
    }

    @Override
    public void unregisterAllServices() {
        activeServices.clear();
        for (JmDNS instance : jmdnsInstances.values()) {
            instance.unregisterAllServices();
        }
    }

    @Override
    public ServiceInfo[] list(String type) {
        ServiceInfo[] services = new ServiceInfo[0];
        for (JmDNS instance : jmdnsInstances.values()) {
            services = concatenate(services, instance.list(type));
        }
        return services;
    }

    @Override
    public ServiceInfo[] list(String type, Duration timeout) {
        ServiceInfo[] services = new ServiceInfo[0];
        for (JmDNS instance : jmdnsInstances.values()) {
            services = concatenate(services, instance.list(type, timeout.toMillis()));
        }
        return services;
    }

    @Override
    public void close() {
        for (JmDNS jmdns : jmdnsInstances.values()) {
            closeQuietly(jmdns);
            logger.debug("mDNS service has been stopped ({})", jmdns.getName());
        }
        jmdnsInstances.clear();
    }

    private void closeQuietly(JmDNS jmdns) {
        try {
            jmdns.close();
        } catch (IOException e) {
        }
    }

    /**
     * Concatenate two arrays of ServiceInfo
     *
     * @param a: the first array
     * @param b: the second array
     * @return an array of ServiceInfo
     */
    private ServiceInfo[] concatenate(ServiceInfo[] a, ServiceInfo[] b) {
        int aLen = a.length;
        int bLen = b.length;

        ServiceInfo[] c = new ServiceInfo[aLen + bLen];
        System.arraycopy(a, 0, c, 0, aLen);
        System.arraycopy(b, 0, c, aLen, bLen);

        return c;
    }

    private void createJmDNSByAddress(InetAddress address) {
        JmDNS jmdns;
        try {
            jmdns = createJmDNS(address);
        } catch (IOException e) {
            logger.debug("JmDNS instantiation failed ({})!", address.getHostAddress());
            return;
        }
        // publish the instance before the replay, so that a concurrent addServiceListener() either sees the
        // instance or has already recorded its listener for the replay
        JmDNS existing = jmdnsInstances.putIfAbsent(address, jmdns);
        if (existing != null) {
            // start() and onChanged() can race for the same address, an instance not in the map is never closed
            closeQuietly(jmdns);
            return;
        }
        logger.debug("mDNS service has been started ({} for IP {})", jmdns.getName(), address.getHostAddress());
        addServiceListeners(jmdns);
    }

    JmDNS createJmDNS(InetAddress address) throws IOException {
        return JmDNS.create(address, hostName);
    }

    @Override
    public void onChanged(List<CidrAddress> added, List<CidrAddress> removed) {
        logger.debug("ip address change: added {}, removed {}", added, removed);

        Set<InetAddress> filteredAddresses = getAllInetAddresses();

        // First check if there is really a jmdns instance to remove or add
        boolean changeRequired = false;
        for (InetAddress address : jmdnsInstances.keySet()) {
            if (!filteredAddresses.contains(address)) {
                changeRequired = true;
                break;
            }
        }
        if (!changeRequired) {
            for (InetAddress address : filteredAddresses) {
                JmDNS jmdns = jmdnsInstances.get(address);
                if (jmdns == null) {
                    changeRequired = true;
                    break;
                }
            }
        }
        if (!changeRequired) {
            logger.debug("mDNS services already OK for these ip addresses");
            return;
        }

        for (ServiceDescription description : activeServices) {
            unregisterServiceInternal(description);
        }
        for (InetAddress address : jmdnsInstances.keySet()) {
            if (!filteredAddresses.contains(address)) {
                JmDNS jmdns = jmdnsInstances.remove(address);
                if (jmdns != null) {
                    closeQuietly(jmdns);
                    logger.debug("mDNS service has been stopped ({} for IP {})", jmdns.getName(),
                            address.getHostAddress());
                }
            }
        }
        for (InetAddress address : filteredAddresses) {
            JmDNS jmdns = jmdnsInstances.get(address);
            if (jmdns == null) {
                createJmDNSByAddress(address);
            } else {
                logger.debug("mDNS service was already started ({} for IP {})", jmdns.getName(),
                        address.getHostAddress());
            }
        }
        for (ServiceDescription description : activeServices) {
            try {
                registerServiceInternal(description);
            } catch (IOException e) {
                logger.warn("Exception while registering service {}", description, e);
            }
        }
    }
}
