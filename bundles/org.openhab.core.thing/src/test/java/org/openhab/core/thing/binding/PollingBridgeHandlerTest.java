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
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.builder.BridgeBuilder;
import org.openhab.core.types.Command;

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
    private @NonNullByDefault({}) TestBridgeHandler handler;

    private static class TestBridgeHandler extends PollingBridgeHandler<String> {
        final List<String> published = new ArrayList<>();
        boolean fail;
        int polls;
        boolean disposed;

        TestBridgeHandler(Bridge bridge, ManualScheduler scheduler) {
            super(bridge, scheduler);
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
        }
    }

    @BeforeEach
    void setUp() {
        Bridge bridge = BridgeBuilder.create(new ThingTypeUID("test:bridge"), BRIDGE_UID)
                .withConfiguration(
                        new Configuration(Map.of(PollingBridgeHandler.CONFIG_REFRESH_INTERVAL, BigDecimal.TEN)))
                .build();
        handler = new TestBridgeHandler(bridge, scheduler);
        ThingHandlerCallback callback = mock(ThingHandlerCallback.class);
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
}
