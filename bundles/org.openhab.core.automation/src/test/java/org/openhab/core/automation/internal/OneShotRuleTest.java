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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.automation.ManagedRuleProvider;
import org.openhab.core.automation.Module;
import org.openhab.core.automation.ModuleHandlerCallback;
import org.openhab.core.automation.Rule;
import org.openhab.core.automation.RuleRegistry;
import org.openhab.core.automation.RuleStatus;
import org.openhab.core.automation.Trigger;
import org.openhab.core.automation.handler.ActionHandler;
import org.openhab.core.automation.handler.ConditionHandler;
import org.openhab.core.automation.handler.ModuleHandlerFactory;
import org.openhab.core.automation.handler.TriggerHandler;
import org.openhab.core.automation.internal.module.handler.InstantTriggerHandler;
import org.openhab.core.automation.internal.module.handler.SystemTriggerHandler;
import org.openhab.core.automation.type.ActionType;
import org.openhab.core.automation.type.ConditionType;
import org.openhab.core.automation.type.ModuleTypeRegistry;
import org.openhab.core.automation.type.TriggerType;
import org.openhab.core.automation.util.ModuleBuilder;
import org.openhab.core.automation.util.RuleBuilder;
import org.openhab.core.common.registry.RegistryChangeListener;
import org.openhab.core.config.core.ConfigDescriptionParameter;
import org.openhab.core.config.core.ConfigDescriptionParameterBuilder;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.scheduler.Scheduler;
import org.openhab.core.service.ReadyMarker;
import org.openhab.core.service.ReadyService;
import org.openhab.core.service.StartLevelService;
import org.openhab.core.test.java.JavaTest;
import org.openhab.core.test.storage.VolatileStorageService;

/**
 * Tests the handling of one-shot rules by the {@link RuleEngineImpl}.
 *
 * @author mueller-ma - Initial contribution
 */
@NonNullByDefault
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@Timeout(value = 60, unit = TimeUnit.SECONDS)
public class OneShotRuleTest extends JavaTest {

    private static final String RULE_UID = "rule";
    private static final String ACTION_TYPE = "test.Action";
    private static final String CONDITION_TYPE = "test.Condition";
    private static final String OTHER_TRIGGER_TYPE = "test.Trigger";

    private @Mock @NonNullByDefault({}) RuleRegistry ruleRegistry;
    private @Mock @NonNullByDefault({}) ManagedRuleProvider managedRuleProvider;
    private @Mock @NonNullByDefault({}) ModuleTypeRegistry moduleTypeRegistry;
    private @Mock @NonNullByDefault({}) ModuleHandlerFactory moduleHandlerFactory;
    private @Mock @NonNullByDefault({}) StartLevelService startLevelService;
    private @Mock @NonNullByDefault({}) ReadyService readyService;
    private @Mock @NonNullByDefault({}) Scheduler scheduler;
    private @Mock @NonNullByDefault({}) ActionHandler actionHandler;
    private @Mock @NonNullByDefault({}) ConditionHandler conditionHandler;
    private @Mock @NonNullByDefault({}) TriggerHandler otherTriggerHandler;

    private final VolatileStorageService storageService = new VolatileStorageService();
    private final Map<String, Rule> rules = new ConcurrentHashMap<>();
    private final Map<Module, InstantTriggerHandler> triggerHandlers = new ConcurrentHashMap<>();

    private @NonNullByDefault({}) RuleEngineImpl ruleEngine;
    private @NonNullByDefault({}) RegistryChangeListener<Rule> ruleListener;

    @BeforeEach
    public void setup() throws Exception {
        doReturn(new TriggerType(InstantTriggerHandler.MODULE_TYPE_ID, null, null)).when(moduleTypeRegistry)
                .get(InstantTriggerHandler.MODULE_TYPE_ID);
        doReturn(new TriggerType(OTHER_TRIGGER_TYPE, null, null)).when(moduleTypeRegistry).get(OTHER_TRIGGER_TYPE);
        doReturn(new TriggerType(SystemTriggerHandler.STARTLEVEL_MODULE_TYPE_ID, null, null)).when(moduleTypeRegistry)
                .get(SystemTriggerHandler.STARTLEVEL_MODULE_TYPE_ID);
        doReturn(new ActionType(ACTION_TYPE, null, null)).when(moduleTypeRegistry).get(ACTION_TYPE);
        doReturn(new ConditionType(CONDITION_TYPE, null, null)).when(moduleTypeRegistry).get(CONDITION_TYPE);

        when(moduleHandlerFactory.getTypes()).thenReturn(List.of(InstantTriggerHandler.MODULE_TYPE_ID,
                OTHER_TRIGGER_TYPE, SystemTriggerHandler.STARTLEVEL_MODULE_TYPE_ID, ACTION_TYPE, CONDITION_TYPE));
        when(moduleHandlerFactory.getHandler(any(), anyString())).thenAnswer(invocation -> {
            Module module = invocation.getArgument(0);
            return switch (module.getTypeUID()) {
                case ACTION_TYPE -> actionHandler;
                case CONDITION_TYPE -> conditionHandler;
                case OTHER_TRIGGER_TYPE, SystemTriggerHandler.STARTLEVEL_MODULE_TYPE_ID -> otherTriggerHandler;
                default ->
                    triggerHandlers.computeIfAbsent(module, m -> new InstantTriggerHandler((Trigger) m, scheduler));
            };
        });
        when(conditionHandler.isSatisfied(any())).thenReturn(true);

        when(ruleRegistry.getAll()).thenAnswer(i -> new ArrayList<>(rules.values()));
        when(ruleRegistry.stream()).thenAnswer(i -> new ArrayList<>(rules.values()).stream());
        when(ruleRegistry.remove(RULE_UID)).thenAnswer(i -> {
            Rule removed = rules.remove(RULE_UID);
            if (removed != null) {
                ruleListener.removed(removed);
            }
            return removed;
        });
        when(managedRuleProvider.get(RULE_UID)).thenAnswer(i -> rules.get(RULE_UID));

        createEngine();
    }

    private void createEngine() {
        clearInvocations(ruleRegistry);
        ruleEngine = new RuleEngineImpl(Map.of(), moduleTypeRegistry, ruleRegistry, storageService, readyService,
                startLevelService, managedRuleProvider);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<RegistryChangeListener<Rule>> listenerCaptor = ArgumentCaptor
                .forClass(RegistryChangeListener.class);
        verify(ruleRegistry).addRegistryChangeListener(listenerCaptor.capture());
        ruleListener = listenerCaptor.getValue();
        ruleEngine.addModuleHandlerFactory(moduleHandlerFactory);
    }

    @AfterEach
    public void tearDown() {
        ruleEngine.deactivate();
    }

    private void startEngine() {
        ruleEngine.onReadyMarkerAdded(new ReadyMarker("", ""));
        waitForAssert(() -> assertTrue(ruleEngine.isStarted()));
    }

    private static Trigger instantTrigger(String id, Instant instant) {
        return ModuleBuilder.createTrigger().withId(id).withTypeUID(InstantTriggerHandler.MODULE_TYPE_ID)
                .withConfiguration(new Configuration(Map.of(InstantTriggerHandler.CFG_DATE_TIME, instant.toString())))
                .build();
    }

    private static Rule rule(boolean oneShot, Trigger... triggers) {
        return RuleBuilder.create(RULE_UID).withTriggers(triggers)
                .withConditions(ModuleBuilder.createCondition().withId("condition").withTypeUID(CONDITION_TYPE).build())
                .withActions(ModuleBuilder.createAction().withId("action").withTypeUID(ACTION_TYPE).build())
                .withConfiguration(new Configuration(Map.of(Rule.ONE_SHOT, oneShot))).build();
    }

    private void addRule(Rule rule) {
        rules.put(rule.getUID(), rule);
        ruleListener.added(rule);
    }

    private void updateRule(Rule rule) {
        ruleListener.updated(Objects.requireNonNull(rules.put(rule.getUID(), rule)), rule);
    }

    private void addFutureRule(boolean oneShot) {
        addRule(rule(oneShot, instantTrigger("trigger", in(Duration.ofHours(1)))));
        assertEquals(RuleStatus.IDLE, ruleEngine.getStatus(RULE_UID));
    }

    private static Instant in(Duration duration) {
        return Instant.now().plus(duration);
    }

    private void fire() {
        triggerHandlers.values().iterator().next().run();
    }

    private void waitForRemoval() {
        waitForAssert(() -> {
            assertNull(rules.get(RULE_UID));
            assertNull(ruleEngine.getStatus(RULE_UID));
        });
        // The status is cleared before the callback and the handlers of the rule are unregistered
        assertDoesNotThrow(this::waitForPendingRemovals);
    }

    /**
     * Adds a one-shot rule and returns its triggered execution, so that a test can control when it runs.
     */
    private Runnable addRuleAndTrigger(Trigger trigger) {
        Trigger other = ModuleBuilder.createTrigger().withId("other").withTypeUID(OTHER_TRIGGER_TYPE).build();
        addRule(rule(true, trigger, other));
        ArgumentCaptor<ModuleHandlerCallback> callbackCaptor = ArgumentCaptor.forClass(ModuleHandlerCallback.class);
        verify(otherTriggerHandler).setCallback(callbackCaptor.capture());
        TriggerHandlerCallbackImpl callback = (TriggerHandlerCallbackImpl) callbackCaptor.getValue();
        return callback.new TriggerData(other, Map.of());
    }

    private void recreateRule(Rule recreated) {
        ruleListener.removed(Objects.requireNonNull(rules.remove(RULE_UID)));
        addRule(recreated);
    }

    /**
     * Waits until the single-threaded executor of the rule engine has processed all removals requested so far.
     */
    private void waitForPendingRemovals() throws Exception {
        ruleEngine.getScheduledExecutor().submit(() -> {
        }).get(10, TimeUnit.SECONDS);
    }

    private void assertNeitherExecutedNorConsumed(Rule rule) throws Exception {
        waitForPendingRemovals();
        verify(ruleRegistry, never()).remove(anyString());
        verify(actionHandler, never()).execute(any());
        assertSame(rule, rules.get(RULE_UID));
        assertFalse(ruleEngine.isOneShotConsumed(rule));
    }

    private void assertNotRemoved() throws Exception {
        ruleEngine.runAsync(RULE_UID, true, null).get(10, TimeUnit.SECONDS);
        waitForPendingRemovals();
        verify(ruleRegistry, after(500).never()).remove(anyString());
        assertNotNull(rules.get(RULE_UID));
    }

    @Test
    public void ruleIsRemovedAfterExecution() {
        startEngine();
        addFutureRule(true);

        fire();

        waitForRemoval();
        verify(actionHandler).execute(any());
    }

    @Test
    public void ruleWithoutFlagIsKept() throws Exception {
        startEngine();
        addFutureRule(false);

        fire();

        verify(actionHandler, timeout(10000)).execute(any());
        assertNotRemoved();
    }

    @Test
    public void unmanagedRuleIsKept() throws Exception {
        when(managedRuleProvider.get(RULE_UID)).thenReturn(null);
        startEngine();
        addFutureRule(true);

        fire();

        verify(actionHandler, timeout(10000)).execute(any());
        assertNotRemoved();
    }

    @Test
    public void ruleIsKeptAfterManualRun() throws Exception {
        startEngine();
        addFutureRule(true);

        ruleEngine.runNow(RULE_UID);

        verify(actionHandler).execute(any());
        assertNotRemoved();
    }

    @Test
    public void ruleIsRemovedIfConditionIsNotSatisfied() {
        when(conditionHandler.isSatisfied(any())).thenReturn(false);
        startEngine();
        addFutureRule(true);

        fire();

        waitForRemoval();
        verify(actionHandler, never()).execute(any());
    }

    @Test
    public void ruleIsRemovedIfActionFails() {
        when(actionHandler.execute(any())).thenThrow(new IllegalStateException("expected by test"));
        startEngine();
        addFutureRule(true);

        fire();

        waitForRemoval();
    }

    @Test
    public void runningActionIsNotInterruptedAndRuleIsExecutedOnlyOnce() throws Exception {
        CountDownLatch actionStarted = new CountDownLatch(1);
        CountDownLatch finishAction = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        when(actionHandler.execute(any())).thenAnswer(invocation -> {
            actionStarted.countDown();
            try {
                assertTrue(finishAction.await(30, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                interrupted.set(true);
            }
            return null;
        });
        startEngine();
        addFutureRule(true);

        fire();
        assertTrue(actionStarted.await(10, TimeUnit.SECONDS));
        fire();
        assertNotNull(rules.get(RULE_UID));
        finishAction.countDown();

        waitForRemoval();
        assertFalse(interrupted.get());
        verify(actionHandler).execute(any());
    }

    @Test
    public void recentlyMissedRuleIsExecutedOnStartup() {
        addRule(rule(true, instantTrigger("trigger", in(Duration.ofMinutes(-1)))));
        startEngine();

        waitForRemoval();
        verify(actionHandler).execute(any());
    }

    @Test
    public void ruleTriggeredBeforeEngineStartIsExecutedOnStartup() {
        addRule(rule(true, instantTrigger("trigger", in(Duration.ofSeconds(-1)))));
        fire();
        startEngine();

        waitForRemoval();
        verify(actionHandler).execute(any());
    }

    @Test
    public void longMissedRuleIsKeptWithoutExecution() throws Exception {
        Rule missed = rule(true, instantTrigger("trigger", in(Duration.ofHours(-1))));
        addRule(missed);
        startEngine();

        assertNotRemoved();
        // Only the manual run done by assertNotRemoved()
        verify(actionHandler).execute(any());
        assertFalse(ruleEngine.isOneShotConsumed(missed));
    }

    @Test
    public void longMissedRuleCanBeRescheduled() {
        addRule(rule(true, instantTrigger("trigger", in(Duration.ofHours(-1)))));
        startEngine();

        updateRule(rule(true, instantTrigger("trigger", in(Duration.ofSeconds(-1)))));

        waitForRemoval();
        verify(actionHandler).execute(any());
    }

    @Test
    public void missedRuleWithoutFlagIsNeitherExecutedNorRemoved() throws Exception {
        when(conditionHandler.isSatisfied(any())).thenReturn(false);
        addRule(rule(false, instantTrigger("trigger", in(Duration.ofMinutes(-1)))));
        startEngine();

        assertNotRemoved();
        verify(actionHandler, never()).execute(any());
    }

    @Test
    public void longMissedRuleCanBeTriggeredByOtherTrigger() {
        startEngine();
        Runnable execution = addRuleAndTrigger(instantTrigger("trigger", in(Duration.ofHours(-1))));

        execution.run();

        waitForRemoval();
        verify(actionHandler).execute(any());
    }

    @Test
    public void missedRuleIsHandledWhenItIsEnabled() throws Exception {
        startEngine();
        addFutureRule(true);
        ruleEngine.setEnabled(RULE_UID, false);
        Rule missed = rule(true, instantTrigger("trigger", in(Duration.ofMinutes(-1))));
        updateRule(missed);

        waitForPendingRemovals();
        verify(ruleRegistry, never()).remove(anyString());

        ruleEngine.setEnabled(RULE_UID, true);
        waitForRemoval();
        verify(actionHandler).execute(any());
    }

    @Test
    public void ruleReplacedDuringExecutionIsKept() throws Exception {
        CountDownLatch actionStarted = new CountDownLatch(1);
        CountDownLatch finishAction = blockAction(actionStarted);
        startEngine();
        CompletableFuture<Void> execution = CompletableFuture
                .runAsync(addRuleAndTrigger(instantTrigger("trigger", in(Duration.ofHours(1)))));
        assertTrue(actionStarted.await(10, TimeUnit.SECONDS));

        Rule replacement = rule(true, instantTrigger("trigger", in(Duration.ofHours(2))));
        updateRule(replacement);
        finishAction.countDown();
        execution.get(10, TimeUnit.SECONDS);

        assertNotRemoved();
        assertSame(replacement, rules.get(RULE_UID));
    }

    /**
     * Lets the action block until it is interrupted or the returned latch is counted down.
     */
    private CountDownLatch blockAction(CountDownLatch actionStarted) {
        CountDownLatch finishAction = new CountDownLatch(1);
        when(actionHandler.execute(any())).thenAnswer(invocation -> {
            actionStarted.countDown();
            try {
                finishAction.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                // expected if the rule is updated
            }
            return null;
        });
        return finishAction;
    }

    @Test
    public void ruleInterruptedByRestartIsNotExecutedAgain() throws Exception {
        CountDownLatch actionStarted = new CountDownLatch(1);
        CountDownLatch finishAction = blockAction(actionStarted);
        startEngine();
        addRule(rule(true, instantTrigger("trigger", in(Duration.ofSeconds(-1)))));
        assertTrue(actionStarted.await(10, TimeUnit.SECONDS));

        ruleEngine.deactivate();
        assertNotNull(rules.get(RULE_UID));
        createEngine();
        startEngine();

        waitForRemoval();
        finishAction.countDown();
        verify(actionHandler).execute(any());
    }

    @Test
    public void ruleUpdatedDuringExecutionWithSameTriggersIsNotExecutedAgain() throws Exception {
        CountDownLatch actionStarted = new CountDownLatch(1);
        blockAction(actionStarted);
        Trigger trigger = instantTrigger("trigger", in(Duration.ofSeconds(-1)));
        startEngine();
        addRule(rule(true, trigger));
        assertTrue(actionStarted.await(10, TimeUnit.SECONDS));

        Rule renamed = RuleBuilder.create(rule(true, trigger)).withName("renamed").build();
        updateRule(renamed);

        waitForRemoval();
        verify(actionHandler).execute(any());
    }

    @Test
    public void recreatedRuleIsExecutedAgain() throws Exception {
        startEngine();
        Rule rule = rule(true, instantTrigger("trigger", in(Duration.ofSeconds(-1))));
        addRule(rule);
        waitForRemoval();
        // The rule disappears before its removal has completed, which would also clean up the recreated rule
        waitForPendingRemovals();

        addRule(rule);
        waitForRemoval();

        verify(actionHandler, times(2)).execute(any());
    }

    @Test
    public void pendingRemovalIsSkippedAfterDeactivation() throws Exception {
        startEngine();
        Runnable execution = addRuleAndTrigger(instantTrigger("trigger", in(Duration.ofHours(1))));
        ScheduledExecutorService executor = ruleEngine.getScheduledExecutor();
        CountDownLatch deactivated = new CountDownLatch(1);
        executor.submit(() -> deactivated.await(30, TimeUnit.SECONDS));

        execution.run();
        ruleEngine.deactivate();
        deactivated.countDown();

        assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        verify(actionHandler).execute(any());
        verify(ruleRegistry, never()).remove(anyString());
    }

    @Test
    public void consumedRuleThatIsDisabledIsRemovedAfterRestart() throws Exception {
        startEngine();
        Runnable execution = addRuleAndTrigger(instantTrigger("trigger", in(Duration.ofHours(1))));
        ScheduledExecutorService executor = ruleEngine.getScheduledExecutor();
        CountDownLatch deactivated = new CountDownLatch(1);
        executor.submit(() -> deactivated.await(30, TimeUnit.SECONDS));
        execution.run();
        ruleEngine.setEnabled(RULE_UID, false);
        ruleEngine.deactivate();
        deactivated.countDown();
        assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        assertNotNull(rules.get(RULE_UID));

        createEngine();
        startEngine();

        waitForRemoval();
        verify(actionHandler).execute(any());
    }

    @Test
    public void disabledRuleThatWasNotTriggeredIsKeptAfterRestart() throws Exception {
        startEngine();
        addRule(rule(true, instantTrigger("trigger", in(Duration.ofHours(1)))));
        ruleEngine.setEnabled(RULE_UID, false);
        ruleEngine.deactivate();

        createEngine();
        startEngine();

        waitForPendingRemovals();
        verify(ruleRegistry, never()).remove(anyString());
        assertNotNull(rules.get(RULE_UID));
    }

    @Test
    public void triggersWithSimilarConfigurationAreDistinguished() {
        Rule triggered = rule(true, otherTrigger("a, state=b", "c"));
        Rule updated = rule(true, otherTrigger("a", "b, state=c"));
        when(ruleRegistry.remove(RULE_UID)).thenReturn(null);
        startEngine();
        addRule(triggered);

        ArgumentCaptor<ModuleHandlerCallback> callbackCaptor = ArgumentCaptor.forClass(ModuleHandlerCallback.class);
        verify(otherTriggerHandler).setCallback(callbackCaptor.capture());
        ((TriggerHandlerCallbackImpl) callbackCaptor.getValue()).triggered(triggered.getTriggers().getFirst(),
                Map.of());

        verify(actionHandler, timeout(10000)).execute(any());
        assertTrue(ruleEngine.isOneShotConsumed(triggered));
        assertFalse(ruleEngine.isOneShotConsumed(updated));
    }

    private static Trigger otherTrigger(String previousState, String state) {
        return ModuleBuilder.createTrigger().withId("trigger").withTypeUID(OTHER_TRIGGER_TYPE)
                .withConfiguration(new Configuration(Map.of("previousState", previousState, "state", state))).build();
    }

    @Test
    public void ruleRescheduledDuringRemovalIsKept() {
        Rule rescheduled = rule(true, instantTrigger("trigger", in(Duration.ofHours(2))));
        when(ruleRegistry.remove(RULE_UID)).thenReturn(rescheduled);
        startEngine();
        addFutureRule(true);

        fire();

        verify(ruleRegistry, timeout(10000)).add(rescheduled);
    }

    @Test
    public void ruleIsRemovedIfStoredVersionLacksDefaultValues() {
        doReturn(new TriggerType(InstantTriggerHandler.MODULE_TYPE_ID,
                List.of(ConfigDescriptionParameterBuilder.create("option", ConfigDescriptionParameter.Type.TEXT)
                        .withDefault("default").build()),
                null)).when(moduleTypeRegistry).get(InstantTriggerHandler.MODULE_TYPE_ID);
        Instant instant = in(Duration.ofSeconds(-1));
        Rule stored = rule(true, instantTrigger("trigger", instant));
        Rule active = rule(true, instantTrigger("trigger", instant));
        active.getTriggers().getFirst().getConfiguration().put("option", "default");
        when(managedRuleProvider.get(RULE_UID)).thenAnswer(i -> rules.containsKey(RULE_UID) ? stored : null);
        startEngine();

        addRule(active);

        waitForRemoval();
        verify(actionHandler).execute(any());
    }

    @Test
    public void ruleIsRemovedIfStoredVersionLacksDefaultOneShotFlag() {
        Trigger trigger = instantTrigger("trigger", in(Duration.ofSeconds(-1)));
        Rule active = RuleBuilder.create(rule(true, trigger))
                .withConfigurationDescriptions(List.of(ConfigDescriptionParameterBuilder
                        .create(Rule.ONE_SHOT, ConfigDescriptionParameter.Type.BOOLEAN).withDefault("true").build()))
                .build();
        Rule stored = RuleBuilder.create(active).withConfiguration(new Configuration()).build();
        when(managedRuleProvider.get(RULE_UID)).thenAnswer(i -> rules.containsKey(RULE_UID) ? stored : null);
        startEngine();

        addRule(active);

        waitForRemoval();
        verify(actionHandler).execute(any());
    }

    @Test
    public void ruleIsRemovedIfStoredVersionLacksReferencedDefaultValue() {
        String dateTime = in(Duration.ofSeconds(-1)).toString();
        Trigger trigger = ModuleBuilder.createTrigger().withId("trigger")
                .withTypeUID(InstantTriggerHandler.MODULE_TYPE_ID)
                .withConfiguration(new Configuration(Map.of(InstantTriggerHandler.CFG_DATE_TIME, "{{when}}"))).build();
        Rule stored = RuleBuilder.create(rule(true, trigger))
                .withConfigurationDescriptions(List.of(ConfigDescriptionParameterBuilder
                        .create("when", ConfigDescriptionParameter.Type.TEXT).withDefault(dateTime).build()))
                .build();
        Rule active = RuleBuilder.create(rule(true, instantTrigger("trigger", Instant.parse(dateTime))))
                .withConfigurationDescriptions(stored.getConfigurationDescriptions())
                .withConfiguration(new Configuration(Map.of(Rule.ONE_SHOT, true, "when", dateTime))).build();
        when(managedRuleProvider.get(RULE_UID)).thenAnswer(i -> rules.containsKey(RULE_UID) ? stored : null);
        startEngine();

        addRule(active);

        waitForRemoval();
        verify(actionHandler).execute(any());
    }

    @Test
    public void staleExecutionDoesNotConsumeRecreatedRule() throws Exception {
        Trigger trigger = instantTrigger("trigger", in(Duration.ofHours(1)));
        Rule recreated = rule(true, trigger);
        startEngine();
        Runnable execution = addRuleAndTrigger(trigger);

        // Replace the rule after the execution has obtained the old version, but before it consumes the rule
        AtomicBoolean replaced = new AtomicBoolean();
        when(managedRuleProvider.get(RULE_UID)).thenAnswer(invocation -> {
            if (replaced.compareAndSet(false, true)) {
                recreateRule(recreated);
            }
            return rules.get(RULE_UID);
        });
        execution.run();

        assertTrue(replaced.get());
        assertNeitherExecutedNorConsumed(recreated);
    }

    @Test
    public void triggerOfRemovedRuleDoesNotExecuteRecreatedRule() throws Exception {
        Trigger trigger = instantTrigger("trigger", in(Duration.ofHours(1)));
        Rule recreated = rule(true, trigger);
        startEngine();
        Runnable execution = addRuleAndTrigger(trigger);

        recreateRule(recreated);
        execution.run();

        assertNeitherExecutedNorConsumed(recreated);
    }

    @Test
    public void ruleRecreatedDuringExecutionIsKept() throws Exception {
        CountDownLatch actionStarted = new CountDownLatch(1);
        CountDownLatch finishAction = blockAction(actionStarted);
        Trigger trigger = instantTrigger("trigger", in(Duration.ofHours(1)));
        startEngine();
        CompletableFuture<Void> execution = CompletableFuture.runAsync(addRuleAndTrigger(trigger));
        assertTrue(actionStarted.await(10, TimeUnit.SECONDS));

        Rule recreated = rule(true, trigger);
        recreateRule(recreated);
        finishAction.countDown();
        execution.get(10, TimeUnit.SECONDS);

        waitForPendingRemovals();
        verify(ruleRegistry, never()).remove(anyString());
        assertSame(recreated, rules.get(RULE_UID));
    }

    @Test
    public void ruleWithStartLevelTriggerIsRemovedAfterStartup() {
        addRule(rule(true, ModuleBuilder.createTrigger().withId("startLevel")
                .withTypeUID(SystemTriggerHandler.STARTLEVEL_MODULE_TYPE_ID)
                .withConfiguration(
                        new Configuration(Map.of(SystemTriggerHandler.CFG_STARTLEVEL, BigDecimal.valueOf(40))))
                .build(), instantTrigger("trigger", in(Duration.ofMinutes(-1)))));
        startEngine();

        waitForRemoval();
        verify(actionHandler).execute(any());
    }

    @Test
    public void missedRuleThatIsRunningDuringStartupIsTriggeredAfterwards() throws Exception {
        CountDownLatch actionStarted = new CountDownLatch(1);
        CountDownLatch finishAction = blockAction(actionStarted);
        addRule(rule(true, instantTrigger("trigger", in(Duration.ofMinutes(-1)))));
        ruleEngine.runAsync(RULE_UID);
        assertTrue(actionStarted.await(10, TimeUnit.SECONDS));

        startEngine();
        finishAction.countDown();

        waitForRemoval();
        verify(actionHandler, times(2)).execute(any());
    }

    @Test
    public void failureOfOverdueRuleDoesNotPreventStartup() {
        addRule(rule(true, instantTrigger("trigger", in(Duration.ofMinutes(-1)))));
        doThrow(new IllegalStateException("expected by test")).when(managedRuleProvider).get(RULE_UID);

        startEngine();

        verify(readyService, timeout(10000)).markReady(any());
    }

    private static Rule scheduled(String uid, boolean oneShot, Trigger... triggers) {
        return RuleBuilder.create(uid).withTriggers(triggers).withTags("Schedule")
                .withConfiguration(new Configuration(Map.of(Rule.ONE_SHOT, oneShot))).build();
    }

    private long simulate() {
        ZonedDateTime from = ZonedDateTime.now();
        return ruleEngine.simulateRuleExecutions(from, from.plusDays(30)).count();
    }

    @Test
    public void simulationContainsOnlyFirstExecutionOfOneShotRule() {
        Trigger[] triggers = { instantTrigger("first", in(Duration.ofHours(1))),
                instantTrigger("second", in(Duration.ofHours(2))) };
        startEngine();

        addRule(scheduled(RULE_UID, false, triggers));
        assertEquals(2, simulate());

        Rule oneShot = scheduled(RULE_UID, true, triggers);
        updateRule(oneShot);
        assertEquals(1, simulate());
    }

    @Test
    public void simulationSkipsRuleWithFailingHandler() {
        doThrow(new NullPointerException("expected by test")).when(moduleHandlerFactory)
                .getHandler(argThat(module -> module != null && "failing".equals(module.getId())), anyString());
        startEngine();
        addRule(scheduled("invalid", false, instantTrigger("failing", in(Duration.ofHours(1)))));
        addRule(scheduled(RULE_UID, false, instantTrigger("trigger", in(Duration.ofHours(1)))));

        assertEquals(1, simulate());
    }

    @Test
    public void simulationSkipsInvalidRule() {
        Trigger invalid = ModuleBuilder.createTrigger().withId("invalid")
                .withTypeUID(InstantTriggerHandler.MODULE_TYPE_ID)
                .withConfiguration(new Configuration(Map.of(InstantTriggerHandler.CFG_DATE_TIME, "tomorrow"))).build();
        startEngine();
        addRule(scheduled("invalid", false, invalid));
        addRule(scheduled(RULE_UID, false, instantTrigger("trigger", in(Duration.ofHours(1)))));

        assertEquals(1, simulate());
    }
}
