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
package org.openhab.core.automation.internal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.automation.Rule;
import org.openhab.core.automation.RuleRegistry;
import org.openhab.core.automation.RuleStatus;
import org.openhab.core.automation.Trigger;
import org.openhab.core.automation.handler.ActionHandler;
import org.openhab.core.automation.handler.ModuleHandlerFactory;
import org.openhab.core.automation.handler.TriggerHandler;
import org.openhab.core.automation.handler.TriggerHandlerCallback;
import org.openhab.core.automation.type.ActionType;
import org.openhab.core.automation.type.ModuleTypeRegistry;
import org.openhab.core.automation.type.TriggerType;
import org.openhab.core.automation.util.ModuleBuilder;
import org.openhab.core.automation.util.RuleBuilder;
import org.openhab.core.common.registry.RegistryChangeListener;
import org.openhab.core.service.ReadyMarker;
import org.openhab.core.service.ReadyService;
import org.openhab.core.service.StartLevelService;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.openhab.core.test.java.JavaTest;

/**
 * Tests {@link RuleEngineImpl}.
 *
 * @author Holger Friedrich - Initial contribution
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@NonNullByDefault
public class RuleEngineImplTest extends JavaTest {

    private static final String RULE_UID = "rule";
    private static final String TRIGGER_TYPE = "triggerType";
    private static final String ACTION_TYPE = "actionType";
    private static final Map<String, Object> CONFIGURATION = Map.of("disabledRules.cleanupDelayMinutes", 0);

    private @Mock @NonNullByDefault({}) ModuleTypeRegistry moduleTypeRegistry;
    private @Mock @NonNullByDefault({}) RuleRegistry ruleRegistry;
    private @Mock @NonNullByDefault({}) StorageService storageService;
    private @Mock @NonNullByDefault({}) Storage<Object> disabledRulesStorage;
    private @Mock @NonNullByDefault({}) ReadyService readyService;
    private @Mock @NonNullByDefault({}) StartLevelService startLevelService;
    private @Mock @NonNullByDefault({}) ModuleHandlerFactory moduleHandlerFactory;
    private @Mock @NonNullByDefault({}) TriggerHandler triggerHandler;
    private @Mock @NonNullByDefault({}) ActionHandler actionHandler;

    private @Nullable RuleEngineImpl ruleEngine;

    @BeforeEach
    public void setUp() {
        when(storageService.getStorage(anyString(), any())).thenReturn(disabledRulesStorage);
        when(moduleTypeRegistry.get(TRIGGER_TYPE)).thenReturn(new TriggerType(TRIGGER_TYPE, List.of(), List.of()));
        when(moduleTypeRegistry.get(ACTION_TYPE)).thenReturn(new ActionType(ACTION_TYPE, List.of(), List.of()));
        when(moduleHandlerFactory.getTypes()).thenReturn(List.of(TRIGGER_TYPE, ACTION_TYPE));
        when(moduleHandlerFactory.getHandler(any(), anyString()))
                .thenAnswer(i -> i.getArgument(0) instanceof Trigger ? triggerHandler : actionHandler);
    }

    @AfterEach
    public void tearDown() {
        RuleEngineImpl ruleEngine = this.ruleEngine;
        if (ruleEngine != null) {
            ruleEngine.deactivate();
        }
    }

    @Test
    public void actionsAreExecutedIfRuleIsAddedTwiceAtTheSameTime() {
        when(ruleRegistry.getAll()).thenReturn(List.of());
        RuleEngineImpl ruleEngine = createRuleEngine();
        ruleEngine.addModuleHandlerFactory(moduleHandlerFactory);
        ruleEngine.onReadyMarkerAdded(new ReadyMarker("", ""));
        waitForAssert(() -> assertTrue(ruleEngine.isStarted()));

        Rule rule = createRule("name");
        // The storage is read while the rule is being added. Add the same rule again at that point.
        AtomicBoolean addAgain = new AtomicBoolean(true);
        when(disabledRulesStorage.get(RULE_UID)).thenAnswer(i -> {
            if (addAgain.getAndSet(false)) {
                getRuleRegistryListener().added(rule);
            }
            return null;
        });
        ruleEngine.addRule(rule);

        assertEquals(RuleStatus.IDLE, ruleEngine.getStatus(RULE_UID));
        ArgumentCaptor<TriggerHandlerCallback> callback = ArgumentCaptor.forClass(TriggerHandlerCallback.class);
        verify(triggerHandler, atLeastOnce()).setCallback(callback.capture());
        callback.getValue().triggered(rule.getTriggers().getFirst(), Map.of());
        verify(actionHandler, timeout(5000)).execute(any());
    }

    @Test
    public void newerRuleFromListenerIsKeptDuringActivation() {
        Rule oldRule = createRule("old");
        Rule newRule = createRule("new");
        when(ruleRegistry.get(RULE_UID)).thenReturn(newRule);
        // The registry returns a snapshot, and the rule is updated before the rule engine has processed it.
        when(ruleRegistry.getAll()).thenAnswer(i -> {
            getRuleRegistryListener().updated(oldRule, newRule);
            return List.of(oldRule);
        });

        assertSame(newRule, createRuleEngine().getRule(RULE_UID));
    }

    @Test
    public void updatedRuleReplacesExistingRule() {
        Rule oldRule = createRule("old");
        Rule newRule = createRule("new");
        when(ruleRegistry.getAll()).thenReturn(List.of(oldRule));
        when(ruleRegistry.get(RULE_UID)).thenReturn(oldRule);
        RuleEngineImpl ruleEngine = createRuleEngine();
        assertSame(oldRule, ruleEngine.getRule(RULE_UID));

        getRuleRegistryListener().updated(oldRule, newRule);

        assertSame(newRule, ruleEngine.getRule(RULE_UID));
    }

    @Test
    public void ruleRemovedDuringActivationIsNotAdded() {
        Rule rule = createRule("name");
        when(ruleRegistry.getAll()).thenReturn(List.of(rule));
        // The storage is read before the rule is managed. The registry does not contain the rule anymore at that point.
        when(disabledRulesStorage.get(RULE_UID)).thenAnswer(i -> {
            getRuleRegistryListener().removed(rule);
            return null;
        });

        assertNull(createRuleEngine().getRule(RULE_UID));
    }

    @Test
    public void ruleIsInitializedIfFactoryIsAddedDuringInitialization() {
        when(ruleRegistry.getAll()).thenReturn(List.of());
        RuleEngineImpl ruleEngine = createRuleEngine();
        ModuleHandlerFactory actionHandlerFactory = mock(ModuleHandlerFactory.class);
        when(actionHandlerFactory.getTypes()).thenReturn(List.of(ACTION_TYPE));
        when(actionHandlerFactory.getHandler(any(), anyString())).thenReturn(actionHandler);
        // The trigger handler is requested after the action handler was found to be missing.
        when(moduleHandlerFactory.getTypes()).thenReturn(List.of(TRIGGER_TYPE));
        AtomicBoolean addFactory = new AtomicBoolean(true);
        when(moduleHandlerFactory.getHandler(any(), anyString())).thenAnswer(i -> {
            if (addFactory.getAndSet(false)) {
                ruleEngine.addModuleHandlerFactory(actionHandlerFactory);
            }
            return triggerHandler;
        });
        ruleEngine.addModuleHandlerFactory(moduleHandlerFactory);

        ruleEngine.addRule(createRule("name"));

        waitForAssert(() -> assertEquals(RuleStatus.IDLE, ruleEngine.getStatus(RULE_UID)));
        // the first attempt failed because of the missing action handler
        verify(moduleHandlerFactory, times(2)).getHandler(any(), anyString());
    }

    private RuleEngineImpl createRuleEngine() {
        RuleEngineImpl ruleEngine = new RuleEngineImpl(CONFIGURATION, moduleTypeRegistry, ruleRegistry, storageService,
                readyService, startLevelService);
        this.ruleEngine = ruleEngine;
        return ruleEngine;
    }

    @SuppressWarnings("unchecked")
    private RegistryChangeListener<Rule> getRuleRegistryListener() {
        ArgumentCaptor<RegistryChangeListener<Rule>> listener = ArgumentCaptor.forClass(RegistryChangeListener.class);
        verify(ruleRegistry).addRegistryChangeListener(listener.capture());
        return listener.getValue();
    }

    private static Rule createRule(String name) {
        return RuleBuilder.create(RULE_UID).withName(name)
                .withTriggers(ModuleBuilder.createTrigger().withId("trigger").withTypeUID(TRIGGER_TYPE).build())
                .withActions(ModuleBuilder.createAction().withId("action").withTypeUID(ACTION_TYPE).build()).build();
    }
}
