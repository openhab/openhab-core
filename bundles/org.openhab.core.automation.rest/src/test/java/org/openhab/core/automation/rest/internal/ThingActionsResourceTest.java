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
package org.openhab.core.automation.rest.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.automation.annotation.RuleAction;
import org.openhab.core.automation.handler.ActionHandler;
import org.openhab.core.automation.handler.ModuleHandlerFactory;
import org.openhab.core.automation.module.provider.AnnotationActionModuleTypeHelper;
import org.openhab.core.automation.type.ActionType;
import org.openhab.core.automation.type.ModuleTypeRegistry;
import org.openhab.core.automation.util.ActionInputsHelper;
import org.openhab.core.io.rest.LocaleService;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.binding.ThingActions;
import org.openhab.core.thing.binding.ThingActionsScope;
import org.openhab.core.thing.binding.ThingHandler;
import org.openhab.core.thing.binding.builder.ThingBuilder;

import jakarta.ws.rs.core.Response;

/**
 * Tests for {@link ThingActionsResource} - verifies the regular expression used in the REST path template for
 * executing thing actions, i.e. the accepted forms of an action UID, that only actions of the given thing are
 * executed and that the action handler is released afterwards.
 *
 * @author Kai Kreuzer - Initial contribution
 * @author Dan Cunningham - Tests that only actions of the given thing are executed
 * @author Florian Hotze - Tests that the action handler is released
 */
@NonNullByDefault
public class ThingActionsResourceTest {

    private static final Pattern ACTION_UID_PATTERN = Pattern.compile(ThingActionsResource.ACTION_UID_PATH_REGEX);

    private static final ThingTypeUID THING_TYPE_UID = new ThingTypeUID("binding", "thing-type");
    private static final String THING_UID = "binding:thing-type:thing";
    private static final String OTHER_THING_UID = "binding:thing-type:other";
    private static final String RULE_ACTION_TYPE_UID = "custom.RuleAction";

    private final ModuleTypeRegistry moduleTypeRegistryMock = mock(ModuleTypeRegistry.class);
    private final ModuleHandlerFactory moduleHandlerFactoryMock = mock(ModuleHandlerFactory.class);
    private final ActionHandler actionHandlerMock = mock(ActionHandler.class);
    private final ActionInputsHelper actionInputsHelperMock = mock(ActionInputsHelper.class);

    private @NonNullByDefault({}) ThingActionsResource resource;
    private @NonNullByDefault({}) String thingActionTypeUid;

    @BeforeEach
    public void setUp() throws NoSuchMethodException {
        AnnotationActionModuleTypeHelper helper = new AnnotationActionModuleTypeHelper(actionInputsHelperMock);
        thingActionTypeUid = helper.getModuleIdFromMethod("test", TestThingActions.class.getDeclaredMethod("ping"));

        ThingHandler thingHandlerMock = mock(ThingHandler.class);
        when(thingHandlerMock.getThing()).thenReturn(ThingBuilder.create(THING_TYPE_UID, "thing").build());
        ThingActions thingActions = new TestThingActions();
        thingActions.setThingHandler(thingHandlerMock);

        // The handler factory offers both a Thing action and an action type that is meant for rules.
        when(moduleTypeRegistryMock.get(anyString())).thenAnswer(i -> new ActionType(i.getArgument(0), null, null));
        when(moduleHandlerFactoryMock.getTypes()).thenReturn(List.of(thingActionTypeUid, RULE_ACTION_TYPE_UID));
        when(moduleHandlerFactoryMock.getHandler(any(), anyString())).thenReturn(actionHandlerMock);
        when(actionHandlerMock.execute(any())).thenReturn(Map.of("result", "pong"));

        resource = new ThingActionsResource(mock(LocaleService.class), moduleTypeRegistryMock, actionInputsHelperMock,
                helper);
        resource.addModuleHandlerFactory(moduleHandlerFactoryMock);
        resource.addThingActions(thingActions);
    }

    @Test
    public void shouldExecuteActionOfThing() {
        Response response = resource.executeThingAction(THING_UID, thingActionTypeUid, null, Map.of());

        assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
        assertEquals(Map.of("result", "pong"), response.getEntity());
    }

    @Test
    public void shouldReleaseHandlerAfterExecution() {
        resource.executeThingAction(THING_UID, thingActionTypeUid, null, Map.of());

        verify(moduleHandlerFactoryMock).ungetHandler(any(), anyString(), eq(actionHandlerMock));
    }

    @Test
    public void shouldReleaseHandlerWhenExecutionFails() {
        when(actionHandlerMock.execute(any())).thenThrow(new IllegalStateException("failed"));

        Response response = resource.executeThingAction(THING_UID, thingActionTypeUid, null, Map.of());

        assertEquals(Response.Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
        verify(moduleHandlerFactoryMock).ungetHandler(any(), anyString(), eq(actionHandlerMock));
    }

    @Test
    public void shouldReleaseHandlerWhenExecutionThrowsError() {
        when(actionHandlerMock.execute(any())).thenThrow(new StackOverflowError());

        assertThrows(StackOverflowError.class,
                () -> resource.executeThingAction(THING_UID, thingActionTypeUid, null, Map.of()));
        verify(moduleHandlerFactoryMock).ungetHandler(any(), anyString(), eq(actionHandlerMock));
    }

    @Test
    public void shouldNotExecuteActionTypeThatIsNotAnActionOfTheThing() {
        Response response = resource.executeThingAction(THING_UID, RULE_ACTION_TYPE_UID, null, Map.of());

        assertEquals(Response.Status.NOT_FOUND.getStatusCode(), response.getStatus());
        verify(moduleHandlerFactoryMock, never()).getHandler(any(), anyString());
    }

    @Test
    public void shouldNotExecuteActionForThingWithoutThatAction() {
        Response response = resource.executeThingAction(OTHER_THING_UID, thingActionTypeUid, null, Map.of());

        assertEquals(Response.Status.NOT_FOUND.getStatusCode(), response.getStatus());
        verify(moduleHandlerFactoryMock, never()).getHandler(any(), anyString());
    }

    @Test
    public void shouldNotExecuteActionForInvalidThingUID() {
        Response response = resource.executeThingAction("x", RULE_ACTION_TYPE_UID, null, Map.of());

        assertEquals(Response.Status.NOT_FOUND.getStatusCode(), response.getStatus());
        verify(moduleHandlerFactoryMock, never()).getHandler(any(), anyString());
    }

    @Test
    public void shouldMatchActionUidWithSingleSegmentScope() {
        assertTrue(ACTION_UID_PATTERN.matcher("wled.savePreset").matches());
    }

    @Test
    public void shouldMatchActionUidWithMultiSegmentScope() {
        assertTrue(ACTION_UID_PATTERN.matcher("mqtt.awtrixlight.reboot").matches());
        assertTrue(ACTION_UID_PATTERN.matcher("mqtt.espmilighthub.reboot").matches());
    }

    @Test
    public void shouldMatchActionUidWithSignatureHash() {
        assertTrue(ACTION_UID_PATTERN.matcher("wled.savePreset%230123456789abcdef").matches());
        assertTrue(ACTION_UID_PATTERN.matcher("mqtt.awtrixlight.reboot%230123456789abcdef").matches());
    }

    @Test
    public void shouldMatchActionUidWithHyphenatedSegments() {
        assertTrue(ACTION_UID_PATTERN.matcher("scope-name.action-type").matches());
    }

    @Test
    public void shouldNotMatchActionUidWithoutSeparatorDot() {
        assertFalse(ACTION_UID_PATTERN.matcher("savePreset").matches());
    }

    @Test
    public void shouldNotMatchMalformedActionUid() {
        assertFalse(ACTION_UID_PATTERN.matcher("mqtt.awtrixlight.").matches());
        assertFalse(ACTION_UID_PATTERN.matcher(".savePreset").matches());
        assertFalse(ACTION_UID_PATTERN.matcher("").matches());
    }

    @ThingActionsScope(name = "test")
    private static class TestThingActions implements ThingActions {

        private @Nullable ThingHandler handler;

        @RuleAction(label = "ping")
        public void ping() {
        }

        @Override
        public void setThingHandler(ThingHandler handler) {
            this.handler = handler;
        }

        @Override
        public @Nullable ThingHandler getThingHandler() {
            return handler;
        }
    }
}
