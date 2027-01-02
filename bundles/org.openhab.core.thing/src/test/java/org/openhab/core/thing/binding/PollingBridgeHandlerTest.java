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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.i18n.ConfigurationException;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.builder.BridgeBuilder;
import org.openhab.core.thing.binding.builder.ThingStatusInfoBuilder;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;

/**
 * Tests for {@link PollingBridgeHandler}. The polling behavior itself is covered by {@link PollingThingHandlerTest}.
 *
 * @author Christian Schreiner - Initial contribution
 */
@NonNullByDefault
class PollingBridgeHandlerTest {

    private static final ThingUID BRIDGE_UID = new ThingUID(new ThingTypeUID("test:bridge"), "bridge");

    private final ManualScheduler scheduler = new ManualScheduler();
    private final List<ThingStatusInfo> statusUpdates = new ArrayList<>();
    private final ThingHandlerCallback callback = mock(ThingHandlerCallback.class);
    private final TestBridgeHandler handler = new TestBridgeHandler(BridgeBuilder
            .create(new ThingTypeUID("test:bridge"), BRIDGE_UID)
            .withConfiguration(new Configuration(Map.of(PollingBridgeHandler.CONFIG_REFRESH_INTERVAL, BigDecimal.TEN)))
            .build(), scheduler);

    private static class TestBridgeHandler extends PollingBridgeHandler<String> {
        final List<String> published = new ArrayList<>();
        boolean fail;
        int polls;
        boolean disposed;
        final List<Exception> failures = new ArrayList<>();
        int releases;
        final List<String> children = new ArrayList<>();
        boolean failInUpdateChildren;
        boolean invalidConfiguration;

        TestBridgeHandler(Bridge bridge, ManualScheduler scheduler) {
            super(bridge, scheduler);
        }

        @Override
        protected void initializePolling() throws ConfigurationException {
            if (invalidConfiguration) {
                throw new ConfigurationException("host missing");
            }
        }

        @Override
        protected Duration getMaxRetryDelay() {
            return Duration.ofSeconds(15);
        }

        @Override
        protected Duration getInitialDelay() {
            return Duration.ZERO;
        }

        @Override
        protected PollFailure mapFailure(Exception cause) {
            failures.add(cause);
            return super.mapFailure(cause);
        }

        @Override
        protected void releaseConnection() {
            releases++;
        }

        @Override
        protected void updateChildren(String data) {
            children.add(data + ":" + getThing().getStatus());
            if (failInUpdateChildren) {
                throw new IllegalStateException("bug in child");
            }
        }

        @Override
        protected String poll() throws IOException {
            polls++;
            if (fail) {
                throw new IOException("unreachable");
            }
            return "data";
        }

        @Override
        protected void updateChannels(String data) {
            published.add(data);
        }

        @Override
        protected void disposePolling() {
            disposed = true;
        }

        @Override
        public void handleCommand(ChannelUID channelUID, Command command) {
            if (command instanceof RefreshType) {
                pollNow();
            }
        }
    }

    @BeforeEach
    void setUp() {
        doAnswer(invocation -> {
            Thing t = invocation.getArgument(0);
            ThingStatusInfo info = invocation.getArgument(1);
            t.setStatusInfo(info);
            statusUpdates.add(info);
            return null;
        }).when(callback).statusUpdated(any(), any());
        handler.setCallback(callback);
    }

    @Test
    void pollsAndGoesOnline() {
        handler.initialize();
        assertEquals(ThingStatus.UNKNOWN, statusUpdates.getLast().getStatus());

        scheduler.runDueTasks();
        scheduler.advance(Duration.ofSeconds(10));

        assertEquals(2, handler.polls);
        assertEquals(ThingStatus.ONLINE, handler.getThing().getStatus());
        assertEquals(List.of("data", "data"), handler.published);
    }

    @Test
    void communicationFailureGoesOfflineAndRecovers() {
        handler.fail = true;
        handler.initialize();
        scheduler.runDueTasks();
        assertEquals(ThingStatusDetail.COMMUNICATION_ERROR, handler.getThing().getStatusInfo().getStatusDetail());

        handler.fail = false;
        scheduler.advance(Duration.ofSeconds(10));
        assertEquals(ThingStatus.ONLINE, handler.getThing().getStatus());
    }

    @Test
    void disposeStopsPolling() {
        handler.initialize();
        scheduler.runDueTasks();

        handler.dispose();
        scheduler.advance(Duration.ofHours(1));

        assertTrue(handler.disposed);
        assertEquals(1, handler.polls);
    }

    @Test
    void configurationErrorPreventsPolling() {
        handler.invalidConfiguration = true;

        handler.initialize();

        assertEquals(ThingStatusDetail.CONFIGURATION_ERROR, statusUpdates.getLast().getStatusDetail());
        assertNull(scheduler.nextDelay());
    }

    @Test
    void failuresAreReportedToTheBindingAndRetriedUpToTheMaximumDelay() {
        handler.fail = true;
        handler.initialize();
        scheduler.runDueTasks();
        assertEquals(1, handler.failures.size());
        assertEquals(1, handler.releases);

        scheduler.advance(Duration.ofSeconds(10));

        assertEquals(2, handler.failures.size());
        assertEquals(Duration.ofSeconds(15), scheduler.nextDelay());
    }

    @Test
    void pollRequestsAreHandled() {
        handler.initialize();
        scheduler.runDueTasks();

        handler.pollAfter(Duration.ofSeconds(2));
        assertEquals(Duration.ofSeconds(2), scheduler.nextDelay());

        handler.handleCommand(new ChannelUID(BRIDGE_UID, "channel"), RefreshType.REFRESH);
        assertEquals(Duration.ZERO, scheduler.nextDelay());
    }

    @Test
    void childrenAreUpdatedWhenTheBridgeIsOnlineAndCannotTakeItOffline() {
        handler.failInUpdateChildren = true;
        handler.initialize();
        scheduler.runDueTasks();
        scheduler.advance(Duration.ofSeconds(10));

        assertEquals(List.of("data:ONLINE", "data:ONLINE"), handler.children);
        assertEquals(ThingStatus.ONLINE, handler.getThing().getStatus());
        assertEquals(0, handler.releases);
        assertEquals(Duration.ofSeconds(10), scheduler.nextDelay());
    }

    @Test
    void childrenAreNotUpdatedAfterAFailedPoll() {
        handler.fail = true;
        handler.initialize();
        scheduler.runDueTasks();

        assertTrue(handler.children.isEmpty());
    }

    @Test
    void pausesWhileItsOwnBridgeIsOffline() {
        ThingTypeUID parentTypeUID = new ThingTypeUID("test:parent");
        ThingUID parentUID = new ThingUID(parentTypeUID, "parent");
        Bridge parent = BridgeBuilder.create(parentTypeUID, parentUID).build();
        parent.setStatusInfo(ThingStatusInfoBuilder.create(ThingStatus.OFFLINE).build());
        when(callback.getBridge(parentUID)).thenReturn(parent);
        handler.getThing().setBridgeUID(parentUID);
        handler.initialize();
        assertEquals(ThingStatusDetail.BRIDGE_OFFLINE, statusUpdates.getLast().getStatusDetail());
        assertNull(scheduler.nextDelay());

        parent.setStatusInfo(ThingStatusInfoBuilder.create(ThingStatus.ONLINE).build());
        handler.bridgeStatusChanged(parent.getStatusInfo());

        assertEquals(Duration.ZERO, scheduler.nextDelay());
    }
}
