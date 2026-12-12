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
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.openhab.core.addon.marketplace.AbstractRemoteAddonService.CONFIG_REMOTE_ENABLED;
import static org.openhab.core.addon.marketplace.MarketplaceConstants.UIWIDGETS_CONTENT_TYPE;

import java.io.IOException;
import java.util.Dictionary;
import java.util.Hashtable;
import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.addon.AddonInfoRegistry;
import org.openhab.core.addon.marketplace.internal.community.CommunityMarketplaceAddonService;
import org.openhab.core.addon.marketplace.internal.json.JsonAddonService;
import org.openhab.core.addon.marketplace.test.TestAddonHandler;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.openhab.core.test.java.JavaTest;
import org.openhab.core.test.storage.VolatileStorage;
import org.osgi.service.cm.Configuration;
import org.osgi.service.cm.ConfigurationAdmin;

/**
 * Tests the start of the community marketplace and JSON add-on services, whose handlers are bound after they are
 * created. Remote access is turned off, so no test contacts a real marketplace.
 *
 * @author Dan Cunningham - Initial contribution
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@NonNullByDefault
public class RemoteAddonServiceStartupTest extends JavaTest {
    private static final BundleVersion CORE_VERSION = new BundleVersion("5.3.0");

    private @Mock @NonNullByDefault({}) StorageService storageService;
    private @Mock @NonNullByDefault({}) AddonInfoRegistry addonInfoRegistry;
    private @Mock @NonNullByDefault({}) ConfigurationAdmin configurationAdmin;
    private @Mock @NonNullByDefault({}) EventPublisher eventPublisher;
    private @Mock @NonNullByDefault({}) Configuration configuration;

    private final Storage<String> storage = new VolatileStorage<>();
    private @Nullable AbstractRemoteAddonService addonService;

    @BeforeEach
    public void setUp() throws IOException {
        Dictionary<String, Object> properties = new Hashtable<>();
        properties.put(CONFIG_REMOTE_ENABLED, false);
        doReturn(storage).when(storageService).getStorage(anyString());
        doReturn(configuration).when(configurationAdmin).getConfiguration("org.openhab.addons", null);
        doReturn(properties).when(configuration).getProperties();
    }

    @AfterEach
    public void tearDown() {
        AbstractRemoteAddonService service = addonService;
        if (service != null) {
            service.cancelScheduledRefresh();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "marketplace", "json" })
    public void testStoredAddonIsKeptWhenServiceStartsBeforeHandlers(String serviceId) {
        String uid = serviceId + ":123";
        storage.put(uid, getWidgetRecord(uid));

        addonService = createAddonService(serviceId);

        assertThat(storage.containsKey(uid), is(true));
    }

    @ParameterizedTest
    @ValueSource(strings = { "marketplace", "json" })
    public void testAddingHandlerRefreshesSource(String serviceId) {
        String uid = serviceId + ":123";
        storage.put(uid, getWidgetRecord(uid));
        AbstractRemoteAddonService service = createAddonService(serviceId);
        addonService = service;

        // the widget was deleted, so the refresh drops its record
        service.addAddonHandler(new TestAddonHandler(Set.of("ui"), UIWIDGETS_CONTENT_TYPE));

        waitForAssert(() -> assertThat(storage.containsKey(uid), is(false)));
    }

    private AbstractRemoteAddonService createAddonService(String serviceId) {
        if ("marketplace".equals(serviceId)) {
            return new CommunityMarketplaceAddonService(eventPublisher, configurationAdmin, storageService,
                    addonInfoRegistry, Map.of("enable", false)) {
                @Override
                protected BundleVersion getCoreVersion() {
                    return CORE_VERSION;
                }
            };
        }
        return new JsonAddonService(eventPublisher, storageService, configurationAdmin, addonInfoRegistry, Map.of()) {
            @Override
            protected BundleVersion getCoreVersion() {
                return CORE_VERSION;
            }
        };
    }

    private String getWidgetRecord(String uid) {
        return """
                {"uid":"%s","id":"123","label":"Clock Widget","version":"","compatible":true,\
                "contentType":"%s","author":"someone","verifiedAuthor":false,"installed":true,"type":"ui",\
                "configDescriptionURI":"","keywords":"","countries":[],"connection":"",\
                "properties":{"yaml_content":"uid: clock_widget"},"loggerPackages":[]}
                """.formatted(uid, UIWIDGETS_CONTENT_TYPE);
    }
}
