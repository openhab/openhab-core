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
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openhab.core.config.core.ConfigUtil;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.config.core.validation.ConfigValidationException;
import org.openhab.core.config.core.validation.ConfigValidationMessage;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.builder.ChannelBuilder;
import org.openhab.core.thing.binding.builder.ThingBuilder;
import org.openhab.core.types.Command;
import org.osgi.framework.Bundle;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * Tests for {@link BaseThingHandler}.
 *
 * @author Florian Hotze - Initial contribution
 * @author Christopher Smith - Tests that configuration logs show keys only
 */
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(value = "org.openhab.core.config.core.ConfigUtil", mode = ResourceAccessMode.READ_WRITE)
@NonNullByDefault
class BaseThingHandlerTest {

    private static final ThingTypeUID THING_TYPE_UID = new ThingTypeUID("test:type");
    private static final ThingUID THING_UID = new ThingUID(THING_TYPE_UID, "thing");

    private @NonNullByDefault({}) ThingHandlerCallback callback;
    private @NonNullByDefault({}) TestThingHandler handler;
    private @NonNullByDefault({}) ListAppender<ILoggingEvent> logAppender;

    private static class TestThingHandler extends BaseThingHandler {
        public TestThingHandler(Thing thing) {
            super(thing);
        }

        @Override
        public void handleCommand(ChannelUID channelUID, Command command) {
        }

        @Override
        public void initialize() {
        }

        public void replaceThing(Thing thing) {
            setThing(thing);
        }
    }

    private static class ConfigUtilAccessor extends ConfigUtil {
        static void setEnv(Map<String, String> values) {
            setEnvProvider(values::get);
        }

        static void resetEnv() {
            setEnvProvider(System::getenv);
        }
    }

    @BeforeEach
    public void setup() throws Exception {
        callback = mock(ThingHandlerCallback.class);
        Thing thing = ThingBuilder.create(THING_TYPE_UID, THING_UID.getId())
                .withConfiguration(new Configuration(Map.of("p1", "${ENV:VAR}", "p2", "${ENV:FOO}"))).build();
        handler = new TestThingHandler(thing);
        handler.setCallback(callback);

        ConfigUtilAccessor.setEnv(Map.of("VAR", "resolved-var", "FOO", "resolved-foo", "BAR", "resolved-bar"));

        logAppender = new ListAppender<>();
        logAppender.start();
        ((Logger) LoggerFactory.getLogger(BaseThingHandler.class)).addAppender(logAppender);
    }

    @AfterEach
    public void tearDown() throws Exception {
        ((Logger) LoggerFactory.getLogger(BaseThingHandler.class)).detachAppender(logAppender);
        ConfigUtilAccessor.resetEnv();
    }

    private static final String PLAIN_VALUE = "plain-value-must-not-be-logged";

    private Configuration configWithUnresolvableVariable() {
        return new Configuration(Map.of("p1", "${ENV:MISSING}", "p2", PLAIN_VALUE));
    }

    private ConfigValidationException validationExceptionWithValue() {
        return new ConfigValidationException(mock(Bundle.class), null, List.of(new ConfigValidationMessage("p2",
                "The value {0} does not match the pattern.", "pattern_violated", PLAIN_VALUE)));
    }

    private void assertLoggedMessageKey() {
        assertTrue(
                logAppender.list.stream().anyMatch(event -> event.getFormattedMessage().contains("pattern_violated")),
                "Expected the message key in the log");
    }

    private void assertLoggedKeysWithoutValues() {
        List<String> messages = logAppender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        assertFalse(messages.isEmpty(), "Expected a log message");
        messages.forEach(message -> {
            assertTrue(message.contains("p2"), message);
            assertFalse(message.contains(PLAIN_VALUE), message);
        });
    }

    @Test
    public void testGetConfigLogsKeysOnlyWhenResolutionFails() {
        TestThingHandler newHandler = new TestThingHandler(
                handler.editThing().withConfiguration(configWithUnresolvableVariable()).build());

        newHandler.getConfig();

        assertLoggedKeysWithoutValues();
    }

    @Test
    public void testSetThingLogsKeysOnlyWhenResolutionFails() {
        handler.replaceThing(handler.editThing().withConfiguration(configWithUnresolvableVariable()).build());

        assertLoggedKeysWithoutValues();
    }

    @Test
    public void testUpdateThingLogsKeysOnlyWhenResolutionFails() {
        handler.updateThing(handler.editThing().withConfiguration(configWithUnresolvableVariable()).build());

        assertLoggedKeysWithoutValues();
        verify(callback, never()).thingUpdated(any());
    }

    @Test
    public void testUpdateThingLogsKeysOnlyWhenValidationFails() {
        doThrow(validationExceptionWithValue()).when(callback).validateConfigurationParameters(any(Thing.class),
                anyMap());

        handler.updateThing(handler.editThing()
                .withConfiguration(new Configuration(Map.of("p1", "value", "p2", PLAIN_VALUE))).build());

        assertLoggedKeysWithoutValues();
        assertLoggedMessageKey();
        verify(callback, never()).thingUpdated(any());
    }

    private Thing thingWithChannelConfiguration(Configuration channelConfiguration) {
        Channel channel = ChannelBuilder.create(new ChannelUID(THING_UID, "channel"))
                .withConfiguration(channelConfiguration).build();
        return handler.editThing().withChannel(channel).build();
    }

    @Test
    public void testUpdateThingLogsChannelAndKeysOnlyWhenChannelValidationFails() {
        doThrow(validationExceptionWithValue()).when(callback).validateConfigurationParameters(any(Channel.class),
                anyMap());

        handler.updateThing(thingWithChannelConfiguration(new Configuration(Map.of("p2", PLAIN_VALUE))));

        assertLoggedKeysWithoutValues();
        assertLoggedMessageKey();
        assertTrue(logAppender.list.getFirst().getFormattedMessage().contains("test:type:thing:channel"));
        verify(callback, never()).thingUpdated(any());
    }

    @Test
    public void testUpdateConfigurationLogsKeysOnlyWhenResolutionFails() {
        handler.updateConfiguration(configWithUnresolvableVariable());

        assertLoggedKeysWithoutValues();
        verify(callback, never()).thingUpdated(any());
    }

    @Test
    public void testUpdateConfigurationLogsKeysOnlyWhenValidationFails() {
        doThrow(validationExceptionWithValue()).when(callback).validateConfigurationParameters(any(Thing.class),
                anyMap());

        handler.updateConfiguration(new Configuration(Map.of("p1", "value", "p2", PLAIN_VALUE)));

        assertLoggedKeysWithoutValues();
        assertLoggedMessageKey();
        verify(callback, never()).thingUpdated(any());
    }

    @Test
    public void testGetConfig() {
        Configuration config = handler.getConfig();
        assertEquals("resolved-var", config.get("p1"));
        assertEquals("resolved-foo", config.get("p2"));
    }

    public static class ConfigClass {
        public String p1 = "";
        public String p2 = "";
    }

    @Test
    public void testGetConfigAs() {
        ConfigClass config = handler.getConfig().as(ConfigClass.class);
        assertEquals("resolved-var", config.p1);
        assertEquals("resolved-foo", config.p2);
    }

    @Test
    public void testResolvedConfigAfterThingUpdate() {
        // Notify the handler: Thing updated with new configuration
        Thing thing = handler.editThing()
                .withConfiguration(new Configuration(Map.of("p1", "${ENV:FOO}", "p2", "${ENV:BAR}"))).build();
        handler.thingUpdated(thing);

        assertEquals("resolved-foo", handler.getConfig().get("p1"));
        assertEquals("resolved-bar", handler.getConfig().get("p2"));
    }

    @Test
    public void testResolvedConfigAfterSetThing() {
        handler.getConfig();
        Thing thing = handler.editThing()
                .withConfiguration(new Configuration(Map.of("p1", "${ENV:FOO}", "p2", "${ENV:BAR}"))).build();

        handler.replaceThing(thing);

        assertEquals("resolved-foo", handler.getConfig().get("p1"));
        assertEquals("resolved-bar", handler.getConfig().get("p2"));
    }

    @Test
    public void testResolvedConfigAfterUpdateThing() {
        // Action: Update the Thing with new configuration
        Thing newThing = ThingBuilder.create(THING_TYPE_UID, THING_UID.getId())
                .withConfiguration(new Configuration(Map.of("p1", "${ENV:FOO}", "p2", "${ENV:BAR}"))).build();
        handler.updateThing(newThing);

        assertEquals("resolved-foo", handler.getConfig().get("p1"));
        assertEquals("resolved-bar", handler.getConfig().get("p2"));
    }

    @Test
    public void testResolvedConfigAfterConfigurationUpdate() {
        // Action: Update the configuration
        Configuration newConfig = new Configuration(Map.of("p1", "${ENV:FOO}", "p2", "${ENV:BAR}"));
        handler.updateConfiguration(newConfig);

        assertEquals("resolved-foo", handler.getConfig().get("p1"));
        assertEquals("resolved-bar", handler.getConfig().get("p2"));
    }

    @Test
    public void testHandleConfigurationUpdate() {
        handler.handleConfigurationUpdate(Map.of("p1", "${ENV:VAR}_suffix"));

        assertEquals("resolved-var_suffix", handler.getConfig().get("p1"));
        assertEquals("resolved-foo", handler.getConfig().get("p2"));
    }

    @Test
    public void testUpdateStatusDerivesStatusFromDetail() {
        Map<ThingStatusDetail, ThingStatus> expectedStatuses = Map.ofEntries(
                Map.entry(ThingStatusDetail.NOT_YET_READY, ThingStatus.UNINITIALIZED),
                Map.entry(ThingStatusDetail.HANDLER_MISSING_ERROR, ThingStatus.UNINITIALIZED),
                Map.entry(ThingStatusDetail.HANDLER_REGISTERING_ERROR, ThingStatus.UNINITIALIZED),
                Map.entry(ThingStatusDetail.HANDLER_INITIALIZING_ERROR, ThingStatus.UNINITIALIZED),
                Map.entry(ThingStatusDetail.HANDLER_CONFIGURATION_PENDING, ThingStatus.UNINITIALIZED),
                Map.entry(ThingStatusDetail.BRIDGE_UNINITIALIZED, ThingStatus.UNINITIALIZED),
                Map.entry(ThingStatusDetail.DISABLED, ThingStatus.UNINITIALIZED),
                Map.entry(ThingStatusDetail.CONFIGURATION_PENDING, ThingStatus.ONLINE),
                Map.entry(ThingStatusDetail.COMMUNICATION_ERROR, ThingStatus.OFFLINE),
                Map.entry(ThingStatusDetail.CONFIGURATION_ERROR, ThingStatus.OFFLINE),
                Map.entry(ThingStatusDetail.AUTHORIZATION_PENDING, ThingStatus.OFFLINE),
                Map.entry(ThingStatusDetail.BRIDGE_OFFLINE, ThingStatus.OFFLINE),
                Map.entry(ThingStatusDetail.FIRMWARE_UPDATING, ThingStatus.OFFLINE),
                Map.entry(ThingStatusDetail.DUTY_CYCLE, ThingStatus.OFFLINE),
                Map.entry(ThingStatusDetail.GONE, ThingStatus.OFFLINE));

        expectedStatuses.forEach((detail, status) -> {
            handler.updateStatus(detail, "description");
            verify(callback).statusUpdated(handler.getThing(), new ThingStatusInfo(status, detail, "description"));
            clearInvocations(callback);
        });
    }

    @Test
    public void testUpdateStatusRejectsNoneDetail() {
        assertThrows(IllegalArgumentException.class, () -> handler.updateStatus(ThingStatusDetail.NONE, "description"));
        assertThrows(IllegalArgumentException.class,
                () -> handler.updateStatus(ThingStatusDetail.ONLINE.NONE, "description"));
        assertThrows(IllegalArgumentException.class,
                () -> handler.updateStatus(ThingStatusDetail.OFFLINE.NONE, "description"));
        verifyNoInteractions(callback);
    }

    @Test
    public void testUpdateStatusWithoutDetail() {
        handler.updateStatus(ThingStatus.ONLINE);

        verify(callback).statusUpdated(handler.getThing(),
                new ThingStatusInfo(ThingStatus.ONLINE, ThingStatusDetail.NONE, null));
    }

    @Test
    public void testUpdateStatusWithoutDetailWithDescription() {
        handler.updateStatus(ThingStatus.ONLINE, "online description");
        handler.updateStatus(ThingStatus.OFFLINE, "offline description");

        verify(callback).statusUpdated(handler.getThing(),
                new ThingStatusInfo(ThingStatus.ONLINE, ThingStatusDetail.NONE, "online description"));
        verify(callback).statusUpdated(handler.getThing(),
                new ThingStatusInfo(ThingStatus.OFFLINE, ThingStatusDetail.NONE, "offline description"));
    }

    @Test
    @SuppressWarnings("removal")
    public void testLegacyUpdateStatusPreservesDescriptionWithoutDetail() {
        handler.updateStatus(ThingStatus.ONLINE, ThingStatusDetail.NONE, "legacy description");

        verify(callback).statusUpdated(handler.getThing(),
                new ThingStatusInfo(ThingStatus.ONLINE, ThingStatusDetail.NONE, "legacy description"));
    }
}
