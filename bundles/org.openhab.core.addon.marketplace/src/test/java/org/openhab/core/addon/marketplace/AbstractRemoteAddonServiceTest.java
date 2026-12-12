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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;
import static org.openhab.core.addon.marketplace.AbstractRemoteAddonService.CONFIG_REMOTE_ENABLED;
import static org.openhab.core.addon.marketplace.AbstractRemoteAddonService.MAX_REFRESH_RETRIES;
import static org.openhab.core.addon.marketplace.MarketplaceConstants.JAR_CONTENT_TYPE;
import static org.openhab.core.addon.marketplace.MarketplaceConstants.KAR_CONTENT_TYPE;
import static org.openhab.core.addon.marketplace.MarketplaceConstants.UIWIDGETS_CONTENT_TYPE;
import static org.openhab.core.addon.marketplace.test.TestAddonService.ALL_ADDON_COUNT;
import static org.openhab.core.addon.marketplace.test.TestAddonService.COMPATIBLE_ADDON_COUNT;
import static org.openhab.core.addon.marketplace.test.TestAddonService.CREATED_AT;
import static org.openhab.core.addon.marketplace.test.TestAddonService.EMPTY_ADDON;
import static org.openhab.core.addon.marketplace.test.TestAddonService.INCOMPATIBLE_VERSION;
import static org.openhab.core.addon.marketplace.test.TestAddonService.INSTALL_EXCEPTION_ADDON;
import static org.openhab.core.addon.marketplace.test.TestAddonService.SERVICE_PID;
import static org.openhab.core.addon.marketplace.test.TestAddonService.TEST_ADDON;
import static org.openhab.core.addon.marketplace.test.TestAddonService.UNINSTALL_EXCEPTION_ADDON;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Dictionary;
import java.util.Hashtable;
import java.util.List;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.addon.Addon;
import org.openhab.core.addon.AddonInfoRegistry;
import org.openhab.core.addon.marketplace.test.TestAddonHandler;
import org.openhab.core.addon.marketplace.test.TestAddonService;
import org.openhab.core.events.Event;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.openhab.core.test.storage.VolatileStorage;
import org.osgi.service.cm.Configuration;
import org.osgi.service.cm.ConfigurationAdmin;

/**
 * The {@link AbstractRemoteAddonServiceTest} contains tests for the
 * {@link org.openhab.core.addon.marketplace.AbstractRemoteAddonService}
 *
 * @author Jan N. Klug - Initial contribution
 * @author Dan Cunningham - Re-install, handler readiness and stored record tests
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@NonNullByDefault
public class AbstractRemoteAddonServiceTest {
    // a community marketplace widget as openHAB 4.2 to 5.2 stored it, with the ID of the test service
    private static final String STORED_WIDGET_RECORD = """
            {"uid":"testAddonService:testAddon","id":"testAddon","label":"Clock Widget","version":"",\
            "compatible":true,"contentType":"application/vnd.openhab.uicomponent;type=widget",\
            "link":"https://community.openhab.org/t/testAddon","author":"someone","verifiedAuthor":false,\
            "installed":true,"type":"ui","detailedDescription":"<p>A clock</p>","configDescriptionURI":"",\
            "keywords":"","countries":[],"connection":"","properties":{"created_at":"2024-01-31T12:34:56.789Z",\
            "updated_at":"2024-02-01T08:00:00Z","like_count":3,"views":120,"posts_count":2,\
            "tags":["published"],"yaml_content":"uid: clock_widget"},"loggerPackages":[]}
            """;

    private @Mock @NonNullByDefault({}) StorageService storageService;
    private @Mock @NonNullByDefault({}) AddonInfoRegistry addonInfoRegistry;
    private @Mock @NonNullByDefault({}) ConfigurationAdmin configurationAdmin;
    private @Mock @NonNullByDefault({}) EventPublisher eventPublisher;
    private @Mock @NonNullByDefault({}) Configuration configuration;
    private @Mock @NonNullByDefault({}) ScheduledExecutorService scheduler;
    private @Mock @NonNullByDefault({}) ScheduledFuture<?> scheduledFuture;

    private final Queue<Runnable> scheduledTasks = new ArrayDeque<>();
    private @NonNullByDefault({}) Storage<String> storage;
    private @NonNullByDefault({}) TestAddonService addonService;
    private @NonNullByDefault({}) TestAddonHandler addonHandler;
    private final Dictionary<String, Object> properties = new Hashtable<>();

    @BeforeEach
    public void initialize() throws IOException {
        storage = new VolatileStorage<>();
        Mockito.doReturn(storage).when(storageService).getStorage(SERVICE_PID);
        Mockito.doReturn(configuration).when(configurationAdmin).getConfiguration("org.openhab.addons", null);
        Mockito.doReturn(properties).when(configuration).getProperties();
        doAnswer(invocation -> scheduledTasks.add(invocation.getArgument(0))).when(scheduler)
                .execute(any(Runnable.class));
        doAnswer(invocation -> {
            scheduledTasks.add(invocation.getArgument(0));
            return scheduledFuture;
        }).when(scheduler).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));

        addonHandler = new TestAddonHandler();

        addonService = createAddonService();
        addonService.addAddonHandler(addonHandler);
    }

    private TestAddonService createAddonService() {
        return new TestAddonService(eventPublisher, configurationAdmin, storageService, addonInfoRegistry, scheduler);
    }

    /**
     * Runs the tasks that were scheduled until now, as if their time had come.
     */
    private void runScheduledTasks() {
        for (int i = scheduledTasks.size(); i > 0; i--) {
            scheduledTasks.remove().run();
        }
    }

    // general tests

    @Test
    public void testSourceNotRefreshedIfAddonHandlerNotReady() {
        addonHandler = new TestAddonHandler();
        addonHandler.setReady(false);

        addonService = createAddonService();
        addonService.addAddonHandler(addonHandler);

        List<Addon> addons = addonService.getAddons(null);
        assertThat(addons, empty());
    }

    @Test
    public void testFirstRefreshWaitsForAddonHandlers() {
        addonService.cancelScheduledRefresh();
        scheduledTasks.clear();
        addonService = createAddonService();
        addonService.addToStorage(TEST_ADDON, "binding", JAR_CONTENT_TYPE);
        addonService.setRemoteAddon(TEST_ADDON, "binding", JAR_CONTENT_TYPE);

        // the services refresh when they are created, which is before any handler is bound
        addonService.refreshSource();
        runScheduledTasks();

        assertThat(addonService.getRemoteCalls(), is(0));
        assertThat(storage.containsKey(getFullAddonId(TEST_ADDON)), is(true));

        addonHandler = new TestAddonHandler(Set.of("binding"), JAR_CONTENT_TYPE);
        addonService.addAddonHandler(addonHandler);
        runScheduledTasks(); // the refresh finds the bundle missing
        runScheduledTasks(); // the re-install

        assertReinstalled(addonHandler);
    }

    @Test
    public void testMissingBundleIsReinstalledOnceItsHandlerIsReady() {
        addonHandler = new TestAddonHandler(Set.of("binding"), JAR_CONTENT_TYPE);
        addonHandler.setReady(false);
        addonService.addAddonHandler(addonHandler);
        addonService.addToStorage(TEST_ADDON, "binding", JAR_CONTENT_TYPE);
        addonService.setRemoteAddon(TEST_ADDON, "binding", JAR_CONTENT_TYPE);

        addonService.getAddons(null);
        runScheduledTasks();

        assertThat(storage.containsKey(getFullAddonId(TEST_ADDON)), is(true));
        assertThat(getEventTopics(), empty());

        addonHandler.setReady(true);
        runScheduledTasks(); // the retried refresh finds the bundle missing
        runScheduledTasks(); // the re-install

        assertReinstalled(addonHandler);
    }

    @Test
    public void testRefreshRetriesStopIfAddonHandlerNeverGetsReady() {
        addonHandler.setReady(false);
        addonService.getAddons(null);

        for (int i = 0; i <= MAX_REFRESH_RETRIES + 1 && !scheduledTasks.isEmpty(); i++) {
            runScheduledTasks();
        }

        assertThat(scheduledTasks, empty());
        // the refresh scheduled when the handler was added, and one for each retry
        verify(scheduler, times(MAX_REFRESH_RETRIES + 1)).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
    }

    @Test
    public void testRetriesStartOverWhenAddonHandlerIsAdded() {
        addonHandler.setReady(false);
        addonService.getAddons(null);
        for (int i = 0; i <= MAX_REFRESH_RETRIES + 1 && !scheduledTasks.isEmpty(); i++) {
            runScheduledTasks();
        }
        addonHandler.setReady(true);

        TestAddonHandler bundleHandler = new TestAddonHandler(Set.of("binding"), JAR_CONTENT_TYPE);
        bundleHandler.setReady(false);
        addonService.addToStorage(TEST_ADDON, "binding", JAR_CONTENT_TYPE);
        addonService.setRemoteAddon(TEST_ADDON, "binding", JAR_CONTENT_TYPE);
        addonService.addAddonHandler(bundleHandler);
        runScheduledTasks(); // the refresh after adding the handler, which is not ready yet
        bundleHandler.setReady(true);
        runScheduledTasks(); // the retry finds the bundle missing
        runScheduledTasks(); // the re-install

        assertReinstalled(bundleHandler);
    }

    @Test
    public void testScheduledRefreshesAreCombined() {
        addonService.addAddonHandler(new TestAddonHandler(Set.of("ui"), UIWIDGETS_CONTENT_TYPE));

        assertThat(scheduledTasks, hasSize(1));
    }

    @Test
    public void testCancelStopsScheduledRefreshes() {
        addonService.cancelScheduledRefresh();
        verify(scheduledFuture).cancel(false);

        runScheduledTasks();
        addonService.addAddonHandler(new TestAddonHandler());

        assertThat(scheduledTasks, empty());
        assertThat(addonService.getRemoteCalls(), is(0));
    }

    @Test
    public void testCancelStopsQueuedReinstall() {
        addonHandler = new TestAddonHandler(Set.of("binding"), JAR_CONTENT_TYPE);
        addonService.addAddonHandler(addonHandler);
        addonService.addToStorage(TEST_ADDON, "binding", JAR_CONTENT_TYPE);
        addonService.setRemoteAddon(TEST_ADDON, "binding", JAR_CONTENT_TYPE);
        addonService.getAddons(null);

        addonService.cancelScheduledRefresh();
        runScheduledTasks();

        assertThat(addonHandler.isInstalled(getFullAddonId(TEST_ADDON)), is(false));
        assertThat(getEventTopics(), empty());
    }

    @Test
    public void testRemoteDisabledBlocksRemoteCalls() {
        properties.put("remote", false);
        List<Addon> addons = addonService.getAddons(null);
        assertThat(addons, empty());
        assertThat(addonService.getRemoteCalls(), is(0));
    }

    @Test
    public void testAddonResultsAreCached() {
        List<Addon> addons = addonService.getAddons(null);
        assertThat(addons, hasSize(COMPATIBLE_ADDON_COUNT));
        addons = addonService.getAddons(null);
        assertThat(addons, hasSize(COMPATIBLE_ADDON_COUNT));
        assertThat(addonService.getRemoteCalls(), is(1));
    }

    @Test
    public void testAddonIsReportedAsInstalledIfStorageEntryMissing() {
        addonService.setInstalled(TEST_ADDON);
        List<Addon> addons = addonService.getAddons(null);
        Addon addon = addons.stream().filter(a -> getFullAddonId(TEST_ADDON).equals(a.getUid())).findAny().orElse(null);

        assertThat(addon, notNullValue());
        assertThat(addon.isInstalled(), is(true));
    }

    @Test
    public void testInstalledAddonIsStillPresentAfterRemoteIsDisabledOrMissingAfterRefresh() {
        addonService.setInstalled(TEST_ADDON);
        addonService.addToStorage(TEST_ADDON);

        // check all addons are present
        List<Addon> addons = addonService.getAddons(null);
        assertThat(addons, hasSize(COMPATIBLE_ADDON_COUNT));

        // disable remote repo
        properties.put(CONFIG_REMOTE_ENABLED, false);

        // force refresh after changing settings
        addonService.refreshSource();

        // check only the installed addon is present
        addons = addonService.getAddons(null);
        assertThat(addons, hasSize(1));
        assertThat(addons.getFirst().getUid(), is(getFullAddonId(TEST_ADDON)));
    }

    @Test
    public void testIncompatibleAddonsNotIncludedByDefault() {
        assertThat(addonService.getAddons(null), hasSize(COMPATIBLE_ADDON_COUNT));
    }

    @Test
    public void testIncompatibleAddonsAlwaysIncludedIfInstalled() {
        addonService.setInstalled(INCOMPATIBLE_VERSION);
        assertThat(addonService.getAddons(null), hasSize(COMPATIBLE_ADDON_COUNT + 1));
    }

    @Test
    public void testIncompatibleAddonsAreIncludedIfRequested() {
        properties.put("includeIncompatible", true);
        assertThat(addonService.getAddons(null), hasSize(ALL_ADDON_COUNT));
    }

    // installation tests

    @Test
    public void testAddonInstall() {
        addonService.getAddons(null);

        addonService.install(TEST_ADDON);

        checkResult(TEST_ADDON, getFullAddonId(TEST_ADDON) + "/installed", true, true);
    }

    @Test
    public void testAddonInstallFailsWithHandlerException() {
        addonService.getAddons(null);

        addonService.install(INSTALL_EXCEPTION_ADDON);

        checkResult(INSTALL_EXCEPTION_ADDON, getFullAddonId(INSTALL_EXCEPTION_ADDON) + "/failed", false, true);
    }

    @Test
    public void testAddonInstallFailsOnInstalledAddon() {
        addonService.setInstalled(TEST_ADDON);
        addonService.addToStorage(TEST_ADDON);
        addonService.getAddons(null);

        addonService.install(TEST_ADDON);

        checkResult(TEST_ADDON, getFullAddonId(TEST_ADDON) + "/failed", true, true);
    }

    @Test
    public void testAddonInstallFailsOnUnknownAddon() {
        addonService.getAddons(null);

        addonService.install("unknown");

        checkResult("unknown", "unknown/failed", false, false);
    }

    @Test
    public void testAddonInstallFailsIfNothingWasInstalled() {
        addonService.getAddons(null);

        addonService.install(EMPTY_ADDON);
        runScheduledTasks();

        checkResult(EMPTY_ADDON, getFullAddonId(EMPTY_ADDON) + "/failed", false, true);
    }

    // uninstallation tests

    @Test
    public void testAddonUninstall() {
        addonService.setInstalled(TEST_ADDON);
        addonService.addToStorage(TEST_ADDON);
        addonService.getAddons(null);

        addonService.uninstall(TEST_ADDON);

        checkResult(TEST_ADDON, getFullAddonId(TEST_ADDON) + "/uninstalled", false, true);
    }

    @Test
    public void testAddonUninstallFailsWithHandlerException() {
        addonService.setInstalled(UNINSTALL_EXCEPTION_ADDON);
        addonService.addToStorage(UNINSTALL_EXCEPTION_ADDON);
        addonService.getAddons(null);

        addonService.uninstall(UNINSTALL_EXCEPTION_ADDON);

        checkResult(UNINSTALL_EXCEPTION_ADDON, getFullAddonId(UNINSTALL_EXCEPTION_ADDON) + "/failed", true, true);
    }

    @Test
    public void testAddonUninstallFailsOnUninstalledAddon() {
        addonService.getAddons(null);

        addonService.uninstall(TEST_ADDON);

        checkResult(TEST_ADDON, getFullAddonId(TEST_ADDON) + "/failed", false, true);
    }

    @Test
    public void testAddonUninstallFailsOnUnknownAddon() {
        addonService.getAddons(null);

        addonService.uninstall("unknown");

        checkResult("unknown", "unknown/failed", false, false);
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    public void testBundleIsNotReinstalledAfterUninstallWithOtherIdForm(boolean installedWithUid) {
        // the Main UI passes the UID, the console the ID without service prefix
        String uid = getFullAddonId(TEST_ADDON);
        addonHandler = new TestAddonHandler(Set.of("binding"), JAR_CONTENT_TYPE);
        addonService.addAddonHandler(addonHandler);
        addonService.setRemoteAddon(TEST_ADDON, "binding", JAR_CONTENT_TYPE);
        addonService.getAddons(null);

        addonService.install(installedWithUid ? uid : TEST_ADDON);
        addonService.uninstall(installedWithUid ? TEST_ADDON : uid);
        runScheduledTasks();

        assertThat(addonHandler.isInstalled(uid), is(false));
        assertThat(storage.getKeys(), empty());
        assertThat(getEventTopics(),
                is(List.of("openhab/addons/" + uid + "/installed", "openhab/addons/" + uid + "/uninstalled")));
    }

    @Test
    public void testBundleStoredUnderIdIsNotReinstalledAfterUninstallWithUid() throws MarketplaceHandlerException {
        String uid = getFullAddonId(TEST_ADDON);
        addonHandler = new TestAddonHandler(Set.of("binding"), JAR_CONTENT_TYPE);
        addonService.addAddonHandler(addonHandler);
        addonHandler.install(Addon.create(uid).withType("binding").withId("123").build());
        addonService.addToStorageUnderId(TEST_ADDON, "binding", JAR_CONTENT_TYPE);
        addonService.setRemoteAddon(TEST_ADDON, "binding", JAR_CONTENT_TYPE);
        addonService.getAddons(null);

        addonService.uninstall(uid);
        runScheduledTasks();

        assertThat(addonHandler.isInstalled(uid), is(false));
        assertThat(storage.getKeys(), empty());
        assertThat(getEventTopics(), is(List.of("openhab/addons/" + uid + "/uninstalled")));
    }

    @Test
    public void testRecordWithoutTypeCanBeRemoved() {
        storage.put(getFullAddonId(TEST_ADDON), """
                {"uid":"testAddonService:testAddon","id":"testAddon","label":"Old add-on","installed":false,\
                "properties":{}}
                """);
        addonService.getAddons(null);

        addonService.install(TEST_ADDON);
        addonService.uninstall(TEST_ADDON);

        assertThat(storage.getKeys(), empty());
        String topic = "openhab/addons/" + TEST_ADDON + "/failed";
        assertThat(getEventTopics(), is(List.of(topic, topic)));
    }

    @Test
    public void testUninstallKeepsTheRecordOfAnotherAddon() throws MarketplaceHandlerException {
        // a JSON listing entry with the UID "json:foo" becomes the add-on "json:json:foo"
        String otherUid = getFullAddonId("foo");
        String uid = getFullAddonId(otherUid);
        addonHandler = new TestAddonHandler(Set.of("binding"), JAR_CONTENT_TYPE);
        addonService.addAddonHandler(addonHandler);
        for (String u : List.of(otherUid, uid)) {
            Addon addon = Addon.create(u).withType("binding").withId("123").withContentType(JAR_CONTENT_TYPE).build();
            addonHandler.install(addon);
            storage.put(u, addonService.gson.toJson(addon));
        }
        addonService.setLookupAnswers(otherUid,
                Addon.create(uid).withType("binding").withId("123").withContentType(JAR_CONTENT_TYPE).build());
        addonService.getAddons(null);

        addonService.uninstall(uid);

        assertThat(List.copyOf(storage.getKeys()), is(List.of(otherUid)));
    }

    @Test
    public void testRefreshDuringUninstallDoesNotReinstall() throws MarketplaceHandlerException {
        String uid = getFullAddonId(TEST_ADDON);
        addonHandler = new TestAddonHandler(Set.of("binding"), JAR_CONTENT_TYPE) {
            @Override
            public void uninstall(Addon addon) throws MarketplaceHandlerException {
                super.uninstall(addon);
                // another client lists the add-ons before the uninstall has finished
                addonService.getAddons(null);
            }
        };
        addonService.addAddonHandler(addonHandler);
        addonHandler.install(Addon.create(uid).withType("binding").withId("123").build());
        addonService.addToStorage(TEST_ADDON, "binding", JAR_CONTENT_TYPE);
        addonService.setRemoteAddon(TEST_ADDON, "binding", JAR_CONTENT_TYPE);
        addonService.getAddons(null);

        addonService.uninstall(uid);
        runScheduledTasks();

        assertThat(addonHandler.isInstalled(uid), is(false));
        assertThat(storage.getKeys(), empty());
    }

    @Test
    public void testFailedUninstallDoesNotCreateARecord() {
        addonService.setInstalled(UNINSTALL_EXCEPTION_ADDON);
        addonService.getAddons(null);

        addonService.uninstall(UNINSTALL_EXCEPTION_ADDON);

        assertThat(storage.getKeys(), empty());
    }

    // re-install tests

    @ParameterizedTest
    @ValueSource(strings = { JAR_CONTENT_TYPE, KAR_CONTENT_TYPE })
    public void testUninstalledBundleIsReinstalled(String contentType) {
        addonHandler = new TestAddonHandler(Set.of("binding"), contentType);
        addonService.addAddonHandler(addonHandler);
        addonService.addToStorage(TEST_ADDON, "binding", contentType);
        addonService.setRemoteAddon(TEST_ADDON, "binding", contentType);

        addonService.getAddons(null);
        runScheduledTasks();

        assertReinstalled(addonHandler);
    }

    @ParameterizedTest
    @ValueSource(strings = { "binding|" + KAR_CONTENT_TYPE, "misc|" + JAR_CONTENT_TYPE })
    public void testBundleIsNotReinstalledIfItsTypeChanged(String newTypeAndContentType) {
        String[] newKind = newTypeAndContentType.split("\\|");
        TestAddonHandler jarHandler = new TestAddonHandler(Set.of("binding", "misc"), JAR_CONTENT_TYPE);
        TestAddonHandler karHandler = new TestAddonHandler(Set.of("binding", "misc"), KAR_CONTENT_TYPE);
        addonService.addAddonHandler(jarHandler);
        addonService.addAddonHandler(karHandler);
        addonService.addToStorage(TEST_ADDON, "binding", JAR_CONTENT_TYPE);
        addonService.setRemoteAddon(TEST_ADDON, newKind[0], newKind[1]);

        addonService.getAddons(null);
        runScheduledTasks();

        assertThat(getEventTopics(), is(List.of("openhab/addons/" + getFullAddonId(TEST_ADDON) + "/failed")));
        assertThat(jarHandler.isInstalled(getFullAddonId(TEST_ADDON)), is(false));
        assertThat(karHandler.isInstalled(getFullAddonId(TEST_ADDON)), is(false));
    }

    @Test
    public void testBundleStoredUnderIdWithChangedTypeIsRefusedOnce() {
        TestAddonHandler jarHandler = new TestAddonHandler(Set.of("binding"), JAR_CONTENT_TYPE);
        addonService.addAddonHandler(jarHandler);
        addonService.addToStorageUnderId(TEST_ADDON, "binding", JAR_CONTENT_TYPE);
        addonService.setRemoteAddon(TEST_ADDON, "binding", KAR_CONTENT_TYPE);

        for (int i = 0; i < 3; i++) {
            addonService.getAddons(null);
            runScheduledTasks();
        }

        assertThat(getEventTopics(), is(List.of("openhab/addons/" + getFullAddonId(TEST_ADDON) + "/failed")));
        assertThat(storage.getKeys(), empty());
    }

    @Test
    public void testRecordsUnderBothKeysAreReinstalledOnce() {
        // a console install that a later re-install stored a second time under the UID
        addonHandler = new TestAddonHandler(Set.of("binding"), JAR_CONTENT_TYPE);
        addonService.addAddonHandler(addonHandler);
        addonService.addToStorage(TEST_ADDON, "binding", JAR_CONTENT_TYPE);
        addonService.addToStorageUnderId(TEST_ADDON, "binding", JAR_CONTENT_TYPE);
        addonService.setRemoteAddon(TEST_ADDON, "binding", JAR_CONTENT_TYPE);

        addonService.getAddons(null);
        for (int i = 0; i < 5 && !scheduledTasks.isEmpty(); i++) {
            runScheduledTasks();
        }

        assertReinstalled(addonHandler);
        assertThat(List.copyOf(storage.getKeys()), is(List.of(getFullAddonId(TEST_ADDON))));
    }

    @Test
    public void testReinstallInstallsTheAddonItChecked() {
        TestAddonHandler jarHandler = new TestAddonHandler(Set.of("binding"), JAR_CONTENT_TYPE);
        TestAddonHandler karHandler = new TestAddonHandler(Set.of("binding"), KAR_CONTENT_TYPE);
        addonService.addAddonHandler(jarHandler);
        addonService.addAddonHandler(karHandler);
        addonService.addToStorage(TEST_ADDON, "binding", JAR_CONTENT_TYPE);
        addonService.setRemoteAddon(TEST_ADDON, "binding", JAR_CONTENT_TYPE);
        // the remote side changes right after the first lookup
        addonService.setLookupAnswers(TEST_ADDON, createRemoteAddon("binding", JAR_CONTENT_TYPE),
                createRemoteAddon("binding", KAR_CONTENT_TYPE));

        addonService.getAddons(null);
        runScheduledTasks();

        assertThat(jarHandler.isInstalled(getFullAddonId(TEST_ADDON)), is(true));
        assertThat(karHandler.isInstalled(getFullAddonId(TEST_ADDON)), is(false));
        assertThat(getEventTopics(), is(List.of("openhab/addons/" + getFullAddonId(TEST_ADDON) + "/installed")));
    }

    @Test
    public void testDeletedWidgetIsNotReinstalled() {
        TestAddonHandler widgetHandler = new TestAddonHandler(Set.of("ui"), UIWIDGETS_CONTENT_TYPE);
        addonService.addAddonHandler(widgetHandler);
        addonService.addToStorage(TEST_ADDON, "ui", UIWIDGETS_CONTENT_TYPE);
        addonService.setRemoteAddon(TEST_ADDON, "ui", UIWIDGETS_CONTENT_TYPE);

        addonService.getAddons(null);
        runScheduledTasks();

        assertThat(getEventTopics(), empty());
        assertThat(widgetHandler.isInstalled(getFullAddonId(TEST_ADDON)), is(false));
        assertThat(storage.containsKey(getFullAddonId(TEST_ADDON)), is(false));
        assertThat(Objects.requireNonNull(addonService.getAddon(TEST_ADDON, null)).isInstalled(), is(false));
    }

    @ParameterizedTest
    @ValueSource(strings = { "ui", "misc" })
    public void testDeletedWidgetReportedAsBundleIsNotReinstalledAsBundle(String newType) {
        TestAddonHandler widgetHandler = new TestAddonHandler(Set.of("ui"), UIWIDGETS_CONTENT_TYPE);
        TestAddonHandler bundleHandler = new TestAddonHandler(Set.of("ui", "misc"), JAR_CONTENT_TYPE);
        addonService.addAddonHandler(widgetHandler);
        addonService.addAddonHandler(bundleHandler);
        addonService.addToStorage(TEST_ADDON, "ui", UIWIDGETS_CONTENT_TYPE);
        addonService.setRemoteAddon(TEST_ADDON, newType, JAR_CONTENT_TYPE);

        addonService.getAddons(null);
        runScheduledTasks();

        assertThat(bundleHandler.isInstalled(getFullAddonId(TEST_ADDON)), is(false));
        assertThat(getEventTopics(), not(hasItem("openhab/addons/" + getFullAddonId(TEST_ADDON) + "/installed")));
    }

    @Test
    public void testWidgetIsNotMissingBeforeItsHandlerIsBound() {
        TestAddonHandler bundleHandler = new TestAddonHandler(Set.of("ui", "misc"), JAR_CONTENT_TYPE);
        addonService.addAddonHandler(bundleHandler);
        addonService.addToStorage(TEST_ADDON, "ui", UIWIDGETS_CONTENT_TYPE);
        addonService.setRemoteAddon(TEST_ADDON, "misc", JAR_CONTENT_TYPE);

        addonService.getAddons(null);
        runScheduledTasks();

        assertThat(storage.containsKey(getFullAddonId(TEST_ADDON)), is(true));
        assertThat(bundleHandler.isInstalled(getFullAddonId(TEST_ADDON)), is(false));
        Addon addon = Objects.requireNonNull(addonService.getAddon(TEST_ADDON, null));
        assertThat(addon.isInstalled(), is(true));
        assertThat(addon.getContentType(), is(UIWIDGETS_CONTENT_TYPE));
        assertThat(getEventTopics(), empty());
    }

    @Test
    public void testAddonIsOnlyReportedInstalledByAHandlerForItsType() throws MarketplaceHandlerException {
        // a handler for another type can hold something under the same ID, as a rule template can through its tags
        TestAddonHandler widgetHandler = new TestAddonHandler(Set.of("ui"), UIWIDGETS_CONTENT_TYPE);
        addonService.addAddonHandler(widgetHandler);
        widgetHandler.install(Addon.create(getFullAddonId(TEST_ADDON)).withType("ui").withId("123").build());

        Addon addon = Objects.requireNonNull(addonService.getAddons(null).stream()
                .filter(a -> getFullAddonId(TEST_ADDON).equals(a.getUid())).findAny().orElse(null));

        assertThat(addon.isInstalled(), is(false));
    }

    // stored records written before this version

    @Test
    public void testStoredWidgetRecordKeepsItsType() throws MarketplaceHandlerException {
        TestAddonHandler widgetHandler = new TestAddonHandler(Set.of("ui"), UIWIDGETS_CONTENT_TYPE);
        TestAddonHandler bundleHandler = new TestAddonHandler(Set.of("ui", "misc"), JAR_CONTENT_TYPE);
        addonService.addAddonHandler(widgetHandler);
        addonService.addAddonHandler(bundleHandler);
        widgetHandler.install(Addon.create(getFullAddonId(TEST_ADDON)).withType("ui").withId("123").build());
        storage.put(getFullAddonId(TEST_ADDON), STORED_WIDGET_RECORD);
        addonService.setRemoteAddon(TEST_ADDON, "ui", JAR_CONTENT_TYPE);

        addonService.getAddons(null);
        runScheduledTasks();

        Addon addon = Objects.requireNonNull(addonService.getAddon(TEST_ADDON, null));
        assertThat(addon.isInstalled(), is(true));
        assertThat(addon.getType(), is("ui"));
        assertThat(addon.getContentType(), is(UIWIDGETS_CONTENT_TYPE));
        assertThat(addon.getProperties().get("yaml_content"), is("uid: clock_widget"));
        assertThat(storage.containsKey(getFullAddonId(TEST_ADDON)), is(true));
        assertThat(bundleHandler.isInstalled(getFullAddonId(TEST_ADDON)), is(false));
        assertThat(getEventTopics(), empty());
    }

    @Test
    public void testStoredRecordWithoutTypeIsKept() {
        storage.put(getFullAddonId(TEST_ADDON), """
                {"uid":"testAddonService:testAddon","id":"testAddon","label":"Old add-on","installed":false,\
                "properties":{}}
                """);

        addonService.getAddons(null);
        runScheduledTasks();

        assertThat(storage.containsKey(getFullAddonId(TEST_ADDON)), is(true));
        assertThat(Objects.requireNonNull(addonService.getAddon(TEST_ADDON, null)).isInstalled(), is(true));
        assertThat(getEventTopics(), empty());
    }

    @Test
    public void testStoredRecordFromOpenhab4IsListedAsInstalledWithoutHandler() {
        // openHAB 4.0 and 4.1 stored add-ons before marking them installed
        storage.put(getFullAddonId(TEST_ADDON), """
                {"uid":"testAddonService:testAddon","id":"testAddon","label":"Clock Widget","version":"",\
                "compatible":true,"contentType":"application/vnd.openhab.uicomponent;type=widget",\
                "installed":false,"type":"ui","properties":{}}
                """);

        addonService.getAddons(null);

        assertThat(Objects.requireNonNull(addonService.getAddon(TEST_ADDON, null)).isInstalled(), is(true));
    }

    // add-comparisons
    @Test
    public void testAddonOrdering() {
        Addon addon1 = getMockedAddon("4.1.0", false);
        Addon addon2 = getMockedAddon("4.2.0", true);
        Addon addon3 = getMockedAddon("4.1.4", false);
        Addon addon4 = getMockedAddon("4.2.1", true);
        List<Addon> actual = Stream.of(addon1, addon2, addon3, addon4)
                .sorted(AbstractRemoteAddonService.BY_COMPATIBLE_AND_VERSION).toList();
        List<Addon> expected = List.of(addon4, addon2, addon3, addon1);

        assertThat(actual, is(equalTo(expected)));
    }

    @Test
    public void testSnapshotVersionsAreParsedProperly() {
        Addon addon1 = getMockedAddon("4.1.0", true);
        Addon addon2 = getMockedAddon("4.2.0-SNAPSHOT", true);

        List<Addon> actual = Stream.of(addon1, addon2).sorted(AbstractRemoteAddonService.BY_COMPATIBLE_AND_VERSION)
                .toList();
        List<Addon> expected = List.of(addon2, addon1);

        assertThat(actual, is(equalTo(expected)));
    }

    private Addon getMockedAddon(String version, boolean compatible) {
        Addon addon = mock(Addon.class);
        when(addon.getVersion()).thenReturn(version);
        when(addon.getCompatible()).thenReturn(compatible);
        return addon;
    }

    @ParameterizedTest
    @ValueSource(strings = { "2023-05-24T15:09:55.715Z", "2026-11-23T16:22:08.001Z" })
    public void testInstantsAreParsedAsIsoUtc(String isoTimestamp) {
        assertThat(addonService.gson.fromJson("\"" + isoTimestamp + "\"", Instant.class),
                is(Instant.parse(isoTimestamp)));
    }

    @Test
    public void testInstantPropertiesAreStoredAsIsoUtc() {
        addonService.getAddons(null);
        addonService.install(TEST_ADDON);

        // installed add-ons are restored from storage, where their properties become plain JSON values
        Addon addon = addonService.getAddon(TEST_ADDON, null);
        assertThat(addon, notNullValue());
        assertThat(addon.getProperties().get("created_at"), is(CREATED_AT.toString()));
    }

    /**
     * checks that a proper event is posted, the presence in storage and installation status in handler
     *
     * @param id add-on id (without service-prefix)
     * @param expectedEventTopic the expected event (e.g. installed)
     * @param installStatus the expected installation status of the add-on
     * @param present if the addon is expected to be present after the test
     */
    private void checkResult(String id, String expectedEventTopic, boolean installStatus, boolean present) {
        // assert expected event is posted
        ArgumentCaptor<Event> eventCaptor = ArgumentCaptor.forClass(Event.class);
        Mockito.verify(eventPublisher, timeout(5000)).post(eventCaptor.capture());
        Event event = eventCaptor.getValue();
        String topic = "openhab/addons/" + expectedEventTopic;

        assertThat(event.toString(), event.getTopic(), is(topic));

        // assert addon handler was called (by checking it's installed status)
        assertThat(addonHandler.isInstalled(getFullAddonId(id)), is(installStatus));

        // assert is present in storage under its UID if installed or missing if uninstalled
        assertThat(storage.containsKey(getFullAddonId(id)), is(installStatus));

        // assert correct installation status is reported for addon
        Addon addon = addonService.getAddon(id, null);
        if (present) {
            assertThat(addon, notNullValue());
            assertThat(addon.isInstalled(), is(installStatus));
        } else {
            assertThat(addon, nullValue());
        }
    }

    private String getFullAddonId(String id) {
        return SERVICE_PID + ":" + id;
    }

    /**
     * checks that the test add-on was installed again by the given handler and is stored under its UID
     *
     * @param handler the handler that should hold the add-on
     */
    private void assertReinstalled(TestAddonHandler handler) {
        String uid = getFullAddonId(TEST_ADDON);
        assertThat(getEventTopics(), is(List.of("openhab/addons/" + uid + "/installed")));
        assertThat(handler.isInstalled(uid), is(true));
        assertThat(storage.containsKey(uid), is(true));
        assertThat(Objects.requireNonNull(addonService.getAddon(TEST_ADDON, null)).isInstalled(), is(true));
    }

    private Addon createRemoteAddon(String type, String contentType) {
        return Addon.create(getFullAddonId(TEST_ADDON)).withType(type).withId("123").withContentType(contentType)
                .build();
    }

    private List<String> getEventTopics() {
        ArgumentCaptor<Event> eventCaptor = ArgumentCaptor.forClass(Event.class);
        Mockito.verify(eventPublisher, atLeast(0)).post(eventCaptor.capture());
        return eventCaptor.getAllValues().stream().map(Event::getTopic).toList();
    }
}
