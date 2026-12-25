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
package org.openhab.core.karaf.internal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import org.apache.karaf.features.Feature;
import org.apache.karaf.features.FeaturesService;
import org.apache.karaf.kar.KarService;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.events.Event;
import org.openhab.core.events.EventPublisher;
import org.osgi.service.cm.Configuration;
import org.osgi.service.cm.ConfigurationAdmin;

/**
 * Tests for {@link FeatureInstaller}.
 *
 * @author Holger Friedrich - Initial contribution
 * @author Christian Schreiner - Tests for add-ons installed as a dependency
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@NonNullByDefault
public class FeatureInstallerTest {

    private static final long TIMEOUT_MS = 10000;

    private static final String GOOD_1 = "openhab-binding-good1";
    private static final String GOOD_2 = "openhab-binding-good2";
    private static final String BROKEN = "openhab-binding-broken";
    private static final String BROKEN_CONFIG = "openhab-binding-brokenconfig";
    private static final String BROKEN_2 = "openhab-binding-broken2";
    private static final String CONSUMER = "openhab-binding-consumer";
    private static final String DEPENDENT = "openhab-binding-dependent";
    private static final String WITH_DEP = "openhab-binding-withdep";
    private static final String SHARED = "openhab-binding-shared";
    private static final Map<String, Set<String>> DEPENDENCIES = Map.of(CONSUMER, Set.of(BROKEN_CONFIG), DEPENDENT,
            Set.of(BROKEN_CONFIG), WITH_DEP, Set.of(SHARED));

    private @TempDir @NonNullByDefault({}) Path addonsDirectory;

    private @Mock @NonNullByDefault({}) ConfigurationAdmin configurationAdmin;
    private @Mock @NonNullByDefault({}) FeaturesService featuresService;
    private @Mock @NonNullByDefault({}) KarService karService;
    private @Mock @NonNullByDefault({}) EventPublisher eventPublisher;
    private @Mock @NonNullByDefault({}) Configuration fileInstallConfig;

    private final Set<String> installedFeatures = Collections.synchronizedSet(new HashSet<>());
    private final Set<String> requiredFeatures = Collections.synchronizedSet(new HashSet<>());
    private final Set<String> brokenFeatures = Collections.synchronizedSet(new HashSet<>());
    private final List<Set<String>> installRequests = Collections.synchronizedList(new ArrayList<>());
    private final List<String> uninstallRequests = Collections.synchronizedList(new ArrayList<>());

    private final CountDownLatch installerCreated = new CountDownLatch(1);
    private final CountDownLatch installedListingFailed = new CountDownLatch(1);
    private final CountDownLatch listingFailed = new CountDownLatch(1);
    private final AtomicInteger listingsAfterGroupedInstall = new AtomicInteger();
    private volatile boolean deactivateBeforeFirstSingleInstall;
    private volatile boolean deactivateOnSingleInstall;
    private volatile boolean failListingAfterFailedInstall;
    private volatile boolean failListingAfterFailedSingleInstall;
    private volatile boolean listingFails;
    private volatile boolean allListingFails;
    private volatile boolean listingFailsAfterAllFeatures;
    private volatile @Nullable FeatureInstaller installer;

    @BeforeEach
    public void setUp() throws Exception {
        when(karService.list()).thenReturn(List.of());
        Hashtable<String, Object> fileInstallProperties = new Hashtable<>();
        fileInstallProperties.put("felix.fileinstall.dir", addonsDirectory.toString());
        when(fileInstallConfig.getProperties()).thenReturn(fileInstallProperties);
        when(configurationAdmin.listConfigurations("(service.factoryPid=org.apache.felix.fileinstall)"))
                .thenReturn(new Configuration[] { fileInstallConfig });

        Feature[] allFeatures = { feature(GOOD_1), feature(GOOD_2), feature(BROKEN), feature(BROKEN_CONFIG),
                feature(BROKEN_2), feature(CONSUMER), feature(DEPENDENT), feature(WITH_DEP), feature(SHARED) };
        when(featuresService.listFeatures()).thenAnswer(invocation -> {
            if (allListingFails) {
                listingFailed.countDown();
                throw new IOException("Error listing all features");
            }
            // all features are listed right before the installed ones are listed again for each uninstallation
            if (listingFailsAfterAllFeatures) {
                listingFailsAfterAllFeatures = false;
                listingFails = true;
            }
            return allFeatures;
        });
        for (Feature feature : allFeatures) {
            when(featuresService.getFeature(feature.getName())).thenReturn(feature);
        }
        when(featuresService.listInstalledFeatures()).thenAnswer(invocation -> {
            if (listingFails) {
                installedListingFailed.countDown();
                throw new IOException("Error listing features");
            }
            // the features are listed after the failed grouped request, and again right before the first single request
            if (deactivateBeforeFirstSingleInstall && installRequests.size() == 1
                    && listingsAfterGroupedInstall.incrementAndGet() == 2) {
                deactivateInstaller();
            }
            synchronized (installedFeatures) {
                return installedFeatures.stream().map(FeatureInstallerTest::feature).toArray(Feature[]::new);
            }
        });
        doAnswer(invocation -> {
            Set<String> request = Set.copyOf(invocation.getArgument(0));
            installRequests.add(request);
            if (deactivateOnSingleInstall && request.size() == 1) {
                deactivateInstaller();
            }
            // like Karaf, install nothing of a request if one of its features cannot be deployed
            for (String name : request) {
                if (brokenFeatures.contains(name)) {
                    if (failListingAfterFailedInstall || (failListingAfterFailedSingleInstall && request.size() == 1)) {
                        listingFails = true;
                    }
                    throw new IOException("Error downloading " + name);
                }
            }
            // like Karaf, record the requested features with their dependencies, and only install the configurations
            // of features that were not recorded before
            Set<String> newFeatures = new HashSet<>(request);
            request.forEach(name -> newFeatures.addAll(DEPENDENCIES.getOrDefault(name, Set.of())));
            newFeatures.removeAll(installedFeatures);
            installedFeatures.addAll(newFeatures);
            requiredFeatures.addAll(request);
            // like Karaf, whose state already lists the features when installing their configurations fails
            if (newFeatures.contains(BROKEN_CONFIG)) {
                throw new IOException("Error installing configuration of " + BROKEN_CONFIG);
            }
            return null;
        }).when(featuresService).installFeatures(anySet(), any());
        when(featuresService.listRequiredFeatures()).thenAnswer(invocation -> {
            synchronized (requiredFeatures) {
                return requiredFeatures.stream().map(FeatureInstallerTest::feature).toArray(Feature[]::new);
            }
        });
        doAnswer(invocation -> {
            String name = invocation.getArgument(0);
            uninstallRequests.add(name);
            // like Karaf, only remove requested features, together with the dependencies no other one needs
            synchronized (installedFeatures) {
                if (!requiredFeatures.remove(name)) {
                    throw new IllegalArgumentException("Feature named '" + name + "' is not installed");
                }
                installedFeatures.clear();
                installedFeatures.addAll(requiredFeatures);
                requiredFeatures
                        .forEach(required -> installedFeatures.addAll(DEPENDENCIES.getOrDefault(required, Set.of())));
            }
            return null;
        }).when(featuresService).uninstallFeature(anyString());
    }

    @AfterEach
    public void tearDown() {
        FeatureInstaller installer = this.installer;
        if (installer != null) {
            installer.deactivate();
        }
    }

    @Test
    public void addonsAreInstalledTogether() throws Exception {
        startInstaller("good1,good2");

        verify(featuresService, timeout(TIMEOUT_MS)).refreshFeatures(any());
        assertEquals(List.of(Set.of(GOOD_1, GOOD_2)), installRequests);
        assertEquals(Set.of(GOOD_1, GOOD_2), installedEvents());
    }

    @Test
    public void brokenAddonDoesNotBlockOtherAddons() throws Exception {
        brokenFeatures.add(BROKEN);

        startInstaller("good1,broken,good2");

        verify(featuresService, timeout(TIMEOUT_MS)).refreshFeatures(any());
        assertEquals(Set.of(GOOD_1, GOOD_2), installedFeatures);
        assertEquals(Set.of(GOOD_1, BROKEN, GOOD_2), installRequests.getFirst());
        assertEquals(Set.of(Set.of(GOOD_1), Set.of(BROKEN), Set.of(GOOD_2)),
                Set.copyOf(installRequests.subList(1, installRequests.size())));
        assertEquals(4, installRequests.size());
        assertEquals(Set.of(GOOD_1, GOOD_2), installedEvents());
    }

    @Test
    public void singleAddonIsInstalledWithoutFallback() throws Exception {
        brokenFeatures.add(BROKEN);

        startInstaller("broken");

        verify(featuresService, timeout(TIMEOUT_MS)).refreshFeatures(any());
        assertEquals(List.of(Set.of(BROKEN)), installRequests);
        assertEquals(Set.of(), installedFeatures);
        assertEquals(Set.of(), installedEvents());
    }

    @Test
    public void addonsRecordedByAFailedRequestAreNotInstalledOneAtATime() throws Exception {
        startInstaller("good1,brokenconfig");

        verify(featuresService, timeout(TIMEOUT_MS)).refreshFeatures(any());
        assertEquals(List.of(Set.of(GOOD_1, BROKEN_CONFIG)), installRequests);
        assertEquals(Set.of(), installedEvents());
    }

    @Test
    public void addonsAreNotInstalledOneAtATimeIfInstalledFeaturesCannotBeListed() throws Exception {
        brokenFeatures.add(BROKEN);
        failListingAfterFailedInstall = true;

        startInstaller("good1,broken,good2");

        verify(featuresService, timeout(TIMEOUT_MS)).refreshFeatures(any());
        assertEquals(List.of(Set.of(GOOD_1, BROKEN, GOOD_2)), installRequests);
        assertEquals(Set.of(), installedEvents());
    }

    @Test
    public void pendingAddonRecordedByAFailedSingleRequestIsNotInstalledAgain() throws Exception {
        brokenFeatures.add(BROKEN);

        startInstaller("consumer,brokenconfig,broken");

        verify(featuresService, timeout(TIMEOUT_MS)).refreshFeatures(any());
        // the installer tries the consumer first, its request records the pending brokenconfig as its dependency
        assertEquals(List.of(Set.of(CONSUMER, BROKEN_CONFIG, BROKEN), Set.of(CONSUMER)), installRequests);
        assertEquals(Set.of(), installedEvents());
    }

    @Test
    public void addonDependingOnAFailedAddonIsNotInstalled() throws Exception {
        brokenFeatures.add(BROKEN);

        startInstaller("dependent,brokenconfig,broken");

        verify(featuresService, timeout(TIMEOUT_MS)).refreshFeatures(any());
        // the installer tries brokenconfig first, its request records it without its configuration
        assertEquals(List.of(Set.of(DEPENDENT, BROKEN_CONFIG, BROKEN), Set.of(BROKEN_CONFIG)), installRequests);
        assertEquals(Set.of(), installedEvents());
    }

    @Test
    public void dependencyInstalledByAnEarlierAddonIsStillInstalled() throws Exception {
        brokenFeatures.add(BROKEN);

        startInstaller("withdep,broken,shared");

        verify(featuresService, timeout(TIMEOUT_MS)).refreshFeatures(any());
        // the installer tries withdep first, which records shared before broken fails
        assertEquals(List.of(Set.of(WITH_DEP, BROKEN, SHARED), Set.of(WITH_DEP), Set.of(BROKEN), Set.of(SHARED)),
                installRequests);
        assertEquals(Set.of(WITH_DEP, SHARED), installedEvents());
    }

    @Test
    public void addonsFailingAgainAreNotInstalledOneAtATimeAgain() throws Exception {
        brokenFeatures.addAll(Set.of(BROKEN, BROKEN_2));

        startInstaller("broken,broken2");
        verify(featuresService, timeout(TIMEOUT_MS)).refreshFeatures(any());
        int firstPassRequests = installRequests.size();

        // the first pass may still be finishing, so repeat the configuration until it is processed again
        FeatureInstaller installer = Objects.requireNonNull(this.installer);
        long deadline = System.currentTimeMillis() + TIMEOUT_MS;
        while (installRequests.size() == firstPassRequests && System.currentTimeMillis() < deadline) {
            installer.modified(Map.of("binding", "broken,broken2"));
            Thread.sleep(50);
        }
        // a request is recorded when it starts, so wait for the second pass to finish before taking the snapshot
        verify(featuresService, timeout(TIMEOUT_MS).atLeast(2)).refreshFeatures(any());

        List<Set<String>> requests = List.copyOf(installRequests);
        assertEquals(3, firstPassRequests);
        assertTrue(requests.size() > firstPassRequests);
        requests.subList(firstPassRequests, requests.size())
                .forEach(request -> assertEquals(Set.of(BROKEN, BROKEN_2), request));
    }

    @Test
    public void installingOneAtATimeStopsIfInstalledFeaturesCannotBeListed() throws Exception {
        brokenFeatures.addAll(Set.of(BROKEN, BROKEN_2));
        failListingAfterFailedSingleInstall = true;

        startInstaller("broken,broken2");

        verify(featuresService, timeout(TIMEOUT_MS)).refreshFeatures(any());
        assertEquals(2, installRequests.size());
        assertEquals(Set.of(), installedEvents());
    }

    @Test
    public void deactivationStopsInstallingOneAtATime() throws Exception {
        brokenFeatures.add(BROKEN);
        deactivateOnSingleInstall = true;

        startInstaller("good1,broken,good2");

        verify(featuresService, timeout(TIMEOUT_MS)).refreshFeatures(any());
        assertEquals(2, installRequests.size());
    }

    @Test
    public void deactivationBeforeFirstSingleInstallStopsInstallingOneAtATime() throws Exception {
        brokenFeatures.add(BROKEN);
        deactivateBeforeFirstSingleInstall = true;

        startInstaller("good1,broken,good2");

        verify(featuresService, timeout(TIMEOUT_MS)).refreshFeatures(any());
        assertEquals(List.of(Set.of(GOOD_1, BROKEN, GOOD_2)), installRequests);
    }

    @Test
    public void installationIsRetriedIfInstalledFeaturesCannotBeListed() throws Exception {
        mockAddonsConfiguration("good1");
        listingFails = true;

        startInstaller("good1");
        assertTrue(installedListingFailed.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
        listingFails = false;
        syncUntil(() -> !installRequests.isEmpty());

        verify(featuresService, timeout(TIMEOUT_MS)).refreshFeatures(any());
        assertEquals(List.of(Set.of(GOOD_1)), installRequests);
        assertEquals(Set.of(GOOD_1), installedEvents());
    }

    @Test
    public void uninstallationIsRetriedIfAllFeaturesCannotBeListed() throws Exception {
        installedFeatures.add(GOOD_1);
        requiredFeatures.add(GOOD_1);
        mockAddonsConfiguration("");
        allListingFails = true;

        startInstaller("");
        assertTrue(listingFailed.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
        allListingFails = false;
        syncUntil(() -> !uninstallRequests.isEmpty());

        verify(featuresService, timeout(TIMEOUT_MS)).refreshFeatures(any());
        assertEquals(List.of(GOOD_1), uninstallRequests);
    }

    @Test
    public void uninstallationIsRetriedIfInstalledFeaturesCannotBeListedForIt() throws Exception {
        installedFeatures.add(GOOD_1);
        requiredFeatures.add(GOOD_1);
        mockAddonsConfiguration("");
        listingFailsAfterAllFeatures = true;

        startInstaller("");
        assertTrue(installedListingFailed.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
        listingFails = false;
        syncUntil(() -> !uninstallRequests.isEmpty());

        // the failed pass and the retry both refresh the features
        verify(featuresService, timeout(TIMEOUT_MS).atLeast(2)).refreshFeatures(any());
        assertEquals(List.of(GOOD_1), uninstallRequests);
    }

    private void mockAddonsConfiguration(String bindings) throws IOException {
        Configuration addonsConfig = mock(Configuration.class);
        when(addonsConfig.getProperties()).thenReturn(new Hashtable<>(Map.of("binding", bindings)));
        when(configurationAdmin.getConfiguration("org.openhab.addons")).thenReturn(addonsConfig);
    }

    /**
     * Runs the scheduled sync until the condition holds. The first pass may still be finishing, and the sync skips
     * the configuration while a pass is running.
     */
    private void syncUntil(BooleanSupplier condition) throws InterruptedException {
        FeatureInstaller installer = Objects.requireNonNull(this.installer);
        long deadline = System.currentTimeMillis() + TIMEOUT_MS;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
            installer.syncConfiguration();
            Thread.sleep(50);
        }
        assertTrue(condition.getAsBoolean(), "Configuration was not processed again");
    }

    @Test
    public void configuredDependencyStaysWhenTheAddonDependingOnItIsRemoved() throws Exception {
        startInstaller("withdep");
        awaitEvent(WITH_DEP, "installed");

        // e.g. the user installs the add-on that was only installed as a dependency, and removes the other one later
        modifyUntil("withdep,shared", () -> requiredFeatures.contains(SHARED));
        modifyUntil("shared", () -> !requiredFeatures.contains(WITH_DEP));
        awaitEvent(WITH_DEP, "uninstalled");

        assertEquals(Set.of(SHARED), installedFeatures);
        assertEquals(Set.of(SHARED), requiredFeatures);
    }

    @Test
    public void installedAddonsAreNotInstalledAgain() throws Exception {
        startInstaller("good1");
        awaitEvent(GOOD_1, "installed");

        modifyUntil("good1,good2", () -> installedFeatures.contains(GOOD_2));
        awaitEvent(GOOD_2, "installed");

        assertEquals(List.of(Set.of(GOOD_1), Set.of(GOOD_2)), installRequests);
    }

    /**
     * The installer only takes a configuration that arrives while it finishes a pass with the next one, so the
     * configuration is repeated until the condition is met.
     */
    private void modifyUntil(String bindings, BooleanSupplier condition) throws InterruptedException {
        FeatureInstaller installer = Objects.requireNonNull(this.installer);
        long deadline = System.currentTimeMillis() + TIMEOUT_MS;
        do {
            installer.modified(Map.of("binding", bindings));
            Thread.sleep(50);
        } while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline);
        assertTrue(condition.getAsBoolean(), "Configuration '" + bindings + "' was not applied");
    }

    private void awaitEvent(String featureName, String type) {
        String topic = "openhab/addons/" + featureName.substring(FeatureInstaller.PREFIX.length()) + "/" + type;
        verify(eventPublisher, timeout(TIMEOUT_MS)).post(argThat(event -> topic.equals(event.getTopic())));
    }

    private void deactivateInstaller() throws InterruptedException {
        assertTrue(installerCreated.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
        Objects.requireNonNull(installer).deactivate();
    }

    private void startInstaller(String bindings) {
        installer = new FeatureInstaller(configurationAdmin, featuresService, karService, eventPublisher,
                Map.of("binding", bindings));
        installerCreated.countDown();
    }

    private Set<String> installedEvents() {
        ArgumentCaptor<Event> captor = ArgumentCaptor.forClass(Event.class);
        verify(eventPublisher, atLeast(0)).post(captor.capture());
        Set<String> addons = new HashSet<>();
        for (Event event : captor.getAllValues()) {
            String topic = event.getTopic();
            if (topic.endsWith("/installed")) {
                addons.add(FeatureInstaller.PREFIX
                        + topic.substring("openhab/addons/".length(), topic.length() - "/installed".length()));
            }
        }
        return addons;
    }

    private static Feature feature(String name) {
        Feature feature = mock(Feature.class);
        when(feature.getName()).thenReturn(name);
        when(feature.getId()).thenReturn(name + "/1.0.0");
        return feature;
    }
}
