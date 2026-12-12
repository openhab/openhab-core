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
package org.openhab.core.addon.marketplace;

import static org.openhab.core.addon.marketplace.MarketplaceConstants.JAR_CONTENT_TYPE;
import static org.openhab.core.addon.marketplace.MarketplaceConstants.KAR_CONTENT_TYPE;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Dictionary;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.OpenHAB;
import org.openhab.core.addon.Addon;
import org.openhab.core.addon.AddonEventFactory;
import org.openhab.core.addon.AddonInfo;
import org.openhab.core.addon.AddonInfoRegistry;
import org.openhab.core.addon.AddonService;
import org.openhab.core.addon.AddonType;
import org.openhab.core.common.ThreadPoolManager;
import org.openhab.core.config.core.ConfigParser;
import org.openhab.core.events.Event;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.io.json.InstantTypeAdapter;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.osgi.framework.FrameworkUtil;
import org.osgi.service.cm.Configuration;
import org.osgi.service.cm.ConfigurationAdmin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonSyntaxException;

/**
 * The {@link AbstractRemoteAddonService} implements basic functionality of a remote add-on-service
 *
 * @author Jan N. Klug - Initial contribution
 * @author Dan Cunningham - Re-install only what was installed
 */
@NonNullByDefault
public abstract class AbstractRemoteAddonService implements AddonService {
    static final String CONFIG_REMOTE_ENABLED = "remote";
    static final String CONFIG_INCLUDE_INCOMPATIBLE = "includeIncompatible";
    static final int MAX_REFRESH_RETRIES = 300;
    private static final long REFRESH_DELAY_SECONDS = 1;
    private static final String THREAD_POOL_NAME = "marketplace";

    // The Docker image's update script deletes the download cache of bundles and KAR files, so these are downloaded
    // again when they are missing. Other add-ons are kept in openHAB's own storage, so a missing one was removed on
    // purpose.
    private static final Set<String> REINSTALLED_CONTENT_TYPES = Set.of(JAR_CONTENT_TYPE, KAR_CONTENT_TYPE);

    static final Comparator<Addon> BY_COMPATIBLE_AND_VERSION = (addon1, addon2) -> {
        // prefer compatible to incompatible
        int compatible = Boolean.compare(addon2.getCompatible(), addon1.getCompatible());
        if (compatible != 0) {
            return compatible;
        }
        try {
            // Add-on versions often contain a dash instead of a dot as separator for the qualifier (e.g. -SNAPSHOT)
            // This is not a valid format and everything after the dash needs to be removed.
            BundleVersion version1 = new BundleVersion(addon1.getVersion().replaceAll("-.*", ".0"));
            BundleVersion version2 = new BundleVersion(addon2.getVersion().replaceAll("-.*", ".0"));

            // prefer newer version over older
            return version2.compareTo(version1);
        } catch (IllegalArgumentException e) {
            // assume they are equal (for ordering) if we can't compare the versions
            return 0;
        }
    };

    protected final BundleVersion coreVersion;

    protected final Gson gson = new GsonBuilder().registerTypeAdapter(Instant.class, new InstantTypeAdapter()).create();
    protected final Set<MarketplaceAddonHandler> addonHandlers = new CopyOnWriteArraySet<>();
    protected final Storage<String> installedAddonStorage;
    protected final EventPublisher eventPublisher;
    protected final ConfigurationAdmin configurationAdmin;
    protected volatile List<Addon> cachedRemoteAddons = List.of();
    protected final AddonInfoRegistry addonInfoRegistry;
    protected volatile List<Addon> cachedAddons = List.of();
    protected volatile List<String> installedAddonIds = List.of();

    private final Logger logger = LoggerFactory.getLogger(AbstractRemoteAddonService.class);
    private final ScheduledExecutorService scheduler;

    private final Object refreshJobLock = new Object();
    private @Nullable ScheduledFuture<?> refreshJob;
    private int refreshRetries = 0;
    private volatile boolean active = true;

    protected AbstractRemoteAddonService(EventPublisher eventPublisher, ConfigurationAdmin configurationAdmin,
            StorageService storageService, AddonInfoRegistry addonInfoRegistry, String servicePid) {
        this(eventPublisher, configurationAdmin, storageService, addonInfoRegistry, servicePid,
                ThreadPoolManager.getScheduledPool(THREAD_POOL_NAME));
    }

    /**
     * Creates the service with the given scheduler for its background tasks, so that tests can run them by hand.
     */
    protected AbstractRemoteAddonService(EventPublisher eventPublisher, ConfigurationAdmin configurationAdmin,
            StorageService storageService, AddonInfoRegistry addonInfoRegistry, String servicePid,
            ScheduledExecutorService scheduler) {
        this.addonInfoRegistry = addonInfoRegistry;
        this.eventPublisher = eventPublisher;
        this.configurationAdmin = configurationAdmin;
        this.installedAddonStorage = storageService.getStorage(servicePid);
        this.scheduler = scheduler;
        this.coreVersion = getCoreVersion();
    }

    protected BundleVersion getCoreVersion() {
        return new BundleVersion(FrameworkUtil.getBundle(OpenHAB.class).getVersion().toString());
    }

    private Addon convertFromStorage(Map.Entry<String, @Nullable String> entry) {
        Addon storedAddon = Objects.requireNonNull(gson.fromJson(entry.getValue(), Addon.class));
        AddonInfo addonInfo = addonInfoRegistry.getAddonInfo(storedAddon.getType() + "-" + storedAddon.getId());
        if (addonInfo != null && storedAddon.getConfigDescriptionURI().isBlank()) {
            return Addon.create(storedAddon).withConfigDescriptionURI(addonInfo.getConfigDescriptionURI()).build();
        } else {
            return storedAddon;
        }
    }

    @Override
    public void refreshSource() {
        refreshSource(true);
    }

    private synchronized void refreshSource(boolean fetchRemoteAddons) {
        if (addonHandlers.isEmpty() || !addonHandlers.stream().allMatch(MarketplaceAddonHandler::isReady)) {
            logger.debug("Add-on service '{}' tried to refresh source before add-on handlers ready. Exiting.",
                    getClass());
            // Adding a handler schedules a refresh, but a handler that becomes ready later does not.
            if (!addonHandlers.isEmpty()) {
                scheduleRetry();
            }
            return;
        }

        Map<String, Addon> storedAddons = new HashMap<>();

        // retrieve add-ons that should be available from storage and check if they are really installed
        // this is safe, because the {@link AddonHandler}s only report ready when they installed everything from the
        // cache
        try {
            installedAddonStorage.stream()
                    .forEach(entry -> storedAddons.put(entry.getKey(), convertFromStorage(entry)));
        } catch (JsonSyntaxException e) {
            List.copyOf(installedAddonStorage.getKeys()).forEach(installedAddonStorage::remove);
            logger.error(
                    "Failed to read JSON database, trying to purge it. You might need to re-install {} from the '{}' service.",
                    installedAddonStorage.getKeys(), getId());
            refreshSource(fetchRemoteAddons);
            return;
        }

        // Remove add-ons that are no longer installed from storage and from the list, but keep them so bundles can be
        // re-installed. Records are removed by their storage key, because older versions did not always store them
        // under the add-on's UID.
        List<String> missingKeys = new ArrayList<>();
        Map<String, Addon> missingAddons = new HashMap<>();
        storedAddons.forEach((key, addon) -> {
            if (isMissing(addon)) {
                missingKeys.add(key);
                missingAddons.putIfAbsent(addon.getUid(), addon);
            }
        });
        missingKeys.forEach(installedAddonStorage::remove);
        List<Addon> addons = new ArrayList<>(storedAddons.values());
        addons.removeIf(addon -> missingAddons.containsKey(addon.getUid()));
        // add-ons without a handler for their type can't be checked yet, so their stored record is trusted
        addons.forEach(addon -> addon.setInstalled(true));

        // create lookup list to make sure installed addons take precedence
        List<String> currentAddonIds = addons.stream().map(Addon::getUid).toList();

        // get the remote addons
        if (remoteEnabled()) {
            if (fetchRemoteAddons || cachedRemoteAddons.isEmpty()) {
                cachedRemoteAddons = List.copyOf(getRemoteAddons());
            }
            cachedRemoteAddons.stream().filter(a -> !currentAddonIds.contains(a.getUid())).forEach(addon -> {
                setInstalled(addon);
                addons.add(addon);
            });
        } else if (!cachedRemoteAddons.isEmpty()) {
            cachedRemoteAddons = List.of();
        }

        // remove incompatible add-ons if not enabled
        boolean showIncompatible = includeIncompatible();
        addons.removeIf(addon -> !addon.isInstalled() && !addon.getCompatible() && !showIncompatible);

        // check and remove duplicate uids
        Map<String, List<Addon>> addonMap = new HashMap<>();
        addons.forEach(a -> addonMap.computeIfAbsent(a.getUid(), k -> new ArrayList<>()).add(a));
        for (List<Addon> partialAddonList : addonMap.values()) {
            if (partialAddonList.size() > 1) {
                partialAddonList.stream().sorted(BY_COMPATIBLE_AND_VERSION).skip(1).forEach(addons::remove);
            }
        }

        cachedAddons = List.copyOf(addons);
        this.installedAddonIds = currentAddonIds;

        List<Addon> reinstallAddons = missingAddons.values().stream()
                .filter(addon -> REINSTALLED_CONTENT_TYPES.contains(addon.getContentType())).toList();
        List<String> droppedAddonIds = missingAddons.values().stream()
                .filter(addon -> !REINSTALLED_CONTENT_TYPES.contains(addon.getContentType())).map(Addon::getUid)
                .toList();
        if (!droppedAddonIds.isEmpty()) {
            logger.info("Add-ons are no longer installed and are not re-installed automatically: {}", droppedAddonIds);
        }
        if (!reinstallAddons.isEmpty()) {
            logger.info("Re-installing missing add-ons from remote repository: {}",
                    reinstallAddons.stream().map(Addon::getUid).toList());
            scheduler.execute(() -> reinstallAddons.forEach(this::reinstall));
        }
    }

    /**
     * Installs a missing add-on again. Nobody asked for this, so the remote repository must still offer the type and
     * content type that were installed.
     *
     * @param storedAddon the add-on as it was stored when it was installed
     */
    private void reinstall(Addon storedAddon) {
        if (!active) {
            return;
        }
        String uid = storedAddon.getUid();
        Addon addon = getAddon(uid, null);
        if (addon == null) {
            logger.warn("Add-on '{}' is missing and was not re-installed, because the remote repository did not "
                    + "return it. Install it again from the add-on store.", uid);
            postFailureEvent(uid, "Add-on can't be re-installed because it is not known.");
            return;
        }
        if (!Objects.equals(storedAddon.getType(), addon.getType())
                || !Objects.equals(storedAddon.getContentType(), addon.getContentType())) {
            logger.warn(
                    "Add-on '{}' is not re-installed: it was installed as '{}' ({}), but is now offered as '{}' ({}).",
                    uid, storedAddon.getType(), storedAddon.getContentType(), addon.getType(), addon.getContentType());
            postFailureEvent(uid, "Add-on can't be re-installed because its type has changed.");
            return;
        }
        install(uid, addon);
    }

    private boolean isMissing(Addon storedAddon) {
        List<MarketplaceAddonHandler> handlers = getHandlers(storedAddon);
        return !handlers.isEmpty() && handlers.stream().noneMatch(h -> h.isInstalled(storedAddon.getUid()));
    }

    private void setInstalled(Addon addon) {
        addon.setInstalled(getHandlers(addon).stream().anyMatch(h -> h.isInstalled(addon.getUid())));
    }

    /**
     * Gets the bound handlers for the type and content type of an add-on. Only these can tell whether it is installed:
     * any other handler might hold something under the same ID.
     */
    private List<MarketplaceAddonHandler> getHandlers(Addon addon) {
        // Gson sets these to null when a stored record lacks them, even though the getters are declared non-null.
        @Nullable
        String type = addon.getType();
        @Nullable
        String contentType = addon.getContentType();
        if (type == null || contentType == null) {
            return List.of();
        }
        return addonHandlers.stream().filter(handler -> handler.supports(type, contentType)).toList();
    }

    /**
     * Refreshes the source in the background, unless a refresh is already scheduled. Implementations call this when
     * an add-on handler is added, because the handlers are bound after the service is created. This also gives the
     * handlers the full time to become ready again.
     */
    protected final void scheduleRefresh() {
        synchronized (refreshJobLock) {
            // a new handler gets the full time to become ready
            refreshRetries = 0;
            scheduleRefreshJob();
        }
    }

    private void scheduleRetry() {
        synchronized (refreshJobLock) {
            if (refreshJob == null && refreshRetries < MAX_REFRESH_RETRIES) {
                refreshRetries++;
                scheduleRefreshJob();
            }
        }
    }

    private void scheduleRefreshJob() {
        synchronized (refreshJobLock) {
            if (active && refreshJob == null) {
                refreshJob = scheduler.schedule(this::runScheduledRefresh, REFRESH_DELAY_SECONDS, TimeUnit.SECONDS);
            }
        }
    }

    private void runScheduledRefresh() {
        synchronized (refreshJobLock) {
            refreshJob = null;
            if (!active) {
                return;
            }
        }
        refreshSource(false);
    }

    /**
     * Stops scheduled refreshes, and re-installs that have not started yet. Implementations call this from their
     * deactivate method.
     */
    protected final void cancelScheduledRefresh() {
        synchronized (refreshJobLock) {
            active = false;
            ScheduledFuture<?> job = refreshJob;
            if (job != null) {
                job.cancel(false);
                refreshJob = null;
            }
        }
    }

    /**
     * Add a {@link MarketplaceAddonHandler} to this service
     *
     * This needs to be implemented by the addon-services because the handlers are references to OSGi services and
     * the @Reference annotation is not inherited.
     * It is added here to make sure that implementations comply with that.
     * Implementations add the handler to {@link #addonHandlers} and call {@link #scheduleRefresh()}.
     *
     * @param handler the handler that shall be added
     */
    protected abstract void addAddonHandler(MarketplaceAddonHandler handler);

    /**
     * Remove a {@link MarketplaceAddonHandler} from this service
     *
     * This needs to be implemented by the addon-services because the handlers are references to OSGi services and
     * unbind methods can't be inherited.
     * It is added here to make sure that implementations comply with that.
     *
     * @param handler the handler that shall be removed
     */
    protected abstract void removeAddonHandler(MarketplaceAddonHandler handler);

    /**
     * get all addons from remote
     *
     * @return a list of {@link Addon} that are available on the remote side
     */
    protected abstract List<Addon> getRemoteAddons();

    @Override
    public List<Addon> getAddons(@Nullable Locale locale) {
        refreshSource(false);
        return cachedAddons;
    }

    @Override
    public List<AddonType> getTypes(@Nullable Locale locale) {
        return AddonType.DEFAULT_TYPES;
    }

    @Override
    public void install(String id) {
        Addon addon = getAddon(id, null);
        if (addon == null) {
            postFailureEvent(id, "Add-on can't be installed because it is not known.");
            return;
        }
        install(id, addon);
    }

    private void install(String id, Addon addon) {
        for (MarketplaceAddonHandler handler : getHandlers(addon)) {
            if (!handler.isInstalled(addon.getUid())) {
                try {
                    handler.install(addon);
                    // Don't store an add-on that the handler did not install, or the next refresh would treat it as
                    // missing.
                    if (!handler.isInstalled(addon.getUid())) {
                        postFailureEvent(addon.getUid(), "Add-on contains nothing that could be installed.");
                        return;
                    }
                    addon.setInstalled(true);
                    installedAddonStorage.put(addon.getUid(), gson.toJson(addon));
                    refreshSource(false);
                    postInstalledEvent(addon.getUid());
                } catch (MarketplaceHandlerException e) {
                    postFailureEvent(addon.getUid(), e.getMessage());
                }
            } else {
                postFailureEvent(addon.getUid(), "Add-on is already installed.");
            }
            return;
        }
        postFailureEvent(id, "Add-on can't be installed because there is no handler for it.");
    }

    @Override
    public void uninstall(String id) {
        Addon addon = getAddon(id, null);
        if (addon == null) {
            postFailureEvent(id, "Add-on can't be uninstalled because it is not known.");
            return;
        }
        for (MarketplaceAddonHandler handler : getHandlers(addon)) {
            if (handler.isInstalled(addon.getUid())) {
                // Remove the record first, or a refresh that runs in between would find the add-on missing and
                // install it again.
                boolean hadRecord = removeStoredAddon(id, addon.getUid());
                try {
                    handler.uninstall(addon);
                    refreshSource(false);
                    postUninstalledEvent(addon.getUid());
                } catch (MarketplaceHandlerException e) {
                    if (hadRecord) {
                        installedAddonStorage.put(addon.getUid(), gson.toJson(addon));
                    }
                    postFailureEvent(addon.getUid(), e.getMessage());
                }
            } else {
                removeStoredAddon(id, addon.getUid());
                postFailureEvent(addon.getUid(), "Add-on is not installed.");
            }
            return;
        }
        removeStoredAddon(id, addon.getUid());
        postFailureEvent(id, "Add-on can't be uninstalled because there is no handler for it.");
    }

    /**
     * Removes the stored record of an add-on. Older versions stored it under the ID the caller passed, and the console
     * passes it without the service prefix, so the record is removed under the given ID, the UID and the short ID.
     *
     * @return true if a record was removed
     */
    private boolean removeStoredAddon(String id, String uid) {
        boolean removed = installedAddonStorage.remove(id) != null;
        removed |= installedAddonStorage.remove(uid) != null;
        String prefix = getId() + ":";
        if (uid.startsWith(prefix)) {
            String shortId = uid.substring(prefix.length());
            // A short ID that still starts with the prefix is the UID of another add-on.
            if (!shortId.startsWith(prefix)) {
                removed |= installedAddonStorage.remove(shortId) != null;
            }
        }
        return removed;
    }

    /**
     * check if remote services are enabled
     *
     * @return true if network access is allowed
     */
    protected boolean remoteEnabled() {
        try {
            Configuration configuration = configurationAdmin.getConfiguration("org.openhab.addons", null);
            Dictionary<String, Object> properties = configuration.getProperties();
            if (properties == null) {
                // if we can't determine a set property, we use true (default is remote enabled)
                return true;
            }
            return ConfigParser.valueAsOrElse(properties.get(CONFIG_REMOTE_ENABLED), Boolean.class, true);
        } catch (IOException e) {
            return true;
        }
    }

    protected boolean includeIncompatible() {
        try {
            Configuration configuration = configurationAdmin.getConfiguration("org.openhab.addons", null);
            Dictionary<String, Object> properties = configuration.getProperties();
            if (properties == null) {
                // if we can't determine a set property, we use false (default is show compatible only)
                return false;
            }
            return ConfigParser.valueAsOrElse(properties.get(CONFIG_INCLUDE_INCOMPATIBLE), Boolean.class, false);
        } catch (IOException e) {
            return false;
        }
    }

    private void postInstalledEvent(String extensionId) {
        Event event = AddonEventFactory.createAddonInstalledEvent(extensionId);
        eventPublisher.post(event);
    }

    private void postUninstalledEvent(String extensionId) {
        Event event = AddonEventFactory.createAddonUninstalledEvent(extensionId);
        eventPublisher.post(event);
    }

    private void postFailureEvent(String extensionId, @Nullable String msg) {
        Event event = AddonEventFactory.createAddonFailureEvent(extensionId, msg);
        eventPublisher.post(event);
    }
}
