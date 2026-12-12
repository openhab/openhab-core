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
package org.openhab.core.addon.marketplace.test;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ScheduledExecutorService;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.addon.Addon;
import org.openhab.core.addon.AddonInfoRegistry;
import org.openhab.core.addon.marketplace.AbstractRemoteAddonService;
import org.openhab.core.addon.marketplace.BundleVersion;
import org.openhab.core.addon.marketplace.MarketplaceAddonHandler;
import org.openhab.core.addon.marketplace.MarketplaceHandlerException;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.storage.StorageService;
import org.osgi.service.cm.ConfigurationAdmin;

/**
 * The {@link TestAddonService} is a
 *
 * @author Jan N. Klug - Initial contribution
 * @author Dan Cunningham - Remote and stored add-ons of other types
 */
@NonNullByDefault
public class TestAddonService extends AbstractRemoteAddonService {
    public static final String TEST_ADDON = "testAddon";
    public static final String INSTALL_EXCEPTION_ADDON = "installException";
    public static final String UNINSTALL_EXCEPTION_ADDON = "uninstallException";
    public static final String INCOMPATIBLE_VERSION = "incompatibleVersion";
    public static final String EMPTY_ADDON = "emptyAddon";

    public static final String SERVICE_PID = "testAddonService";
    public static final Instant CREATED_AT = Instant.parse("2024-01-31T12:34:56.789Z");
    public static final Set<String> REMOTE_ADDONS = Set.of(TEST_ADDON, INSTALL_EXCEPTION_ADDON,
            UNINSTALL_EXCEPTION_ADDON, INCOMPATIBLE_VERSION, EMPTY_ADDON);

    public static final int COMPATIBLE_ADDON_COUNT = REMOTE_ADDONS.size() - 1;
    public static final int ALL_ADDON_COUNT = REMOTE_ADDONS.size();

    private final Map<String, Addon> changedRemoteAddons = new ConcurrentHashMap<>();
    private final Map<String, Queue<Addon>> lookupAnswers = new ConcurrentHashMap<>();
    private int remoteCalls = 0;

    public TestAddonService(EventPublisher eventPublisher, ConfigurationAdmin configurationAdmin,
            StorageService storageService, AddonInfoRegistry addonInfoRegistry, ScheduledExecutorService scheduler) {
        super(eventPublisher, configurationAdmin, storageService, addonInfoRegistry, SERVICE_PID, scheduler);
    }

    @Override
    protected BundleVersion getCoreVersion() {
        return new BundleVersion("3.2.0");
    }

    @Override
    public void addAddonHandler(MarketplaceAddonHandler handler) {
        this.addonHandlers.add(handler);
        scheduleRefresh();
    }

    @Override
    public void removeAddonHandler(MarketplaceAddonHandler handler) {
        this.addonHandlers.remove(handler);
    }

    @Override
    protected List<Addon> getRemoteAddons() {
        remoteCalls++;
        return REMOTE_ADDONS.stream().map(id -> changedRemoteAddons.getOrDefault(id,
                createAddon(id, "binding", TestAddonHandler.TEST_ADDON_CONTENT_TYPE, !id.equals(INCOMPATIBLE_VERSION))))
                .toList();
    }

    @Override
    public String getId() {
        return SERVICE_PID;
    }

    @Override
    public String getName() {
        return "Test Addon Service";
    }

    @Override
    public @Nullable Addon getAddon(String id, @Nullable Locale locale) {
        String remoteId = id.startsWith(SERVICE_PID) ? id : SERVICE_PID + ":" + id;
        Queue<Addon> answers = lookupAnswers.get(remoteId);
        Addon answer = answers == null ? null : answers.poll();
        if (answer != null) {
            return answer;
        }
        return cachedAddons.stream().filter(a -> remoteId.equals(a.getUid())).findAny().orElse(null);
    }

    @Override
    public @Nullable String getAddonId(URI addonURI) {
        return null;
    }

    /**
     * get the number of remote calls issued by the addon service
     *
     * @return number of calls
     */
    public int getRemoteCalls() {
        return remoteCalls;
    }

    /**
     * change the type and content type that the remote side reports for an addon
     *
     * @param id id of the addon to change
     * @param type the new type
     * @param contentType the new content type
     */
    public void setRemoteAddon(String id, String type, String contentType) {
        changedRemoteAddons.put(id, createAddon(id, type, contentType, true));
    }

    /**
     * this installs an addon to the service without calling the install method
     *
     * @param id id of the addon to install
     */
    public void setInstalled(String id) {
        Addon addon = Addon.create(SERVICE_PID + ":" + id).withType("binding").withId(id.substring("binding-".length()))
                .withVersion("4.1.0").withContentType(TestAddonHandler.TEST_ADDON_CONTENT_TYPE).build();

        addonHandlers.forEach(addonHandler -> {
            try {
                addonHandler.install(addon);
            } catch (MarketplaceHandlerException e) {
                // ignore
            }
        });
    }

    /**
     * add to installedStorage
     *
     * @param id id of the addon to add
     */
    public void addToStorage(String id) {
        addToStorage(id, "binding", TestAddonHandler.TEST_ADDON_CONTENT_TYPE);
    }

    /**
     * add to installedStorage under the full UID, as the install method stores it
     *
     * @param id id of the addon to add (without service prefix)
     * @param type type of the addon to add
     * @param contentType content type of the addon to add
     */
    public void addToStorage(String id, String type, String contentType) {
        installedAddonStorage.put(SERVICE_PID + ":" + id, createStoredAddon(id, type, contentType));
    }

    /**
     * add to installedStorage under the id without service prefix, as earlier versions stored add-ons that were
     * installed from the console
     *
     * @param id id of the addon to add (without service prefix)
     * @param type type of the addon to add
     * @param contentType content type of the addon to add
     */
    public void addToStorageUnderId(String id, String type, String contentType) {
        installedAddonStorage.put(id, createStoredAddon(id, type, contentType));
    }

    /**
     * set the answers of the next lookups of an addon, in order, before the cached addons are used again
     *
     * @param id id of the addon (without service prefix)
     * @param answers the addons to return
     */
    public void setLookupAnswers(String id, Addon... answers) {
        lookupAnswers.put(SERVICE_PID + ":" + id, new ConcurrentLinkedQueue<>(List.of(answers)));
    }

    private String createStoredAddon(String id, String type, String contentType) {
        Addon addon = Addon.create(SERVICE_PID + ":" + id).withType(type).withId(id.substring("binding-".length()))
                .withVersion("4.1.0").withContentType(contentType).build();

        addon.setInstalled(true);
        return gson.toJson(addon);
    }

    private Addon createAddon(String id, String type, String contentType, boolean compatible) {
        return Addon.create(SERVICE_PID + ":" + id).withType(type).withVersion("4.1.0")
                .withId(id.substring("binding-".length())).withContentType(contentType).withCompatible(compatible)
                .withProperties(Map.of("created_at", CREATED_AT)).build();
    }
}
