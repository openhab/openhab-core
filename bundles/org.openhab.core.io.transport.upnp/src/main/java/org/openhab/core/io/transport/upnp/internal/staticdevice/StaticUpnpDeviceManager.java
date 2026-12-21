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
import java.net.InetAddress;
import java.net.URI;
import java.net.URL;
import java.net.UnknownHostException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.jupnp.UpnpService;
import org.jupnp.binding.xml.DescriptorBindingException;
import org.jupnp.model.ValidationException;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.meta.RemoteDeviceIdentity;
import org.jupnp.model.types.UDN;
import org.jupnp.registry.RegistrationException;
import org.jupnp.registry.Registry;
import org.openhab.core.common.ThreadPoolManager;
import org.openhab.core.config.core.ConfigurableService;
import org.openhab.core.net.CidrAddress;
import org.openhab.core.net.NetworkAddressChangeListener;
import org.openhab.core.net.NetworkAddressService;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.osgi.framework.Constants;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Manages operator-configured static UPnP devices in openHAB's JUPnP {@link Registry}.
 *
 * <p>
 * Uses per-device event-driven scheduling on {@link ThreadPoolManager}, lazy {@link StaticUpnpHttpClient} lifecycle
 * (zero overhead when unconfigured), TOFU UDN pinning via {@link StorageService}, and single-fetch hydration via
 * {@link StaticUpnpDeviceHydrator}.
 *
 * @author Pauli Anttila - Initial contribution
 */
@NonNullByDefault
@ConfigurableService(category = "system", label = "Static UPnP Devices", description_uri = "system:upnp-static")
@Component(immediate = true, service = StaticUpnpDeviceManager.class, configurationPid = StaticUpnpDeviceManager.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL, property = Constants.SERVICE_PID
        + "=" + StaticUpnpDeviceManager.CONFIGURATION_PID)
public class StaticUpnpDeviceManager implements NetworkAddressChangeListener {

    public static final String CONFIGURATION_PID = "org.openhab.upnp.static";
    static final String PIN_STORAGE_NAME = "org.openhab.upnp.static.pins";
    private static final String POOL_NAME = "upnp-static";
    private static final long NETWORK_CHANGE_DEBOUNCE_SECONDS = 2;

    /**
     * Registration state of a configured static device.
     */
    public enum DeviceStatusState {
        PENDING,
        REGISTERED,
        RETRYING,
        UNAVAILABLE,
        PIN_MISMATCH
    }

    /**
     * Immutable status snapshot for console/diagnostics display.
     */
    public record DeviceStatus(URI descriptorUri, @Nullable String pinnedUdn, DeviceStatusState state,
            int consecutiveFailures, @Nullable String lastError, @Nullable Instant registeredAt,
            @Nullable Instant lastSuccess) {
    }

    private final Logger logger = LoggerFactory.getLogger(StaticUpnpDeviceManager.class);

    private final UpnpService upnpService;
    private final NetworkAddressService networkAddressService;
    private final Storage<String> pinStorage;
    private final ScheduledExecutorService scheduler;
    private final StaticUpnpDeviceHydrator hydrator;

    private final Object lifecycleLock = new Object();
    private final Map<URI, ManagedDevice> managedDevices = new LinkedHashMap<>();
    private final Map<String, URI> udnOwners = new HashMap<>();

    private volatile StaticUpnpConfig config = StaticUpnpConfig.defaults();
    private volatile @Nullable String configurationError;
    private @Nullable StaticUpnpHttpClient httpClient;
    private @Nullable ScheduledFuture<?> networkDebounceTask;
    private volatile boolean active;
    private long configGeneration;

    @Activate
    public StaticUpnpDeviceManager(final @Nullable Map<String, Object> properties,
            final @Reference UpnpService upnpService, final @Reference NetworkAddressService networkAddressService,
            final @Reference StorageService storageService) {
        this(properties, upnpService, networkAddressService, storageService.getStorage(PIN_STORAGE_NAME),
                ThreadPoolManager.getScheduledPool(POOL_NAME), new StaticUpnpDeviceHydrator());
    }

    StaticUpnpDeviceManager(@Nullable Map<String, Object> properties, UpnpService upnpService,
            NetworkAddressService networkAddressService, Storage<String> pinStorage, ScheduledExecutorService scheduler,
            StaticUpnpDeviceHydrator hydrator) {
        this.upnpService = upnpService;
        this.networkAddressService = networkAddressService;
        this.pinStorage = pinStorage;
        this.scheduler = scheduler;
        this.hydrator = hydrator;
        this.active = true;
        this.networkAddressService.addNetworkAddressChangeListener(this);
        applyConfiguration(properties, false);
    }

    @Modified
    protected void modified(@Nullable Map<String, Object> properties) {
        applyConfiguration(properties, true);
    }

    @Deactivate
    protected void deactivate() {
        networkAddressService.removeNetworkAddressChangeListener(this);
        StaticUpnpHttpClient clientToClose;
        synchronized (lifecycleLock) {
            active = false;
            configGeneration++;
            clientToClose = stopManagedDevicesLocked();
        }
        closeQuietly(clientToClose);
        // Deliberately do not remove devices from JUPnP Registry so SSDP-discovered devices are never disturbed.
        logger.debug("Static UPnP device manager deactivated");
    }

    private void applyConfiguration(@Nullable Map<String, Object> properties, boolean pruneOrphans) {
        StaticUpnpConfig newConfig;
        try {
            newConfig = StaticUpnpConfig.from(properties);
        } catch (IllegalArgumentException e) {
            logger.error("Invalid static UPnP configuration; disabling static UPnP registrar: {}", e.getMessage());
            StaticUpnpHttpClient clientToClose;
            synchronized (lifecycleLock) {
                this.configurationError = e.getMessage();
                configGeneration++;
                clientToClose = stopManagedDevicesLocked();
            }
            closeQuietly(clientToClose);
            return;
        }

        StaticUpnpHttpClient clientToClose;
        boolean shouldPrune;
        synchronized (lifecycleLock) {
            if (!active) {
                return;
            }
            this.configurationError = null;
            configGeneration++;
            clientToClose = stopManagedDevicesLocked();
            this.config = newConfig;
            shouldPrune = pruneOrphans;

            if (!newConfig.deviceEntries().isEmpty()) {
                this.httpClient = new StaticUpnpHttpClient(newConfig);
                long generation = this.configGeneration;

                for (StaticUpnpDeviceEntry entry : newConfig.deviceEntries()) {
                    String explicitUdn = entry.explicitUdn();
                    if (explicitUdn != null) {
                        udnOwners.put(explicitUdn, entry.descriptorUri());
                    }
                }
                for (StaticUpnpDeviceEntry entry : newConfig.deviceEntries()) {
                    ManagedDevice managed = new ManagedDevice(entry, generation);
                    managedDevices.put(entry.descriptorUri(), managed);
                    scheduleDeviceLocked(managed, 0);
                }

                logger.info("Static UPnP device manager started with {} device(s) (refresh={}s, ttl={}s)",
                        newConfig.deviceEntries().size(), newConfig.refreshInterval, newConfig.registryTtl);
            } else {
                logger.debug("No static UPnP devices configured; idle");
            }
        }
        closeQuietly(clientToClose);
        if (shouldPrune) {
            pruneOrphanedPins(newConfig.deviceEntries());
        }
    }

    private void pruneOrphanedPins(List<StaticUpnpDeviceEntry> entries) {
        Set<String> activeUrls = new HashSet<>();
        for (StaticUpnpDeviceEntry entry : entries) {
            if (entry.explicitUdn() == null) {
                activeUrls.add(entry.descriptorUri().toString());
            }
        }
        for (String key : List.copyOf(pinStorage.getKeys())) {
            if (!activeUrls.contains(key)) {
                pinStorage.remove(key);
                logger.debug("Removed orphaned static UPnP UDN pin for {}", key);
            }
        }
    }

    private void scheduleDeviceLocked(ManagedDevice managed, long delaySeconds) {
        if (!active || managed.generation != configGeneration) {
            return;
        }
        if (managed.inFlight) {
            if (delaySeconds == 0) {
                managed.rerunRequested = true;
            }
            return;
        }
        ScheduledFuture<?> existing = managed.scheduledTask;
        if (existing != null) {
            existing.cancel(false);
        }
        managed.scheduledTask = scheduler.schedule(() -> reconcileSafely(managed), delaySeconds, TimeUnit.SECONDS);
    }

    private void reconcileSafely(ManagedDevice managed) {
        long startPinGen;
        synchronized (lifecycleLock) {
            if (!isCurrentLocked(managed) || managed.inFlight) {
                return;
            }
            managed.inFlight = true;
            managed.rerunRequested = false;
            startPinGen = managed.pinGeneration;
        }
        long nextDelaySeconds = this.config.refreshInterval;
        try {
            nextDelaySeconds = reconcileDevice(managed);
        } catch (RuntimeException e) {
            logger.warn("Unexpected error reconciling static UPnP device '{}': {}", managed.entry.descriptorUri(),
                    e.getMessage(), e);
            nextDelaySeconds = recordFailure(managed, startPinGen,
                    "Unexpected error: " + StaticUpnpHttpClient.sanitizeForLog(e.getMessage()));
        } finally {
            synchronized (lifecycleLock) {
                managed.inFlight = false;
                if (isCurrentLocked(managed)) {
                    long delay = managed.rerunRequested ? 0 : nextDelaySeconds;
                    managed.rerunRequested = false;
                    scheduleDeviceLocked(managed, delay);
                }
            }
        }
    }

    private boolean isCurrent(ManagedDevice managed, long expectedPinGen) {
        synchronized (lifecycleLock) {
            return isCurrentLocked(managed) && managed.pinGeneration == expectedPinGen;
        }
    }

    private boolean isCurrentLocked(ManagedDevice managed) {
        return active && managed.generation == configGeneration
                && managedDevices.get(managed.entry.descriptorUri()) == managed;
    }

    @Nullable
    ManagedDevice getManagedDevice(URI descriptorUri) {
        synchronized (lifecycleLock) {
            return managedDevices.get(descriptorUri);
        }
    }

    long reconcileDevice(ManagedDevice managed) {
        StaticUpnpConfig currentConfig = this.config;
        StaticUpnpHttpClient client;
        long startPinGen;
        synchronized (lifecycleLock) {
            if (!isCurrentLocked(managed)) {
                return currentConfig.refreshInterval;
            }
            client = this.httpClient;
            startPinGen = managed.pinGeneration;
        }
        if (client == null) {
            return currentConfig.refreshInterval;
        }

        URI descriptorUri = managed.entry.descriptorUri();
        final StaticUpnpDeviceHydrator.ProbedDescriptor probed;
        try {
            probed = hydrator.probe(descriptorUri, client);
        } catch (IOException e) {
            String message = e.getMessage();
            return recordFailure(managed, startPinGen, message != null ? message : e.getClass().getSimpleName());
        }

        if (!isCurrent(managed, startPinGen)) {
            return currentConfig.refreshInterval;
        }

        String sanitizedProbedUdn = StaticUpnpHttpClient.sanitizeForLog(probed.udn());
        String expectedUdn = resolveExpectedUdn(managed.entry);
        if (expectedUdn != null && !expectedUdn.equals(probed.udn())) {
            return recordPinMismatch(managed, startPinGen, expectedUdn, sanitizedProbedUdn, currentConfig);
        }

        URI owner = claimUdnOwner(managed, startPinGen, probed.udn());
        if (owner == null) {
            return currentConfig.refreshInterval;
        }
        if (!owner.equals(descriptorUri)) {
            return recordFailure(managed, startPinGen,
                    "UDN '" + sanitizedProbedUdn + "' is already owned by static UPnP entry '" + owner + "'");
        }

        if (expectedUdn == null) {
            // TOFU: pin first observed root UDN for URL-only entries
            pinStorage.put(descriptorUri.toString(), probed.udn());
            expectedUdn = probed.udn();
            logger.info("Pinned UDN '{}' for static UPnP device at {}", sanitizedProbedUdn, descriptorUri);
        }

        UDN udn = new UDN(expectedUdn);
        InetAddress localAddress = resolveLocalAddress();
        Registry registry = upnpService.getRegistry();
        RemoteDevice existing = registry.getRemoteDevice(udn, true);

        if (existing != null && existingMatches(existing, descriptorUri, localAddress)) {
            try {
                URL descriptorUrl = descriptorUri.toURL();
                RemoteDeviceIdentity identity = new RemoteDeviceIdentity(udn, currentConfig.registryTtl, descriptorUrl,
                        null, localAddress);
                if (!isCurrent(managed, startPinGen)) {
                    return currentConfig.refreshInterval;
                }
                if (registry.update(identity)) {
                    recordSuccess(managed, startPinGen, expectedUdn, false);
                    return currentConfig.refreshInterval;
                }
            } catch (IOException e) {
                return recordFailure(managed, startPinGen, "Invalid descriptor URL: " + e.getMessage());
            }
        }

        try {
            RemoteDevice hydrated = hydrator.hydrate(probed, descriptorUri, currentConfig.registryTtl, localAddress,
                    client, upnpService);
            if (!isCurrent(managed, startPinGen)) {
                return currentConfig.refreshInterval;
            }
            if (existing != null) {
                // JUPnP's Registry.addDevice() ignores additions if the UDN is already registered,
                // so remove the stale RemoteDevice first when replacing it (e.g. after a local IP change).
                registry.removeDevice(existing);
            }
            registry.addDevice(hydrated);
            recordSuccess(managed, startPinGen, expectedUdn, true);
            return currentConfig.refreshInterval;
        } catch (IOException | DescriptorBindingException | ValidationException | RegistrationException e) {
            return recordFailure(managed, startPinGen,
                    "Hydration failed: " + StaticUpnpHttpClient.sanitizeForLog(e.getMessage()));
        }
    }

    private long recordPinMismatch(ManagedDevice managed, long startPinGen, String expectedUdn,
            String sanitizedProbedUdn, StaticUpnpConfig currentConfig) {
        String sanitizedExpectedUdn = StaticUpnpHttpClient.sanitizeForLog(expectedUdn);
        boolean wasPinMismatch;
        synchronized (lifecycleLock) {
            if (!isCurrentLocked(managed) || managed.pinGeneration != startPinGen) {
                return currentConfig.refreshInterval;
            }
            wasPinMismatch = managed.state == DeviceStatusState.PIN_MISMATCH;
            managed.consecutiveFailures++;
            managed.state = DeviceStatusState.PIN_MISMATCH;
            managed.lastError = "Expected UDN '" + sanitizedExpectedUdn + "' but device declared '" + sanitizedProbedUdn
                    + "'";
        }
        URI descriptorUri = managed.entry.descriptorUri();
        String hint = managed.entry.explicitUdn() == null
                ? " If the device was replaced, run 'openhab:upnp reset-pin " + descriptorUri + "'."
                : "";
        if (!wasPinMismatch) {
            logger.error("Refusing static UPnP device at {}: expected UDN '{}' but found '{}'.{}", descriptorUri,
                    sanitizedExpectedUdn, sanitizedProbedUdn, hint);
        } else {
            logger.debug("Still refusing static UPnP device at {}: expected UDN '{}' but found '{}'.", descriptorUri,
                    sanitizedExpectedUdn, sanitizedProbedUdn);
        }
        return currentConfig.maxRetryInterval;
    }

    private @Nullable URI claimUdnOwner(ManagedDevice managed, long startPinGen, String udn) {
        synchronized (lifecycleLock) {
            if (!isCurrentLocked(managed) || managed.pinGeneration != startPinGen) {
                return null;
            }
            URI existingOwner = udnOwners.putIfAbsent(udn, managed.entry.descriptorUri());
            return existingOwner != null ? existingOwner : managed.entry.descriptorUri();
        }
    }

    private static boolean existingMatches(RemoteDevice existing, URI descriptorUri,
            @Nullable InetAddress localAddress) {
        RemoteDeviceIdentity identity = existing.getIdentity();
        if (identity == null) {
            return true;
        }
        if (!Objects.equals(identity.getDiscoveredOnLocalAddress(), localAddress)) {
            return false;
        }
        URL existingUrl = identity.getDescriptorURL();
        return existingUrl == null || descriptorUri.toString().equals(existingUrl.toString());
    }

    private void recordSuccess(ManagedDevice managed, long startPinGen, String udn, boolean newlyRegistered) {
        boolean wasUnavailable;
        synchronized (lifecycleLock) {
            if (!isCurrentLocked(managed) || managed.pinGeneration != startPinGen) {
                return;
            }
            wasUnavailable = managed.consecutiveFailures > 0 || managed.state != DeviceStatusState.REGISTERED;
            Instant now = Instant.now();
            if (newlyRegistered || managed.registeredAt == null) {
                managed.registeredAt = now;
            }
            managed.consecutiveFailures = 0;
            managed.state = DeviceStatusState.REGISTERED;
            managed.lastError = null;
            managed.lastSuccess = now;
        }
        if (wasUnavailable) {
            logger.info("Static UPnP device '{}' is registered from {}", StaticUpnpHttpClient.sanitizeForLog(udn),
                    managed.entry.descriptorUri());
        }
    }

    private long recordFailure(ManagedDevice managed, long startPinGen, String reason) {
        StaticUpnpConfig currentConfig = this.config;
        int failures;
        int threshold = currentConfig.failureThreshold;
        synchronized (lifecycleLock) {
            if (!isCurrentLocked(managed) || managed.pinGeneration != startPinGen) {
                return currentConfig.refreshInterval;
            }
            managed.consecutiveFailures++;
            failures = managed.consecutiveFailures;
            managed.lastError = reason;
            managed.state = failures < threshold ? DeviceStatusState.RETRYING : DeviceStatusState.UNAVAILABLE;
        }

        if (failures < threshold) {
            long delay = currentConfig.refreshInterval;
            logger.debug("Static UPnP device '{}' failed ({}/{}): {}. Retrying in {}s", managed.entry.descriptorUri(),
                    failures, threshold, reason, delay);
            return delay;
        }

        long exponent = Math.min(failures - threshold + 1L, 10L);
        long delay = Math.min(currentConfig.maxRetryInterval, currentConfig.refreshInterval * (1L << exponent));
        if (failures == threshold) {
            logger.warn("Static UPnP device '{}' is unavailable ({} consecutive failures): {}. Retrying in {}s",
                    managed.entry.descriptorUri(), failures, reason, delay);
        } else {
            logger.debug("Static UPnP device '{}' still unavailable: {}. Retrying in {}s",
                    managed.entry.descriptorUri(), reason, delay);
        }
        return delay;
    }

    private @Nullable String resolveExpectedUdn(StaticUpnpDeviceEntry entry) {
        String explicit = entry.explicitUdn();
        if (explicit != null) {
            return explicit;
        }
        return pinStorage.get(entry.descriptorUri().toString());
    }

    private @Nullable InetAddress resolveLocalAddress() {
        String primaryIp = networkAddressService.getPrimaryIpv4HostAddress();
        if (primaryIp == null || primaryIp.isBlank()) {
            return null;
        }
        try {
            return InetAddress.getByName(primaryIp);
        } catch (UnknownHostException e) {
            logger.debug("Could not resolve primary IPv4 address '{}'", primaryIp, e);
            return null;
        }
    }

    @Override
    public void onChanged(List<CidrAddress> added, List<CidrAddress> removed) {
        scheduleDebouncedRecheck();
    }

    @Override
    public void onPrimaryAddressChanged(@Nullable String oldPrimaryAddress, @Nullable String newPrimaryAddress) {
        scheduleDebouncedRecheck();
    }

    private void scheduleDebouncedRecheck() {
        synchronized (lifecycleLock) {
            if (!active || managedDevices.isEmpty()) {
                return;
            }
            ScheduledFuture<?> existing = networkDebounceTask;
            if (existing != null) {
                existing.cancel(false);
            }
            networkDebounceTask = scheduler.schedule(() -> {
                synchronized (lifecycleLock) {
                    if (!active) {
                        return;
                    }
                    for (ManagedDevice managed : managedDevices.values()) {
                        scheduleDeviceLocked(managed, 0);
                    }
                }
            }, NETWORK_CHANGE_DEBOUNCE_SECONDS, TimeUnit.SECONDS);
        }
    }

    /**
     * Returns the current configuration validation error, or {@code null} if configuration is valid.
     */
    public @Nullable String getConfigurationError() {
        return configurationError;
    }

    /**
     * Returns a snapshot of all configured static devices and their current status.
     */
    public List<DeviceStatus> getDeviceStatuses() {
        record Snapshot(StaticUpnpDeviceEntry entry, DeviceStatusState state, int consecutiveFailures,
                @Nullable String lastError, @Nullable Instant registeredAt, @Nullable Instant lastSuccess) {
        }
        List<Snapshot> snapshots;
        synchronized (lifecycleLock) {
            snapshots = new ArrayList<>(managedDevices.size());
            for (ManagedDevice managed : managedDevices.values()) {
                snapshots.add(new Snapshot(managed.entry, managed.state, managed.consecutiveFailures, managed.lastError,
                        managed.registeredAt, managed.lastSuccess));
            }
        }
        List<DeviceStatus> result = new ArrayList<>(snapshots.size());
        for (Snapshot s : snapshots) {
            result.add(new DeviceStatus(s.entry().descriptorUri(), resolveExpectedUdn(s.entry()), s.state(),
                    s.consecutiveFailures(), s.lastError(), s.registeredAt(), s.lastSuccess()));
        }
        return result;
    }

    /**
     * Probes an arbitrary descriptor URL using hardened settings (used by {@code openhab:upnp probe}).
     */
    public StaticUpnpDeviceHydrator.ProbedDescriptor probe(URI descriptorUri) throws IOException {
        try (StaticUpnpHttpClient probeClient = new StaticUpnpHttpClient(this.config)) {
            return hydrator.probe(descriptorUri, probeClient);
        }
    }

    /**
     * Removes a stored TOFU UDN pin for {@code descriptorUrl} and triggers an immediate re-check if configured.
     *
     * @return {@code true} if a pin existed and was removed
     */
    public boolean resetPin(String descriptorUrl) {
        String removed = pinStorage.remove(descriptorUrl);
        if (removed != null) {
            synchronized (lifecycleLock) {
                try {
                    URI uri = StaticUpnpDeviceEntry.validateDescriptorUri(descriptorUrl);
                    ManagedDevice managed = managedDevices.get(uri);
                    if (managed != null && active) {
                        managed.pinGeneration++;
                        managed.consecutiveFailures = 0;
                        managed.state = DeviceStatusState.PENDING;
                        managed.lastError = null;
                        udnOwners.entrySet().removeIf(e -> e.getValue().equals(uri));
                        scheduleDeviceLocked(managed, 0);
                    }
                } catch (IllegalArgumentException ignored) {
                    // Non-configured or malformed URL; pin was still cleared.
                }
            }
            return true;
        }
        return false;
    }

    private @Nullable StaticUpnpHttpClient stopManagedDevicesLocked() {
        ScheduledFuture<?> debounce = networkDebounceTask;
        networkDebounceTask = null;
        if (debounce != null) {
            debounce.cancel(true);
        }
        for (ManagedDevice managed : managedDevices.values()) {
            ScheduledFuture<?> task = managed.scheduledTask;
            managed.scheduledTask = null;
            if (task != null) {
                task.cancel(true);
            }
        }
        managedDevices.clear();
        udnOwners.clear();
        StaticUpnpHttpClient client = httpClient;
        httpClient = null;
        return client;
    }

    private static void closeQuietly(@Nullable StaticUpnpHttpClient client) {
        if (client != null) {
            client.close();
        }
    }

    static final class ManagedDevice {
        final StaticUpnpDeviceEntry entry;
        final long generation;
        long pinGeneration;
        DeviceStatusState state = DeviceStatusState.PENDING;
        int consecutiveFailures;
        @Nullable
        String lastError;
        @Nullable
        Instant registeredAt;
        @Nullable
        Instant lastSuccess;
        @Nullable
        ScheduledFuture<?> scheduledTask;
        boolean inFlight;
        boolean rerunRequested;

        ManagedDevice(StaticUpnpDeviceEntry entry, long generation) {
            this.entry = entry;
            this.generation = generation;
        }
    }
}
