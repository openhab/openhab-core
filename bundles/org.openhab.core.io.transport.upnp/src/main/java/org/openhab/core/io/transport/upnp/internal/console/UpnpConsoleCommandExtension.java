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

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.jupnp.UpnpService;
import org.jupnp.model.meta.DeviceDetails;
import org.jupnp.model.meta.RemoteDevice;
import org.jupnp.model.types.UDN;
import org.jupnp.registry.DefaultRegistryListener;
import org.jupnp.registry.Registry;
import org.jupnp.registry.RegistryListener;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.io.console.Console;
import org.openhab.core.io.console.ConsoleCommandCompleter;
import org.openhab.core.io.console.StringsCompleter;
import org.openhab.core.io.console.extensions.AbstractConsoleCommandExtension;
import org.openhab.core.io.console.extensions.ConsoleCommandExtension;
import org.openhab.core.io.transport.upnp.internal.staticdevice.StaticUpnpConfig;
import org.openhab.core.io.transport.upnp.internal.staticdevice.StaticUpnpDeviceEntry;
import org.openhab.core.io.transport.upnp.internal.staticdevice.StaticUpnpDeviceHydrator;
import org.openhab.core.io.transport.upnp.internal.staticdevice.StaticUpnpDeviceManager;
import org.openhab.core.io.transport.upnp.internal.staticdevice.StaticUpnpDeviceManager.DeviceStatus;
import org.openhab.core.io.transport.upnp.internal.staticdevice.StaticUpnpHttpClient;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;

/**
 * Provides the {@code openhab:upnp} Karaf console command for inspecting the JUPnP registry and managing static UPnP
 * devices.
 *
 * @author Pauli Anttila - Initial contribution
 */
@NonNullByDefault
@Component(service = ConsoleCommandExtension.class)
public class UpnpConsoleCommandExtension extends AbstractConsoleCommandExtension implements ConsoleCommandCompleter {

    private static final String CMD_DEVICES = "devices";
    private static final String CMD_STATIC = "static";
    private static final String CMD_PROBE = "probe";
    private static final String CMD_RESET_PIN = "reset-pin";

    private static final DateTimeFormatter TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final StringsCompleter SUBCMD_COMPLETER = new StringsCompleter(
            List.of(CMD_DEVICES, CMD_STATIC, CMD_PROBE, CMD_RESET_PIN), false);

    private record DeviceTimestamps(@Nullable Instant addedAt, Instant lastSeenAt) {
    }

    private final UpnpService upnpService;
    private final TimeZoneProvider timeZoneProvider;
    private final Map<UDN, DeviceTimestamps> deviceTimestamps = new ConcurrentHashMap<>();
    private final RegistryListener registryListener;
    private volatile @Nullable StaticUpnpDeviceManager staticDeviceManager;

    @Activate
    public UpnpConsoleCommandExtension(final @Reference UpnpService upnpService,
            final @Reference TimeZoneProvider timeZoneProvider) {
        super("upnp", "Inspect UPnP devices and manage static UPnP device registrations.");
        this.upnpService = upnpService;
        this.timeZoneProvider = timeZoneProvider;
        this.registryListener = new DefaultRegistryListener() {
            @Override
            public void remoteDeviceAdded(@Nullable Registry registry, @Nullable RemoteDevice device) {
                if (device == null) {
                    return;
                }
                UDN udn = device.getIdentity().getUdn();
                if (udn != null) {
                    Instant now = Instant.now();
                    deviceTimestamps.put(udn, new DeviceTimestamps(now, now));
                }
            }

            @Override
            public void remoteDeviceUpdated(@Nullable Registry registry, @Nullable RemoteDevice device) {
                if (device == null) {
                    return;
                }
                UDN udn = device.getIdentity().getUdn();
                if (udn != null) {
                    Instant now = Instant.now();
                    deviceTimestamps.compute(udn,
                            (k, existing) -> new DeviceTimestamps(existing != null ? existing.addedAt() : null, now));
                }
            }

            @Override
            public void remoteDeviceRemoved(@Nullable Registry registry, @Nullable RemoteDevice device) {
                if (device == null) {
                    return;
                }
                UDN udn = device.getIdentity().getUdn();
                if (udn != null) {
                    deviceTimestamps.remove(udn);
                }
            }
        };
        Registry registry = upnpService.getRegistry();
        if (registry != null) {
            registry.addListener(registryListener);
        }
    }

    @Deactivate
    protected void deactivate() {
        Registry registry = upnpService.getRegistry();
        if (registry != null) {
            registry.removeListener(registryListener);
        }
        deviceTimestamps.clear();
    }

    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setStaticDeviceManager(StaticUpnpDeviceManager manager) {
        this.staticDeviceManager = manager;
    }

    protected void unsetStaticDeviceManager(StaticUpnpDeviceManager manager) {
        if (this.staticDeviceManager == manager) {
            this.staticDeviceManager = null;
        }
    }

    @Override
    public void execute(String[] args, Console console) {
        if (args.length == 0) {
            printUsage(console);
            return;
        }

        switch (args[0]) {
            case CMD_DEVICES -> listRegistryDevices(console);
            case CMD_STATIC -> listStaticDevices(console);
            case CMD_PROBE -> {
                if (args.length != 2) {
                    printUsage(console);
                    return;
                }
                probeDevice(args[1], console);
            }
            case CMD_RESET_PIN -> {
                if (args.length != 2) {
                    printUsage(console);
                    return;
                }
                resetPin(args[1], console);
            }
            default -> printUsage(console);
        }
    }

    private void listRegistryDevices(Console console) {
        Registry registry = upnpService.getRegistry();
        if (registry == null) {
            console.println("JUPnP registry is not available.");
            return;
        }
        Collection<RemoteDevice> rawDevices = registry.getRemoteDevices();
        if (rawDevices.isEmpty()) {
            console.println("No remote UPnP devices registered in JUPnP.");
            return;
        }

        List<RemoteDevice> devices = new ArrayList<>(rawDevices);
        devices.sort(Comparator.comparing(UpnpConsoleCommandExtension::udnString));

        ZoneId zone = timeZoneProvider.getTimeZone();
        List<String[]> rows = new ArrayList<>(devices.size());
        for (RemoteDevice device : devices) {
            UDN udnObj = device.getIdentity().getUdn();
            Integer maxAge = device.getIdentity().getMaxAgeSeconds();
            String maxAgeStr = maxAge != null ? maxAge + "s" : "-";
            DeviceTimestamps ts = udnObj != null ? deviceTimestamps.get(udnObj) : null;
            rows.add(new String[] { udnString(device), friendlyName(device), descriptorUrl(device), maxAgeStr,
                    formatInstant(ts != null ? ts.addedAt() : null, zone),
                    formatInstant(ts != null ? ts.lastSeenAt() : null, zone) });
        }

        printTable(console, new String[] { "UDN", "Friendly Name", "Descriptor URL", "Max Age", "Added", "Last Seen" },
                rows);
    }

    private void listStaticDevices(Console console) {
        StaticUpnpDeviceManager manager = this.staticDeviceManager;
        if (manager == null) {
            console.println("Static UPnP device manager is not active.");
            return;
        }
        String configError = manager.getConfigurationError();
        if (configError != null) {
            console.println("Static UPnP registrar is disabled due to invalid configuration: " + configError);
            return;
        }
        List<DeviceStatus> statuses = new ArrayList<>(manager.getDeviceStatuses());
        if (statuses.isEmpty()) {
            console.println("No static UPnP devices configured.");
            return;
        }
        statuses.sort(Comparator.comparing(s -> s.descriptorUri().toString()));

        ZoneId zone = timeZoneProvider.getTimeZone();
        List<String[]> rows = new ArrayList<>(statuses.size());
        for (DeviceStatus status : statuses) {
            String udn = Objects.requireNonNullElse(status.pinnedUdn(), "-");
            String error = Objects.requireNonNullElse(status.lastError(), "-");
            rows.add(new String[] { status.descriptorUri().toString(), StaticUpnpHttpClient.sanitizeForLog(udn),
                    status.state().name(), String.valueOf(status.consecutiveFailures()),
                    formatInstant(status.registeredAt(), zone), formatInstant(status.lastSuccess(), zone), error });
        }

        printTable(console, new String[] { "Descriptor URL", "Pinned UDN", "State", "Failures", "Registered",
                "Last Renewed", "Error" }, rows);
    }

    private static void printTable(Console console, String[] headers, List<String[]> rows) {
        int cols = headers.length;
        int[] widths = new int[cols];
        for (int c = 0; c < cols; c++) {
            widths[c] = headers[c].length();
        }
        for (String[] row : rows) {
            for (int c = 0; c < cols - 1; c++) {
                widths[c] = Math.max(widths[c], row[c].length());
            }
        }

        StringBuilder fmt = new StringBuilder();
        StringBuilder divider = new StringBuilder();
        for (int c = 0; c < cols; c++) {
            if (c > 0) {
                fmt.append("  ");
                divider.append("  ");
            }
            if (c < cols - 1) {
                fmt.append("%-").append(widths[c]).append('s');
                divider.append("-".repeat(widths[c]));
            } else {
                fmt.append("%s");
                divider.append("-".repeat(headers[c].length()));
            }
        }
        String format = fmt.toString();
        console.println(String.format(format, (Object[]) headers));
        console.println(divider.toString());
        for (String[] row : rows) {
            console.println(String.format(format, (Object[]) row));
        }
    }

    private void probeDevice(String rawUrl, Console console) {
        URI uri;
        try {
            uri = StaticUpnpDeviceEntry.validateDescriptorUri(rawUrl);
        } catch (IllegalArgumentException e) {
            console.println("Invalid descriptor URL: " + e.getMessage());
            return;
        }

        StaticUpnpDeviceManager manager = this.staticDeviceManager;
        try {
            StaticUpnpDeviceHydrator.ProbedDescriptor probed;
            if (manager != null) {
                probed = manager.probe(uri);
            } else {
                try (StaticUpnpHttpClient client = new StaticUpnpHttpClient(StaticUpnpConfig.defaults(), null)) {
                    probed = new StaticUpnpDeviceHydrator().probe(uri, client);
                }
            }
            String safeUdn = StaticUpnpHttpClient.sanitizeForLog(probed.udn());
            console.println("UDN:           " + safeUdn);
            console.println("Friendly Name: " + (probed.friendlyName().isEmpty() ? "-" : probed.friendlyName()));
            console.println("Services:      " + probed.serviceCount());
            console.println("Host Policy:   OK (all URLs stay on " + uri.getHost() + ")");
            console.println("Config Entry:  " + safeUdn + "|" + uri);
        } catch (IOException e) {
            console.println("Probe failed for '" + uri + "': " + e.getMessage());
        }
    }

    private void resetPin(String rawUrl, Console console) {
        StaticUpnpDeviceManager manager = this.staticDeviceManager;
        if (manager == null) {
            console.println("Static UPnP device manager is not active.");
            return;
        }
        if (manager.resetPin(rawUrl)) {
            console.println("Cleared pinned UDN for '" + rawUrl + "'.");
        } else {
            console.println("No pinned UDN found for '" + rawUrl + "'.");
        }
    }

    private static String udnString(RemoteDevice device) {
        UDN udn = device.getIdentity().getUdn();
        if (udn == null || udn.getIdentifierString() == null) {
            return "-";
        }
        return StaticUpnpHttpClient.sanitizeForLog(udn.getIdentifierString());
    }

    private static String friendlyName(RemoteDevice device) {
        DeviceDetails details = device.getDetails();
        if (details == null || details.getFriendlyName() == null) {
            return "-";
        }
        return StaticUpnpHttpClient.sanitizeForLog(details.getFriendlyName());
    }

    private static String descriptorUrl(RemoteDevice device) {
        URL url = device.getIdentity().getDescriptorURL();
        return url != null ? StaticUpnpHttpClient.sanitizeForLog(url.toString()) : "-";
    }

    private static String formatInstant(@Nullable Instant instant, ZoneId zone) {
        return instant != null ? TIMESTAMP_FORMAT.format(instant.atZone(zone)) : "-";
    }

    @Override
    public List<String> getUsages() {
        return List.of(buildCommandUsage(CMD_DEVICES, "list remote UPnP devices currently in the JUPnP registry"),
                buildCommandUsage(CMD_STATIC, "list configured static UPnP devices and their status"),
                buildCommandUsage(CMD_PROBE + " <descriptorUrl>", "fetch and validate a UPnP device descriptor URL"),
                buildCommandUsage(CMD_RESET_PIN + " <descriptorUrl>",
                        "clear a stored TOFU UDN pin for a static UPnP device URL"));
    }

    @Override
    public @Nullable ConsoleCommandCompleter getCompleter() {
        return this;
    }

    @Override
    public boolean complete(String[] args, int cursorArgumentIndex, int cursorPosition, List<String> candidates) {
        if (cursorArgumentIndex <= 0) {
            return SUBCMD_COMPLETER.complete(args, cursorArgumentIndex, cursorPosition, candidates);
        }
        if (cursorArgumentIndex == 1 && CMD_RESET_PIN.equals(args[0])) {
            StaticUpnpDeviceManager manager = this.staticDeviceManager;
            if (manager != null) {
                List<String> urls = manager.getDeviceStatuses().stream().map(s -> s.descriptorUri().toString())
                        .toList();
                return new StringsCompleter(urls, false).complete(args, cursorArgumentIndex, cursorPosition,
                        candidates);
            }
        }
        return false;
    }
}
