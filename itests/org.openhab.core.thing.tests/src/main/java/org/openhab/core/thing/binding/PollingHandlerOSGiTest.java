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
package org.openhab.core.thing.binding;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.events.Event;
import org.openhab.core.events.EventSubscriber;
import org.openhab.core.test.java.JavaOSGiTest;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.ManagedThingProvider;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingRegistry;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.builder.BridgeBuilder;
import org.openhab.core.thing.binding.builder.ThingBuilder;
import org.openhab.core.thing.events.ThingStatusInfoChangedEvent;
import org.openhab.core.thing.i18n.ThingStatusInfoI18nLocalizationService;
import org.openhab.core.thing.type.ThingType;
import org.openhab.core.thing.type.ThingTypeBuilder;
import org.openhab.core.types.Command;
import org.osgi.service.component.ComponentContext;

/**
 * Tests {@link PollingThingHandler} and {@link PollingBridgeHandler} with the framework that calls them.
 *
 * @author Christian Schreiner - Initial contribution
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@NonNullByDefault
public class PollingHandlerOSGiTest extends JavaOSGiTest {

    private static final ThingTypeUID BRIDGE_TYPE_UID = new ThingTypeUID("polling", "bridge");
    private static final ThingTypeUID THING_TYPE_UID = new ThingTypeUID("polling", "thing");
    private static final ThingUID BRIDGE_UID = new ThingUID(BRIDGE_TYPE_UID, "bridge");
    private static final ThingUID THING_UID = new ThingUID(THING_TYPE_UID, BRIDGE_UID, "thing");

    /** The simulated device, which outlives the handlers. */
    private static class Device {
        final AtomicBoolean reachable = new AtomicBoolean(true);
        final AtomicInteger openConnections = new AtomicInteger();
        final AtomicInteger polls = new AtomicInteger();

        void connect() throws IOException {
            polls.incrementAndGet();
            if (!reachable.get()) {
                throw new IOException("unreachable");
            }
            openConnections.set(1);
        }

        void disconnect() {
            openConnections.set(0);
        }
    }

    private static class TestBridgeHandler extends PollingBridgeHandler<String> {
        private final Device device;

        TestBridgeHandler(Bridge bridge, Device device) {
            super(bridge);
            this.device = device;
        }

        @Override
        protected String poll() throws IOException {
            device.connect();
            return "data";
        }

        @Override
        protected void releaseConnection() {
            device.disconnect();
        }

        @Override
        protected void updateChannels(String data) {
        }

        @Override
        public void handleCommand(ChannelUID channelUID, Command command) {
        }

        void refresh() {
            pollNow();
        }
    }

    private static class TestThingHandler extends PollingThingHandler<String> {
        private final Device device;

        TestThingHandler(Thing thing, Device device) {
            super(thing);
            this.device = device;
        }

        @Override
        protected Duration getInitialDelay() {
            return Duration.ofMillis(100);
        }

        @Override
        protected String poll() throws IOException {
            device.connect();
            return "data";
        }

        @Override
        protected void releaseConnection() {
            device.disconnect();
        }

        @Override
        protected void updateChannels(String data) {
        }

        @Override
        public void handleCommand(ChannelUID channelUID, Command command) {
        }
    }

    private final Device bridgeDevice = new Device();
    private final Device thingDevice = new Device();
    /** The status changes of the Thing as published on the event bus. */
    private final List<ThingStatus> thingStatusChanges = new CopyOnWriteArrayList<>();

    private final BaseThingHandlerFactory handlerFactory = new BaseThingHandlerFactory() {
        @Override
        public boolean supportsThingType(ThingTypeUID thingTypeUID) {
            return "polling".equals(thingTypeUID.getBindingId());
        }

        @Override
        protected @Nullable ThingHandler createHandler(Thing thing) {
            return thing instanceof Bridge bridge ? new TestBridgeHandler(bridge, bridgeDevice)
                    : new TestThingHandler(thing, thingDevice);
        }
    };

    private @NonNullByDefault({}) ManagedThingProvider managedThingProvider;
    private @NonNullByDefault({}) ThingRegistry thingRegistry;
    private @Mock @NonNullByDefault({}) ComponentContext componentContextMock;

    @BeforeEach
    public void beforeEach() {
        registerVolatileStorageService();
        managedThingProvider = getService(ManagedThingProvider.class);
        assertNotNull(managedThingProvider);
        thingRegistry = getService(ThingRegistry.class);
        assertNotNull(thingRegistry);
        // the framework initializes a Thing only when its type is known
        ThingType bridgeType = ThingTypeBuilder.instance(BRIDGE_TYPE_UID, "Bridge").buildBridge();
        ThingType thingType = ThingTypeBuilder.instance(THING_TYPE_UID, "Thing").build();
        ThingTypeProvider thingTypeProvider = mock(ThingTypeProvider.class);
        when(thingTypeProvider.getThingType(eq(BRIDGE_TYPE_UID), nullable(Locale.class))).thenReturn(bridgeType);
        when(thingTypeProvider.getThingType(eq(THING_TYPE_UID), nullable(Locale.class))).thenReturn(thingType);
        registerService(thingTypeProvider);
        when(componentContextMock.getBundleContext()).thenReturn(bundleContext);
        handlerFactory.activate(componentContextMock);
        registerService(handlerFactory, ThingHandlerFactory.class.getName());
        registerService(new EventSubscriber() {
            @Override
            public Set<String> getSubscribedEventTypes() {
                return Set.of(ThingStatusInfoChangedEvent.TYPE);
            }

            @Override
            public void receive(Event event) {
                if (event instanceof ThingStatusInfoChangedEvent changed && THING_UID.equals(changed.getThingUID())) {
                    thingStatusChanges.add(changed.getStatusInfo().getStatus());
                }
            }
        }, EventSubscriber.class.getName());
    }

    @AfterEach
    public void afterEach() {
        managedThingProvider.getAll().forEach(thing -> managedThingProvider.remove(thing.getUID()));
        unregisterService(ThingHandlerFactory.class.getName());
        handlerFactory.deactivate(componentContextMock);
    }

    private void addBridgeAndThing() {
        managedThingProvider
                .add(BridgeBuilder.create(BRIDGE_TYPE_UID, BRIDGE_UID).withConfiguration(interval(3600)).build());
        managedThingProvider.add(ThingBuilder.create(THING_TYPE_UID, THING_UID).withBridge(BRIDGE_UID)
                .withConfiguration(interval(3600)).build());
    }

    private static Configuration interval(int seconds) {
        return new Configuration(Map.of(PollingThingHandler.CONFIG_REFRESH_INTERVAL, BigDecimal.valueOf(seconds)));
    }

    private Thing thing(ThingUID uid) {
        Thing thing = thingRegistry.get(uid);
        assertNotNull(thing);
        return thing;
    }

    private void waitForStatus(ThingUID uid, ThingStatus status, ThingStatusDetail detail) {
        waitForAssert(() -> {
            assertEquals(status, thing(uid).getStatus());
            assertEquals(detail, thing(uid).getStatusInfo().getStatusDetail());
        });
    }

    private void refreshBridge() {
        ThingHandler handler = thing(BRIDGE_UID).getHandler();
        assertInstanceOf(TestBridgeHandler.class, handler);
        ((TestBridgeHandler) handler).refresh();
    }

    @Test
    public void thingGoesOnlineWithItsBridgeWithoutBeingOffline() {
        addBridgeAndThing();

        waitForStatus(BRIDGE_UID, ThingStatus.ONLINE, ThingStatusDetail.NONE);
        waitForStatus(THING_UID, ThingStatus.ONLINE, ThingStatusDetail.NONE);
        waitForAssert(() -> assertTrue(thingStatusChanges.contains(ThingStatus.ONLINE)));
        assertFalse(thingStatusChanges.contains(ThingStatus.OFFLINE), thingStatusChanges.toString());
    }

    @Test
    public void thingFollowsItsBridgeOfflineAndBackOnline() {
        addBridgeAndThing();
        waitForStatus(THING_UID, ThingStatus.ONLINE, ThingStatusDetail.NONE);

        bridgeDevice.reachable.set(false);
        refreshBridge();
        waitForStatus(BRIDGE_UID, ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR);
        // released before the status was updated
        waitForStatus(THING_UID, ThingStatus.OFFLINE, ThingStatusDetail.BRIDGE_OFFLINE);
        waitForAssert(() -> assertEquals(0, thingDevice.openConnections.get()));
        assertEquals(0, bridgeDevice.openConnections.get());

        bridgeDevice.reachable.set(true);
        refreshBridge();
        waitForStatus(BRIDGE_UID, ThingStatus.ONLINE, ThingStatusDetail.NONE);
        waitForStatus(THING_UID, ThingStatus.ONLINE, ThingStatusDetail.NONE);
    }

    @Test
    public void changedConfigurationIsAppliedAndItsErrorIsTranslated() {
        addBridgeAndThing();
        waitForStatus(THING_UID, ThingStatus.ONLINE, ThingStatusDetail.NONE);

        thingRegistry.updateConfiguration(THING_UID,
                Map.of(PollingThingHandler.CONFIG_REFRESH_INTERVAL, BigDecimal.valueOf(-1)));
        waitForStatus(THING_UID, ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR);
        waitForAssert(() -> assertEquals(0, thingDevice.openConnections.get()));
        ThingStatusInfoI18nLocalizationService localizationService = getService(
                ThingStatusInfoI18nLocalizationService.class);
        assertNotNull(localizationService);
        assertEquals("Parameter \"refreshInterval\" must be a positive whole number of seconds.",
                localizationService.getLocalizedThingStatusInfo(thing(THING_UID), Locale.ENGLISH).getDescription());

        int polls = thingDevice.polls.get();
        thingRegistry.updateConfiguration(THING_UID,
                Map.of(PollingThingHandler.CONFIG_REFRESH_INTERVAL, BigDecimal.valueOf(1)));
        waitForStatus(THING_UID, ThingStatus.ONLINE, ThingStatusDetail.NONE);
        waitForAssert(() -> assertTrue(thingDevice.polls.get() >= polls + 2));
    }

    @Test
    public void removedThingReleasesItsConnectionWithoutGoingOffline() {
        managedThingProvider.add(ThingBuilder.create(THING_TYPE_UID, THING_UID).withConfiguration(interval(1)).build());
        waitForStatus(THING_UID, ThingStatus.ONLINE, ThingStatusDetail.NONE);
        Thing thing = thing(THING_UID);

        thingRegistry.remove(THING_UID);

        waitForAssert(() -> assertNull(thingRegistry.get(THING_UID)));
        waitForAssert(() -> assertNull(thing.getHandler()));
        waitForAssert(() -> assertEquals(0, thingDevice.openConnections.get()));
        assertFalse(thingStatusChanges.contains(ThingStatus.OFFLINE), thingStatusChanges.toString());
    }
}
