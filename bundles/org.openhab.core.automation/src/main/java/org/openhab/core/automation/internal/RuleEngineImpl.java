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

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.automation.Action;
import org.openhab.core.automation.Condition;
import org.openhab.core.automation.ManagedRuleProvider;
import org.openhab.core.automation.Module;
import org.openhab.core.automation.ModuleHandlerCallback;
import org.openhab.core.automation.Rule;
import org.openhab.core.automation.Rule.TemplateState;
import org.openhab.core.automation.RuleExecution;
import org.openhab.core.automation.RuleManager;
import org.openhab.core.automation.RuleRegistry;
import org.openhab.core.automation.RuleStatus;
import org.openhab.core.automation.RuleStatusDetail;
import org.openhab.core.automation.RuleStatusInfo;
import org.openhab.core.automation.Trigger;
import org.openhab.core.automation.events.RuleStatusInfoEvent;
import org.openhab.core.automation.handler.ActionHandler;
import org.openhab.core.automation.handler.ConditionHandler;
import org.openhab.core.automation.handler.ModuleHandler;
import org.openhab.core.automation.handler.ModuleHandlerFactory;
import org.openhab.core.automation.handler.TriggerHandler;
import org.openhab.core.automation.handler.TriggerHandlerCallback;
import org.openhab.core.automation.internal.TriggerHandlerCallbackImpl.TriggerData;
import org.openhab.core.automation.internal.composite.CompositeModuleHandlerFactory;
import org.openhab.core.automation.internal.module.handler.InstantTriggerHandler;
import org.openhab.core.automation.internal.module.handler.SystemTriggerHandler;
import org.openhab.core.automation.internal.ruleengine.WrappedAction;
import org.openhab.core.automation.internal.ruleengine.WrappedCondition;
import org.openhab.core.automation.internal.ruleengine.WrappedModule;
import org.openhab.core.automation.internal.ruleengine.WrappedRule;
import org.openhab.core.automation.internal.ruleengine.WrappedTrigger;
import org.openhab.core.automation.type.ActionType;
import org.openhab.core.automation.type.CompositeActionType;
import org.openhab.core.automation.type.CompositeConditionType;
import org.openhab.core.automation.type.CompositeTriggerType;
import org.openhab.core.automation.type.ConditionType;
import org.openhab.core.automation.type.Input;
import org.openhab.core.automation.type.ModuleType;
import org.openhab.core.automation.type.ModuleTypeRegistry;
import org.openhab.core.automation.type.Output;
import org.openhab.core.automation.type.TriggerType;
import org.openhab.core.automation.util.ConfigurationNormalizer;
import org.openhab.core.automation.util.ModuleBuilder;
import org.openhab.core.automation.util.ReferenceResolver;
import org.openhab.core.common.NamedThreadFactory;
import org.openhab.core.common.registry.RegistryChangeListener;
import org.openhab.core.config.core.ConfigParser;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.events.Event;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.events.system.SystemEventFactory;
import org.openhab.core.service.ReadyMarker;
import org.openhab.core.service.ReadyMarkerFilter;
import org.openhab.core.service.ReadyService;
import org.openhab.core.service.ReadyService.ReadyTracker;
import org.openhab.core.service.StartLevelService;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;

/**
 * This class is responsible to initialize and execute {@link Rule}s, when the {@link Rule}s are added in rule
 * engine. Each {@link Rule} has associated {@link RuleStatusInfo} object which shows its {@link RuleStatus} and
 * {@link RuleStatusDetail}. The states are self excluded and they are:
 * <LI><b>disabled</b> - the rule is temporary not available. This status is set by the user.
 * <LI><b>uninitialized</b> - the rule is enabled, but it is still not working, because some of the module handlers are
 * not available or its module types or template are not resolved. The initialization problem is described by the status
 * details.
 * <LI><b>idle</b> - the rule is enabled and initialized and it is waiting for triggering events.
 * <LI><b>running</b> - the rule is enabled and initialized and it is executing at the moment. When the execution is
 * finished, it goes to the <b>idle</b> state.
 *
 * @author Yordan Mihaylov - Initial contribution
 * @author Kai Kreuzer - refactored (managed) provider, registry implementation and customized modules
 * @author Benedikt Niehues - change behavior for unregistering ModuleHandler
 * @author Markus Rathgeb - use a managed rule
 * @author Ana Dimova - new reference syntax: list[index], map["key"], bean.field
 * @author Florian Hotze - add support for script condition/action compilation
 * @author Robert Delbrück - add support for rule execution duration
 * @author mueller-ma - add support for one-shot rules
 */
@Component(immediate = true, service = { RuleManager.class }, configurationPid = RuleEngineImpl.SERVICE_PID)
@NonNullByDefault
public class RuleEngineImpl implements RuleManager, RegistryChangeListener<ModuleType>, ReadyTracker {

    /**
     * Constant defining separator between module id and output name.
     */
    public static final char OUTPUT_SEPARATOR = '.';

    private static final String DISABLED_RULE_STORAGE = "automation_rules_disabled";
    private static final String CONSUMED_ONE_SHOT_STORAGE = "automation_rules_oneshot_consumed";

    private static final Gson GSON = new Gson();

    private static final int RULE_INIT_DELAY = 500;

    private static final ReadyMarker MARKER = new ReadyMarker("ruleengine", "start");

    static final String SERVICE_PID = "org.openhab.ruleengine";
    private static final String DISABLED_RULES_CLEANUP_DELAY_PROP = "disabledRules.cleanupDelayMinutes";

    // Delay (in minutes) after reaching startlevel rules to run cleanup. 0 = disabled.
    private volatile long disabledRulesCleanupDelayMinutes = 30L;

    private final AtomicReference<@Nullable DisabledRulesCleaner> disabledRulesCleaner = new AtomicReference<>();

    private final Map<String, WrappedRule> managedRules = new ConcurrentHashMap<>();

    /**
     * {@link Map} holding all created {@link TriggerHandlerCallback} instances, corresponding to each {@link Rule}.
     * There is only one {@link TriggerHandlerCallback} instance per {@link Rule}. The relation is
     * {@link Rule}'s UID to {@link TriggerHandlerCallback} instance.
     */
    private final Map<String, TriggerHandlerCallbackImpl> thCallbacks = new HashMap<>();

    /**
     * {@link Map} holding all {@link ModuleType} UIDs that are available in some rule's module definition. The relation
     * is {@link ModuleType}'s UID to {@link Set} of {@link Rule} UIDs.
     */
    private final Map<String, Set<String>> mapModuleTypeToRules = new HashMap<>();

    /**
     * {@link Map} holding all available {@link ModuleHandlerFactory}s linked with {@link ModuleType}s that they
     * supporting. The relation is {@link ModuleType}'s UID to {@link ModuleHandlerFactory} instance.
     */
    private final Map<String, ModuleHandlerFactory> moduleHandlerFactories = new HashMap<>(20);

    /**
     * {@link Set} holding all available {@link ModuleHandlerFactory}s.
     */
    private final Set<ModuleHandlerFactory> allModuleHandlerFactories = new CopyOnWriteArraySet<>();

    /**
     * The storage for the disable information
     */
    private final Storage<Boolean> disabledRulesStorage;

    /**
     * Holds the one-shot rules that have been triggered, but not removed yet. The relation is {@link Rule}'s UID to a
     * description of its triggers.
     */
    private final Storage<String> consumedOneShotStorage;
    private final StartLevelService startLevelService;

    /**
     * Locker which does not permit rule initialization when the rule engine is stopping.
     */
    private boolean isDisposed = false;

    /**
     * flag to check whether we have reached a start level where we want to start rule execution
     */
    private volatile boolean started = false;

    protected final Logger logger = LoggerFactory.getLogger(RuleEngineImpl.class);

    /**
     * Maximum delay with which a one-shot rule is still executed, if its point in time has been missed, e.g. because of
     * a restart.
     */
    private static final Duration ONE_SHOT_GRACE_PERIOD = Duration.ofMinutes(5);

    private final RuleRegistry ruleRegistry;
    private final ManagedRuleProvider managedRuleProvider;
    private final ReadyService readyService;

    /**
     * {@link Map} holding all Rule context maps. Rule context maps contain dynamic parameters used by the
     * {@link Rule}'s {@link ModuleImpl}s to communicate with each other during the {@link Rule}'s execution.
     * The context map of a {@link Rule} is cleaned when the execution is completed. The relation is
     * {@link Rule}'s UID to Rule context map.
     */
    private final Map<String, Map<String, @Nullable Object>> contextMap = new ConcurrentHashMap<>();

    /**
     * This field holds reference to {@link ModuleTypeRegistry}. The {@link RuleEngineImpl} needs it to auto-map
     * connection between rule's modules and to determine module handlers.
     */
    private final ModuleTypeRegistry mtRegistry;

    /**
     * Provides all composite {@link ModuleHandler}s.
     */
    private final CompositeModuleHandlerFactory compositeFactory;

    /**
     * {@link Map} holding all scheduled {@link Rule} re-initialization tasks. The relation is {@link Rule}'s
     * UID to re-initialization task as a {@link Future} instance.
     */
    private final Map<String, Future<?>> scheduleTasks = new HashMap<>(31);

    /**
     * Performs the {@link Rule} re-initialization tasks.
     */
    private @Nullable ScheduledExecutorService executor;

    /**
     * This field holds {@link RegistryChangeListener} that listen for changes in the rule registry.
     * We cannot implement the interface ourselves as we are already a RegistryChangeListener for module types.
     */
    private final RegistryChangeListener<Rule> listener;

    /**
     * Posts an event through the event bus in an asynchronous way. {@link RuleEngineImpl} use it for posting the
     * {@link RuleStatusInfoEvent}.
     */
    private @Nullable EventPublisher eventPublisher;

    private static final String SOURCE = RuleEngineImpl.class.getSimpleName();

    private final ModuleHandlerCallback moduleHandlerCallback = new ModuleHandlerCallback() {

        @Override
        public @Nullable Boolean isEnabled(String ruleUID) {
            return RuleEngineImpl.this.isEnabled(ruleUID);
        }

        @Override
        public void setEnabled(String uid, boolean isEnabled) {
            RuleEngineImpl.this.setEnabled(uid, isEnabled);
        }

        @Override
        public @Nullable RuleStatusInfo getStatusInfo(String ruleUID) {
            return RuleEngineImpl.this.getStatusInfo(ruleUID);
        }

        @Override
        public @Nullable RuleStatus getStatus(String ruleUID) {
            return RuleEngineImpl.this.getStatus(ruleUID);
        }

        @Override
        public void runNow(String uid) {
            RuleEngineImpl.this.runNow(uid);
        }

        @Override
        public void runNow(String uid, boolean considerConditions, @Nullable Map<String, @Nullable Object> context) {
            RuleEngineImpl.this.runNow(uid, considerConditions, context);
        }

        @Override
        public Future<Map<String, @Nullable Object>> runAsync(String ruleUID) {
            return RuleEngineImpl.this.runAsync(ruleUID);
        }

        @Override
        public Future<Map<String, @Nullable Object>> runAsync(String ruleUID, boolean considerConditions,
                @Nullable Map<String, @Nullable Object> context) {
            return RuleEngineImpl.this.runAsync(ruleUID, considerConditions, context);
        }
    };

    /**
     * Constructor of {@link RuleEngineImpl}.
     */
    @Activate
    public RuleEngineImpl(final Map<String, Object> configuration,
            final @Reference ModuleTypeRegistry moduleTypeRegistry, final @Reference RuleRegistry ruleRegistry,
            final @Reference StorageService storageService, final @Reference ReadyService readyService,
            final @Reference StartLevelService startLevelService,
            final @Reference ManagedRuleProvider managedRuleProvider) {
        this.disabledRulesStorage = storageService.getStorage(DISABLED_RULE_STORAGE, this.getClass().getClassLoader());
        this.consumedOneShotStorage = storageService.getStorage(CONSUMED_ONE_SHOT_STORAGE,
                this.getClass().getClassLoader());

        mtRegistry = moduleTypeRegistry;
        mtRegistry.addRegistryChangeListener(this);

        compositeFactory = new CompositeModuleHandlerFactory(mtRegistry, this);

        this.ruleRegistry = ruleRegistry;
        this.readyService = readyService;
        this.startLevelService = startLevelService;
        this.managedRuleProvider = managedRuleProvider;

        listener = new RegistryChangeListener<>() {
            @Override
            public void added(Rule rule) {
                RuleEngineImpl.this.addRule(rule);
            }

            @Override
            public void removed(Rule rule) {
                RuleEngineImpl.this.removeRule(rule.getUID());
                // Rules are also reported as removed if only their provider disappears
                if (consumedOneShotStorage.containsKey(rule.getUID())
                        && managedRuleProvider.get(rule.getUID()) == null) {
                    consumedOneShotStorage.remove(rule.getUID());
                }
            }

            @Override
            public void updated(Rule oldRule, Rule rule) {
                RuleEngineImpl.this.removeRule(oldRule.getUID());
                added(rule);
            }
        };
        ruleRegistry.addRegistryChangeListener(listener);
        for (Rule rule : ruleRegistry.getAll()) {
            addRule(rule);
        }

        updateDisabledRulesCleanupDelay(configuration);

        readyService.registerTracker(this, new ReadyMarkerFilter().withType(StartLevelService.STARTLEVEL_MARKER_TYPE)
                .withIdentifier(Integer.toString(StartLevelService.STARTLEVEL_RULES)));
    }

    private DisabledRulesCleaner getOrCreateDisabledRulesCleaner() {
        for (;;) {
            DisabledRulesCleaner cur = disabledRulesCleaner.get();
            if (cur != null) {
                return cur;
            }
            DisabledRulesCleaner created = new DisabledRulesCleaner(this.ruleRegistry, this.disabledRulesStorage,
                    this::getScheduledExecutor);
            // when the cleaner naturally finishes, clear the reference so it can be GC'ed
            created.setOnFinished(() -> disabledRulesCleaner.compareAndSet(created, null));
            if (disabledRulesCleaner.compareAndSet(null, created)) {
                return created;
            }
            // CAS failed; another thread installed a cleaner — retry
        }
    }

    /**
     * The method cleans used resources by rule engine when it is deactivated.
     */
    @Deactivate
    protected void deactivate() {
        synchronized (this) {
            if (isDisposed) {
                return;
            }
            isDisposed = true;
        }

        compositeFactory.deactivate();

        DisabledRulesCleaner prev = disabledRulesCleaner.getAndSet(null);
        if (prev != null) {
            prev.stop();
        }

        for (Future<?> f : scheduleTasks.values()) {
            f.cancel(true);
        }
        if (scheduleTasks.isEmpty() && executor != null) {
            executor.shutdown();
            executor = null;
        }
        scheduleTasks.clear();
        contextMap.clear();

        mtRegistry.removeRegistryChangeListener(this);

        ruleRegistry.removeRegistryChangeListener(listener);
    }

    @Override
    public void added(ModuleType moduleType) {
        String moduleTypeName = moduleType.getUID();
        for (ModuleHandlerFactory moduleHandlerFactory : allModuleHandlerFactories) {
            Collection<String> moduleTypes = moduleHandlerFactory.getTypes();
            if (moduleTypes.contains(moduleTypeName)) {
                synchronized (this) {
                    this.moduleHandlerFactories.put(moduleTypeName, moduleHandlerFactory);
                }
                break;
            }
        }
        Set<String> rules = null;
        synchronized (this) {
            Set<String> rulesPerModule = mapModuleTypeToRules.get(moduleTypeName);
            if (rulesPerModule != null) {
                rules = new HashSet<>(rulesPerModule);
            }
        }
        if (rules != null) {
            for (String rUID : rules) {
                RuleStatus ruleStatus = getRuleStatus(rUID);
                if (ruleStatus == RuleStatus.UNINITIALIZED) {
                    scheduleRuleInitialization(rUID);
                }
            }
        }
    }

    @Override
    public void removed(ModuleType moduleType) {
        // removing module types does not effect the rule
    }

    @Override
    public void updated(ModuleType oldElement, ModuleType moduleType) {
        if (moduleType.equals(oldElement)) {
            return;
        }
        String moduleTypeName = moduleType.getUID();
        Set<String> rules = null;
        synchronized (this) {
            Set<String> rulesPerModule = mapModuleTypeToRules.get(moduleTypeName);
            if (rulesPerModule != null) {
                rules = new HashSet<>(rulesPerModule);
            }
        }
        if (rules != null) {
            for (String rUID : rules) {
                final RuleStatus ruleStatus = getRuleStatus(rUID);
                if (ruleStatus == null) {
                    continue;
                }
                if (RuleStatus.IDLE.equals(ruleStatus) || RuleStatus.RUNNING.equals(ruleStatus)) {
                    unregister(getManagedRule(rUID), RuleStatusDetail.HANDLER_MISSING_ERROR,
                            "Update Module Type " + moduleType.getUID());
                    setStatus(rUID, new RuleStatusInfo(RuleStatus.INITIALIZING));
                }
            }
        }
    }

    /**
     * Bind the {@link ModuleHandlerFactory} service - called from DS.
     *
     * @param moduleHandlerFactory a {@link ModuleHandlerFactory} service.
     */
    @Reference(cardinality = ReferenceCardinality.MULTIPLE, policy = ReferencePolicy.DYNAMIC)
    protected void addModuleHandlerFactory(ModuleHandlerFactory moduleHandlerFactory) {
        logger.debug("ModuleHandlerFactory added {}", moduleHandlerFactory.getClass().getSimpleName());
        allModuleHandlerFactories.add(moduleHandlerFactory);
        Collection<String> moduleTypes = moduleHandlerFactory.getTypes();
        Set<String> notInitializedRules = null;
        for (String moduleTypeName : moduleTypes) {
            Set<String> rules = null;
            synchronized (this) {
                moduleHandlerFactories.put(moduleTypeName, moduleHandlerFactory);
                Set<String> rulesPerModule = mapModuleTypeToRules.get(moduleTypeName);
                if (rulesPerModule != null) {
                    rules = new HashSet<>(rulesPerModule);
                }
            }
            if (rules != null) {
                for (String rUID : rules) {
                    RuleStatus ruleStatus = getRuleStatus(rUID);
                    if (ruleStatus == RuleStatus.UNINITIALIZED) {
                        notInitializedRules = notInitializedRules != null ? notInitializedRules : new HashSet<>(20);
                        notInitializedRules.add(rUID);
                    }
                }
            }
        }
        if (notInitializedRules != null) {
            for (final String rUID : notInitializedRules) {
                scheduleRuleInitialization(rUID);
            }
        }
    }

    /**
     * Unbind the {@link ModuleHandlerFactory} service - called from DS.
     *
     * @param moduleHandlerFactory a {@link ModuleHandlerFactory} service.
     */
    protected void removeModuleHandlerFactory(ModuleHandlerFactory moduleHandlerFactory) {
        allModuleHandlerFactories.remove(moduleHandlerFactory);
        Collection<String> moduleTypes = moduleHandlerFactory.getTypes();
        removeMissingModuleTypes(moduleTypes);
        for (String moduleTypeName : moduleTypes) {
            moduleHandlerFactories.remove(moduleTypeName);
        }
    }

    /**
     * This method add a new rule into rule engine. Scope identity of the Rule is the identity of the caller.
     *
     * @param newRule a rule which has to be added.
     */
    protected void addRule(Rule newRule) {
        synchronized (this) {
            if (isDisposed) {
                throw new IllegalStateException("RuleEngineImpl is disposed!");
            }
        }
        final String rUID = newRule.getUID();
        final WrappedRule rule = new WrappedRule(newRule);
        managedRules.put(rUID, rule);
        // Inform cleaner that the rule is present again (clears missing timestamp)
        DisabledRulesCleaner c = disabledRulesCleaner.get();
        if (c != null) {
            c.onRuleAdded(rUID);
        }
        RuleStatusInfo initStatusInfo = disabledRulesStorage.get(rUID) == null
                ? new RuleStatusInfo(RuleStatus.INITIALIZING)
                : new RuleStatusInfo(RuleStatus.UNINITIALIZED, RuleStatusDetail.DISABLED);
        rule.setStatusInfo(initStatusInfo);

        if (!hasOneShotFlag(newRule)) {
            clearOneShotConsumed(rUID);
        } else if (!isOneShot(newRule)) {
            logger.warn("Ignoring '{}' of rule '{}', because only managed rules can be removed automatically",
                    Rule.ONE_SHOT, rUID);
        }

        WrappedRule oldRule = getManagedRule(rUID);
        if (oldRule != null) {
            unregister(oldRule);
        }

        if (Boolean.TRUE.equals(isEnabled(rUID))) {
            setRule(rule);
        }
    }

    /**
     * This method tries to initialize the rule. It uses available {@link ModuleHandlerFactory}s to create
     * {@link ModuleHandler}s for all {@link ModuleImpl}s of the {@link Rule} and to link them. When all the modules
     * have associated module handlers then the {@link Rule} is initialized and it is ready to working. It goes into
     * idle state. Otherwise the Rule stays into not initialized and continue to wait missing handlers, module types
     * or templates.
     *
     * @param rule the rule which tried to be initialized.
     */
    private void setRule(WrappedRule rule) {
        if (isDisposed) {
            return;
        }
        String rUID = rule.getUID();
        setStatus(rUID, new RuleStatusInfo(RuleStatus.INITIALIZING));
        try {
            for (final WrappedAction action : rule.getActions()) {
                updateMapModuleTypeToRule(rUID, action.unwrap().getTypeUID());
                action.setConnections(ConnectionValidator.getConnections(action.getInputs()));
            }
            for (final WrappedCondition condition : rule.getConditions()) {
                updateMapModuleTypeToRule(rUID, condition.unwrap().getTypeUID());
                condition.setConnections(ConnectionValidator.getConnections(condition.getInputs()));
            }
            for (final WrappedTrigger trigger : rule.getTriggers()) {
                updateMapModuleTypeToRule(rUID, trigger.unwrap().getTypeUID());
            }
            validateModuleIDs(rule);
            autoMapConnections(rule);
            ConnectionValidator.validateConnections(mtRegistry, rule.unwrap());
        } catch (IllegalArgumentException e) {
            // change status to UNINITIALIZED
            setStatus(rUID, new RuleStatusInfo(RuleStatus.UNINITIALIZED, RuleStatusDetail.INVALID_RULE,
                    "Validation of rule " + rUID + " has failed! " + e.getLocalizedMessage()));
            return;
        }
        final boolean activated = activateRule(rule);
        if (activated) {
            Future<?> f = scheduleTasks.remove(rUID);
            if ((f != null) && !f.isDone()) {
                f.cancel(true);
            }
        }
    }

    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setEventPublisher(EventPublisher eventPublisher) {
        this.eventPublisher = eventPublisher;
    }

    protected void unsetEventPublisher(EventPublisher eventPublisher) {
        this.eventPublisher = null;
    }

    /**
     * This method can be used in order to post events through the openHAB events bus. A common
     * use case is to notify event subscribers about the {@link Rule}'s status change.
     *
     * @param ruleUID the UID of the {@link Rule}, whose status is changed.
     * @param statusInfo the new {@link Rule}s status.
     */
    protected void postRuleStatusInfoEvent(String ruleUID, RuleStatusInfo statusInfo) {
        if (eventPublisher != null) {
            EventPublisher ep = eventPublisher;
            Event event = RuleEventFactory.createRuleStatusInfoEvent(statusInfo, ruleUID, SOURCE);
            try {
                ep.post(event);
            } catch (Exception ex) {
                logger.error("Could not post event of type '{}'.", event.getType(), ex);
            }
        }
    }

    /**
     * This method links modules to corresponding module handlers.
     *
     * @param rUID id of rule containing these modules
     * @param modules list of modules
     * @return null when all modules are connected or list of RuleErrors for missing handlers.
     */
    private <T extends WrappedModule<?, ?>> @Nullable String setModuleHandlers(String rUID, List<T> modules) {
        StringBuilder sb = null;
        for (T mm : modules) {
            final Module m = mm.unwrap();
            try {
                ModuleHandler moduleHandler = getModuleHandler(m, rUID);
                if (moduleHandler != null) {
                    if (mm instanceof WrappedAction action) {
                        action.setModuleHandler((ActionHandler) moduleHandler);
                    } else if (mm instanceof WrappedCondition condition) {
                        condition.setModuleHandler((ConditionHandler) moduleHandler);
                    } else if (mm instanceof WrappedTrigger trigger) {
                        trigger.setModuleHandler((TriggerHandler) moduleHandler);
                    }
                } else {
                    if (sb == null) {
                        sb = new StringBuilder();
                    }
                    String message = "Missing handler '" + m.getTypeUID() + "' for module '" + m.getId() + "'";
                    sb.append(message).append("\n");
                    logger.trace(message);
                }
            } catch (Throwable t) {
                if (sb == null) {
                    sb = new StringBuilder();
                }
                String message = "Getting handler '" + m.getTypeUID() + "' for module '" + m.getId() + "' failed: "
                        + t.getMessage();
                sb.append(message).append("\n");
                logger.trace(message);
            }
        }
        return sb != null ? sb.toString() : null;
    }

    /**
     * Gets {@link TriggerHandlerCallback} for passed {@link Rule}. If it does not exists, a callback object is
     * created.
     *
     * @param ruleUID rule object for which the callback is looking for.
     * @return a {@link TriggerHandlerCallback} corresponding to the passed {@link Rule} object.
     */
    private synchronized TriggerHandlerCallbackImpl getTriggerHandlerCallback(String ruleUID) {
        TriggerHandlerCallbackImpl result = thCallbacks.get(ruleUID);
        if (result == null) {
            result = new TriggerHandlerCallbackImpl(this, ruleUID);
            thCallbacks.put(ruleUID, result);
        }
        return result;
    }

    /**
     * Unlink module handlers from their modules. The method is called when the rule containing these modules goes into
     * {@link RuleStatus#UNINITIALIZED} state.
     *
     * @param modules list of modules which should be disconnected.
     */
    private <T extends WrappedModule<?, ?>> void removeModuleHandlers(List<T> modules, String ruleUID) {
        for (T mm : modules) {
            final Module m = mm.unwrap();
            ModuleHandler handler = mm.getModuleHandler();

            if (handler != null) {
                ModuleHandlerFactory factory = getModuleHandlerFactory(m.getTypeUID());
                if (factory != null) {
                    factory.ungetHandler(m, ruleUID, handler);
                }
                mm.setModuleHandler(null);
            }
        }
    }

    /**
     * This method register the Rule to start working. This is the final step of initialization process where
     * triggers received {@link TriggerHandlerCallback}s object and starts to notify the rule engine when they are
     * triggered. After activating all triggers the rule goes into IDLE state.
     *
     * @param rule an initialized rule which has to starts tracking the triggers.
     */
    private void register(WrappedRule rule) {
        final String ruleUID = rule.getUID();

        TriggerHandlerCallback thCallback = getTriggerHandlerCallback(ruleUID);
        rule.getTriggers().forEach(trigger -> {
            TriggerHandler triggerHandler = trigger.getModuleHandler();
            if (triggerHandler != null) {
                triggerHandler.setCallback(thCallback);
            }
        });
        rule.getConditions().forEach(condition -> {
            ConditionHandler conditionHandler = condition.getModuleHandler();
            if (conditionHandler != null) {
                conditionHandler.setCallback(moduleHandlerCallback);
            }
        });
        rule.getActions().forEach(action -> {
            ActionHandler actionHandler = action.getModuleHandler();
            if (actionHandler != null) {
                actionHandler.setCallback(moduleHandlerCallback);
            }
        });
    }

    /**
     * This method unregister a {@link Rule} and it stops working. It is called when some
     * {@link ModuleHandlerFactory} is disposed or some {@link ModuleType} is updated. The {@link Rule} is
     * available but its state should become {@link RuleStatus#UNINITIALIZED}.
     *
     * @param r rule that should be unregistered.
     * @param detail provides the {@link RuleStatusDetail}, corresponding to the new <b>uninitialized</b> status, should
     *            be {@code null} if the status will be skipped.
     * @param msg provides the {@link RuleStatusInfo} description, corresponding to the new <b>uninitialized</b>
     *            status, should be {@code null} if the status will be skipped.
     */
    private void unregister(@Nullable WrappedRule r, RuleStatusDetail detail, @Nullable String msg) {
        if (r != null) {
            unregister(r);
            setStatus(r.getUID(), new RuleStatusInfo(RuleStatus.UNINITIALIZED, detail, msg));
        }
    }

    /**
     * This method unregister a {@link Rule} and it stops working. It is called when the {@link Rule} is
     * removed, updated or disabled. Also it is called when some {@link ModuleHandlerFactory} is disposed or some
     * {@link ModuleType} is updated.
     *
     * @param r rule that should be unregistered.
     */
    private void unregister(WrappedRule r) {
        String rUID = r.getUID();
        TriggerHandlerCallbackImpl callback;
        synchronized (this) {
            callback = thCallbacks.remove(rUID);
        }
        if (callback != null) {
            callback.dispose();
        }
        removeModuleHandlers(r.getModules(), rUID);
    }

    /**
     * This method is used to obtain a {@link ModuleHandler} for the specified {@link ModuleImpl}.
     *
     * @param m the {@link ModuleImpl} which is looking for a handler.
     * @param ruleUID UID of the {@link Rule} that the specified {@link ModuleImpl} belongs to.
     * @return handler that processing this module. Could be {@code null} if the {@link ModuleHandlerFactory} is not
     *         available.
     */
    @Nullable
    ModuleHandler getModuleHandler(Module m, String ruleUID) {
        String moduleTypeId = m.getTypeUID();
        ModuleHandlerFactory mhf = getModuleHandlerFactory(moduleTypeId);
        if (mhf == null || mtRegistry.get(moduleTypeId) == null) {
            return null;
        }
        return mhf.getHandler(m, ruleUID);
    }

    /**
     * Gets the {@link ModuleHandlerFactory} for the {@link ModuleType} with the specified UID.
     *
     * @param moduleTypeId the UID of the {@link ModuleType}.
     * @return the {@link ModuleHandlerFactory} responsible for the {@link ModuleType}.
     */
    public @Nullable ModuleHandlerFactory getModuleHandlerFactory(String moduleTypeId) {
        ModuleHandlerFactory mhf;
        synchronized (this) {
            mhf = moduleHandlerFactories.get(moduleTypeId);
        }
        if (mhf == null) {
            ModuleType mt = mtRegistry.get(moduleTypeId);
            if (mt instanceof CompositeTriggerType || //
                    mt instanceof CompositeConditionType || //
                    mt instanceof CompositeActionType) {
                mhf = compositeFactory;
            }
        }
        return mhf;
    }

    /**
     * Updates the {@link ModuleType} to {@link Rule}s mapping. The method adds the {@link Rule}'s UID to the
     * list of
     * {@link Rule}s that use this {@link ModuleType}.
     *
     * @param rUID the UID of the {@link Rule}.
     * @param moduleTypeId the UID of the {@link ModuleType}.
     */
    public synchronized void updateMapModuleTypeToRule(String rUID, String moduleTypeId) {
        Set<String> rules = mapModuleTypeToRules.get(moduleTypeId);
        if (rules == null) {
            rules = new HashSet<>(11);
        }
        rules.add(rUID);
        mapModuleTypeToRules.put(moduleTypeId, rules);
    }

    /**
     * This method removes Rule from the rule engine.
     *
     * @param rUID id of removed {@link Rule}
     * @return true when a rule is deleted, false when there is no rule with such id.
     */
    protected boolean removeRule(String rUID) {
        final WrappedRule r = managedRules.remove(rUID);
        if (r != null) {
            unregister(r);
            synchronized (this) {
                for (Iterator<Map.Entry<String, Set<String>>> it = mapModuleTypeToRules.entrySet().iterator(); it
                        .hasNext();) {
                    Map.Entry<String, Set<String>> e = it.next();
                    Set<String> rules = e.getValue();
                    if (rules.contains(rUID)) {
                        rules.remove(rUID);
                        if (rules.isEmpty()) {
                            it.remove();
                        }
                    }
                }
            }
            scheduleTasks.remove(rUID);
            return true;
        }
        return false;
    }

    /**
     * Gets {@link Rule} corresponding to the passed id. This method is used internally and it does not create a
     * copy of the rule.
     *
     * @param rUID unique id of the {@link Rule}
     * @return internal {@link Rule} object
     */
    private @Nullable WrappedRule getManagedRule(String rUID) {
        return managedRules.get(rUID);
    }

    protected @Nullable Rule getRule(String rUID) {
        final WrappedRule managedRule = getManagedRule(rUID);
        return managedRule != null ? managedRule.unwrap() : null;
    }

    @Override
    public synchronized void setEnabled(String uid, boolean enable) {
        final WrappedRule rule = managedRules.get(uid);
        if (rule == null) {
            throw new IllegalArgumentException(String.format("No rule with id=%s was found!", uid));
        }

        if (enable) {
            disabledRulesStorage.remove(uid);
            final RuleStatusInfo statusInfo = rule.getStatusInfo();
            if (statusInfo.getStatus() == RuleStatus.UNINITIALIZED) {
                activateRule(rule);
            }
        } else {
            disabledRulesStorage.put(uid, true);
            unregister(rule, RuleStatusDetail.DISABLED, null);
        }
    }

    /**
     * Activate an existing rule.
     *
     * <p>
     * This method should be called only if:
     * <ul>
     * <li>the rule has not been activated before.
     * <li>the rule has been disabled (uninitialized) and should be enabled now.
     *
     * <p>
     * This method behaves in this way:
     * <ul>
     * <li>Set the module handlers. If there are errors, set the rule status (handler error) and return with error
     * indication.
     * <li>Compile the conditions and actions. If there are errors, set the rule status (handler error) and return with
     * indication.
     * <li>Register the rule. Set the rule status and return with success indication.
     * </ul>
     *
     * @param rule the rule that should be activated
     * @return true if activation succeeded, otherwise false
     */
    private boolean activateRule(final WrappedRule rule) {
        // Check precondition.
        final RuleStatusInfo statusInfo = rule.getStatusInfo();
        final RuleStatus status = statusInfo.getStatus();
        if (status != RuleStatus.UNINITIALIZED && status != RuleStatus.INITIALIZING) {
            logger.warn(
                    "This method should be called only if the rule has not been activated before or has been disabled.");
            return false;
        }

        final String ruleUID = rule.getUID();
        TemplateState templateState = rule.unwrap().getTemplateState();
        if (templateState == TemplateState.TEMPLATE_MISSING || templateState == TemplateState.PENDING) {
            setStatus(ruleUID,
                    new RuleStatusInfo(RuleStatus.UNINITIALIZED,
                            templateState == TemplateState.TEMPLATE_MISSING ? RuleStatusDetail.TEMPLATE_MISSING_ERROR
                                    : RuleStatusDetail.TEMPLATE_PENDING));
            return false;
        }

        // Set the module handlers and so check if all handlers are available.
        final String errMsgs = setModuleHandlers(ruleUID, rule.getModules());
        if (errMsgs != null) {
            setStatus(ruleUID,
                    new RuleStatusInfo(RuleStatus.UNINITIALIZED, RuleStatusDetail.HANDLER_INITIALIZING_ERROR, errMsgs));
            unregister(rule);
            return false;
        }

        if (started) {
            // compile the conditions and actions and so check if they are valid
            if (!compileRule(rule)) {
                return false;
            }
        } else {
            // script engines are not available yet, so skip compilation
            logger.debug("Rule engine not yet started - skipping compilation of rule '{}'", ruleUID);
        }

        // Register the rule and set idle status.
        register(rule);
        setStatus(ruleUID, new RuleStatusInfo(RuleStatus.IDLE));

        // If the rule engine is started: Check if we have to trigger immediately because of the startlevel
        // Execution of startlevel triggers during startup is handled by executeRulesWithStartlevel()
        List<Trigger> slTriggers = rule.getTriggers().stream().map(WrappedTrigger::unwrap)
                .filter(t -> SystemTriggerHandler.STARTLEVEL_MODULE_TYPE_ID.equals(t.getTypeUID())).toList();
        int startLevel = startLevelService.getStartLevel();
        if (started && slTriggers.stream()
                .anyMatch(t -> ((BigDecimal) t.getConfiguration().get(SystemTriggerHandler.CFG_STARTLEVEL))
                        .intValue() <= startLevel)) {
            runAtStartLevel(rule.getUID(), startLevel);
        }

        // During startup this is handled by executeRulesWithStartLevel()
        if (started) {
            handleOverdueOneShotRule(rule);
        }

        return true;
    }

    /**
     * Compile the conditions and actions of the given rule.
     * If there are errors, set the rule status (handler error) and return with indication.
     *
     * @param rule the rule whose conditions and actions should be compiled
     * @return true if compilation succeeded, otherwise false
     */
    private boolean compileRule(final WrappedRule rule) {
        logger.debug("Compiling rule '{}' ...", rule.getUID());
        try {
            compileConditions(rule);
            compileActions(rule);
            return true;
        } catch (Throwable t) {
            if (logger.isDebugEnabled()) {
                logger.error("Failed to compile rule: {}", rule.getUID(), t);
            } else {
                logger.error("Failed to compile rule {}: {}", rule.getUID(), t.getMessage());
            }
            setStatus(rule.getUID(), new RuleStatusInfo(RuleStatus.UNINITIALIZED,
                    RuleStatusDetail.HANDLER_INITIALIZING_ERROR, t.getMessage()));
            unregister(rule);
            return false;
        }
    }

    /**
     * Compile the conditions and actions of the given rule.
     * If there are errors, set the rule status (handler error).
     *
     * @param ruleUID the UID of the rule whose conditions and actions should be compiled
     */
    private void compileRule(String ruleUID) {
        final WrappedRule rule = getManagedRule(ruleUID);
        if (rule == null) {
            logger.warn("Failed to compile rule '{}': Invalid Rule UID", ruleUID);
            return;
        }
        synchronized (this) {
            final RuleStatus ruleStatus = getRuleStatus(ruleUID);
            if (ruleStatus != null && ruleStatus != RuleStatus.IDLE) {
                logger.error("Failed to compile rule ‘{}' with status '{}'", ruleUID, ruleStatus.name());
                return;
            }
            // change state to INITIALIZING
            setStatus(ruleUID, new RuleStatusInfo(RuleStatus.INITIALIZING));
        }
        if (!compileRule(rule)) {
            return;
        }
        // change state to IDLE only if the rule has not been DISABLED.
        synchronized (this) {
            if (getRuleStatus(ruleUID) == RuleStatus.INITIALIZING) {
                setStatus(ruleUID, new RuleStatusInfo(RuleStatus.IDLE));
            }
        }
    }

    @Override
    public @Nullable RuleStatusInfo getStatusInfo(String ruleUID) {
        final WrappedRule rule = managedRules.get(ruleUID);
        if (rule == null) {
            return null;
        }
        return rule.getStatusInfo();
    }

    @Override
    public @Nullable RuleStatus getStatus(String ruleUID) {
        RuleStatusInfo statusInfo = getStatusInfo(ruleUID);
        return statusInfo == null ? null : statusInfo.getStatus();
    }

    @Override
    public @Nullable Boolean isEnabled(String ruleUID) {
        RuleStatusInfo statusInfo = getStatusInfo(ruleUID);
        return statusInfo == null ? null : !RuleStatusDetail.DISABLED.equals(statusInfo.getStatusDetail());
    }

    /**
     * This method updates the status of the {@link Rule}
     *
     * @param ruleUID unique id of the rule
     * @param newStatusInfo the new status of the rule
     */
    private void setStatus(String ruleUID, RuleStatusInfo newStatusInfo) {
        final WrappedRule rule = managedRules.get(ruleUID);
        if (rule == null) {
            return;
        }
        rule.setStatusInfo(newStatusInfo);
        postRuleStatusInfoEvent(ruleUID, newStatusInfo);
    }

    /**
     * Creates and schedules a re-initialization task for the {@link Rule} with the specified UID.
     *
     * @param rUID the UID of the {@link Rule}.
     */
    protected void scheduleRuleInitialization(final String rUID) {
        Future<?> f = scheduleTasks.get(rUID);
        if (f == null || f.isDone()) {
            scheduleTasks.put(rUID, getScheduledExecutor().schedule(() -> {
                final WrappedRule managedRule = getManagedRule(rUID);
                if (managedRule == null) {
                    return;
                }
                setRule(managedRule);
            }, RULE_INIT_DELAY, TimeUnit.MILLISECONDS));
        }
    }

    private void removeMissingModuleTypes(Collection<String> moduleTypes) {
        Map<String, List<String>> mapMissingHandlers = null;
        for (String moduleTypeName : moduleTypes) {
            Set<String> rules;
            synchronized (this) {
                rules = mapModuleTypeToRules.get(moduleTypeName);
            }
            if (rules != null) {
                for (String rUID : rules) {
                    RuleStatus ruleStatus = getRuleStatus(rUID);
                    if (ruleStatus == null) {
                        continue;
                    }
                    switch (ruleStatus) {
                        case RUNNING:
                        case IDLE:
                            mapMissingHandlers = mapMissingHandlers != null ? mapMissingHandlers : new HashMap<>(20);
                            List<String> list = mapMissingHandlers.get(rUID);
                            if (list == null) {
                                list = new ArrayList<>(5);
                            }
                            list.add(moduleTypeName);
                            mapMissingHandlers.put(rUID, list);
                            break;
                        default:
                            break;
                    }
                }
            }
        } // for
        if (mapMissingHandlers != null) {
            for (Entry<String, List<String>> e : mapMissingHandlers.entrySet()) {
                String rUID = e.getKey();
                List<String> missingTypes = e.getValue();
                StringBuilder sb = new StringBuilder();
                sb.append("Missing handlers: ");
                for (String typeUID : missingTypes) {
                    sb.append(typeUID).append(", ");
                }
                unregister(getManagedRule(rUID), RuleStatusDetail.HANDLER_MISSING_ERROR,
                        sb.substring(0, sb.length() - 2));
            }
        }
    }

    /**
     * This method runs a {@link Rule}. It is called by the {@link TriggerHandlerCallback}'s thread when a new
     * {@link TriggerData} is available. This method switches
     *
     * @param ruleUID the {@link Rule} which has to evaluate new {@link TriggerData}.
     * @param td {@link TriggerData} object containing new values for {@link Trigger}'s {@link Output}s
     */
    protected void runRule(String ruleUID, TriggerHandlerCallbackImpl.TriggerData td) {
        final WrappedRule rule = managedRules.get(ruleUID);
        if (rule == null) {
            // the rule was removed since it was triggered
            return;
        }
        final boolean oneShot = isOneShot(rule.unwrap());
        synchronized (this) {
            if (!td.getCallback().equals(thCallbacks.get(ruleUID))) {
                // the rule was unregistered, and possibly registered again, since it was triggered
                return;
            }
            if (!started) {
                logger.debug("Rule engine not yet started - not executing rule '{}'", ruleUID);
                return;
            }

            final RuleStatus ruleStatus = getRuleStatus(ruleUID);
            if (ruleStatus != null && ruleStatus != RuleStatus.IDLE) {
                logger.error("Failed to execute rule ‘{}' with status '{}'", ruleUID, ruleStatus.name());
                return;
            }
            if (oneShot && !consumeOneShot(rule)) {
                return;
            }
            // change state to RUNNING
            setStatus(ruleUID, new RuleStatusInfo(RuleStatus.RUNNING));
        }
        long startTime = System.nanoTime();
        try {
            clearContext(ruleUID);

            setTriggerOutputs(ruleUID, td);
            boolean isSatisfied = calculateConditions(rule);
            if (isSatisfied) {
                executeActions(rule, true);
                logger.debug("The rule '{}' was executed.", ruleUID);
            } else {
                logger.debug("The rule '{}' was NOT executed, since it has unsatisfied conditions.", ruleUID);
            }
        } catch (Throwable t) {
            logger.error("Failed to execute rule '{}': {}", ruleUID, t.getMessage());
            logger.debug("", t);
        }
        long duration = (System.nanoTime() - startTime) / 1_000_000;
        // change state to IDLE only if the rule has not been DISABLED.
        synchronized (this) {
            if (getRuleStatus(ruleUID) == RuleStatus.RUNNING) {
                setStatus(ruleUID, new RuleStatusInfo(RuleStatus.IDLE, RuleStatusDetail.NONE, null, duration));
            }
        }
        if (oneShot) {
            scheduleOneShotRemoval(ruleUID);
        }
    }

    private static boolean hasOneShotFlag(Rule rule) {
        // This is checked whenever a rule is triggered, so avoid normalizing the configuration of all other rules
        if (!rule.getConfiguration().containsKey(Rule.ONE_SHOT) && rule.getConfigurationDescriptions().stream()
                .noneMatch(parameter -> Rule.ONE_SHOT.equals(parameter.getName()))) {
            return false;
        }
        return ConfigParser.valueAsOrElse(getNormalizedConfiguration(rule).get(Rule.ONE_SHOT), Boolean.class, false);
    }

    /**
     * Gets the configuration of a rule including default values, which the stored version of a rule does not contain.
     */
    private static Configuration getNormalizedConfiguration(Rule rule) {
        Configuration configuration = new Configuration(rule.getConfiguration());
        ConfigurationNormalizer.normalizeConfiguration(configuration,
                ConfigurationNormalizer.getConfigDescriptionMap(rule.getConfigurationDescriptions()));
        return configuration;
    }

    boolean isOneShot(Rule rule) {
        return hasOneShotFlag(rule) && managedRuleProvider.get(rule.getUID()) != null;
    }

    /**
     * Describes the triggers of a rule. It is used to recognize whether a one-shot rule that has been triggered already
     * was given new triggers, e.g. a new point in time, since then.
     */
    private String describeTriggers(Rule rule) {
        // The stored version of a rule contains neither resolved references nor default values, so resolve them in the
        // same way as RuleRegistryImpl.resolveConfigurations() does for the active version
        Configuration ruleConfiguration = getNormalizedConfiguration(rule);
        List<Trigger> triggers = rule.getTriggers().stream().map(trigger -> {
            Configuration configuration = new Configuration(trigger.getConfiguration());
            ReferenceResolver.updateConfiguration(configuration, ruleConfiguration.getProperties(), logger);
            return ModuleBuilder.createTrigger(trigger).withConfiguration(configuration).build();
        }).toList();
        ConfigurationNormalizer.normalizeModuleConfigurations(triggers, mtRegistry);
        return GSON.toJson(triggers.stream().map(trigger -> {
            Map<String, Object> properties = new TreeMap<>();
            trigger.getConfiguration().getProperties()
                    .forEach((key, value) -> properties.put(key, describeConfigurationValue(value)));
            return List.of(trigger.getId(), trigger.getTypeUID(), properties);
        }).toList());
    }

    private static Object describeConfigurationValue(@Nullable Object value) {
        if (value instanceof Number) {
            return new BigDecimal(value.toString()).stripTrailingZeros().toPlainString();
        }
        return value instanceof Collection<?> collection
                ? collection.stream().map(RuleEngineImpl::describeConfigurationValue).toList()
                : String.valueOf(value);
    }

    /**
     * @return whether the given one-shot rule has been triggered already and must not be triggered again
     */
    boolean isOneShotConsumed(Rule rule) {
        return describeTriggers(rule).equals(consumedOneShotStorage.get(rule.getUID()));
    }

    /**
     * Records that the given one-shot rule is triggered. This is persisted before the rule is executed, so that the
     * rule is not executed again if the execution is interrupted, e.g. because an action restarts the system.
     *
     * @return false if the rule must not be executed, because it has been triggered already or has been replaced since
     *         the execution was requested
     */
    private synchronized boolean consumeOneShot(WrappedRule wrappedRule) {
        Rule rule = wrappedRule.unwrap();
        if (!wrappedRule.equals(managedRules.get(rule.getUID()))) {
            logger.debug("One-shot rule '{}' was removed or replaced - not executing the old version", rule.getUID());
            return false;
        }
        String triggers = describeTriggers(rule);
        if (triggers.equals(consumedOneShotStorage.get(rule.getUID()))) {
            logger.debug("One-shot rule '{}' was already triggered - not executing it again", rule.getUID());
            return false;
        }
        consumedOneShotStorage.put(rule.getUID(), triggers);
        return true;
    }

    private void clearOneShotConsumed(String ruleUID) {
        if (consumedOneShotStorage.containsKey(ruleUID)) {
            consumedOneShotStorage.remove(ruleUID);
        }
    }

    /**
     * Removes a consumed one-shot rule asynchronously. Removing a rule shuts down its executor and interrupts the
     * running thread, so this must not be done by the thread that executes the rule.
     *
     * @param ruleUID the UID of the one-shot rule to remove
     */
    private synchronized void scheduleOneShotRemoval(String ruleUID) {
        if (!isDisposed) {
            getScheduledExecutor().submit(() -> removeOneShotRule(ruleUID));
        }
    }

    private void removeOneShotRule(String ruleUID) {
        synchronized (this) {
            if (isDisposed) {
                // The rule might have been recreated since then. If not, it is removed after the next activation.
                return;
            }
        }
        try {
            WrappedRule current = managedRules.get(ruleUID);
            if (current == null) {
                return;
            }
            String triggers = describeTriggers(current.unwrap());
            // The rule is not consumed anymore if it was recreated or got new triggers in the meantime
            if (!hasOneShotFlag(current.unwrap()) || !triggers.equals(consumedOneShotStorage.get(ruleUID))) {
                return;
            }
            if (current.getStatusInfo().getStatus() == RuleStatus.RUNNING) {
                scheduleOneShotRemovalAfterExecution(ruleUID);
                return;
            }
            Rule stored = managedRuleProvider.get(ruleUID);
            if (stored == null || !isSameOneShot(stored, triggers)) {
                return;
            }
            Rule removed = ruleRegistry.remove(ruleUID);
            if (removed != null && !isSameOneShot(removed, triggers)) {
                // The rule has been updated after the check above, so the new version must be kept
                ruleRegistry.add(removed);
                return;
            }
            logger.debug("Removed one-shot rule '{}'.", ruleUID);
        } catch (RuntimeException e) {
            logger.warn("Failed to remove one-shot rule '{}': {}", ruleUID, e.getMessage(), e);
        }
    }

    private boolean isSameOneShot(Rule rule, String triggers) {
        return hasOneShotFlag(rule) && triggers.equals(describeTriggers(rule));
    }

    /**
     * Removes a consumed one-shot rule after all executions of the rule that are running or queued have finished.
     */
    private void scheduleOneShotRemovalAfterExecution(String ruleUID) {
        TriggerHandlerCallbackImpl thCallback;
        synchronized (this) {
            thCallback = thCallbacks.get(ruleUID);
        }
        if (thCallback != null) {
            thCallback.getScheduler().submit(() -> scheduleOneShotRemoval(ruleUID));
        } else {
            // e.g. a disabled rule, which cannot have running or queued executions
            scheduleOneShotRemoval(ruleUID);
        }
    }

    /**
     * Handles a one-shot rule that has been activated although its point in time has passed already. If the rule was
     * triggered before, but not removed, it is removed now. If it was not triggered, it is triggered now if it is
     * overdue for no longer than {@link #ONE_SHOT_GRACE_PERIOD}. Otherwise it is removed, unless another trigger can
     * still fire.
     *
     * @param wrappedRule the activated rule to check
     */
    private void handleOverdueOneShotRule(WrappedRule wrappedRule) {
        Rule rule = wrappedRule.unwrap();
        try {
            if (!isOneShot(rule)) {
                return;
            }
            if (isOneShotConsumed(rule)) {
                scheduleOneShotRemovalAfterExecution(rule.getUID());
                return;
            }
            Instant now = Instant.now();
            InstantTriggerHandler latest = null;
            boolean canStillFire = false;
            for (WrappedTrigger trigger : wrappedRule.getTriggers()) {
                if (trigger.getModuleHandler() instanceof InstantTriggerHandler handler
                        && !handler.getInstant().isAfter(now)) {
                    if (latest == null || handler.getInstant().isAfter(latest.getInstant())) {
                        latest = handler;
                    }
                } else {
                    canStillFire = true;
                }
            }
            if (latest == null) {
                return;
            }
            if (!latest.getInstant().isBefore(now.minus(ONE_SHOT_GRACE_PERIOD))) {
                latest.run();
            } else if (!canStillFire) {
                logger.info("Removing one-shot rule '{}' without executing it, because it was missed at {}",
                        rule.getUID(), latest.getInstant());
                consumeOneShot(wrappedRule);
                scheduleOneShotRemovalAfterExecution(rule.getUID());
            }
        } catch (RuntimeException e) {
            // e.g. if the rule is disabled or removed at the same time
            logger.warn("Failed to handle overdue one-shot rule '{}': {}", rule.getUID(), e.getMessage(), e);
        }
    }

    @Override
    public Map<String, @Nullable Object> runNow(String ruleUID, boolean considerConditions,
            @Nullable Map<String, @Nullable Object> context) {
        final WrappedRule rule = getManagedRule(ruleUID);
        if (rule == null) {
            logger.warn("Failed to execute rule '{}': Invalid Rule UID", ruleUID);
            return Map.of();
        }

        TriggerHandlerCallbackImpl thCallback;
        synchronized (this) {
            thCallback = thCallbacks.get(ruleUID);
        }
        if (thCallback == null) {
            RuleStatus ruleStatus;
            synchronized (this) {
                ruleStatus = getRuleStatus(ruleUID);
            }
            logger.error("Failed to execute rule '{}' with status '{}': could not acquire rule thread", ruleUID,
                    ruleStatus == null ? "UNKNOWN" : ruleStatus.name());
            return Map.of();
        }

        Future<Map<String, @Nullable Object>> future;
        try {
            future = thCallback.getScheduler().submit(new RunRuleCallable(rule, considerConditions, context, false));
        } catch (RejectedExecutionException e) {
            logger.warn("Failed to execute rule '{}' because the rule executor rejected execution: {}", ruleUID,
                    e.getMessage());
            return Map.of();
        }
        try {
            return future.get();
        } catch (InterruptedException e) {
            logger.warn("Interrupted while waiting for rule '{}' to execute, attempting to cancel execution", ruleUID);
            future.cancel(true);
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            logger.error("Failed to execute rule '{}': ", ruleUID, e.getCause());
        }
        return Map.of();
    }

    @Override
    public Map<String, @Nullable Object> runNow(String ruleUID) {
        return runNow(ruleUID, false, null);
    }

    @Override
    public Future<Map<String, @Nullable Object>> runAsync(String ruleUID) {
        return runAsync(ruleUID, false, null);
    }

    @Override
    public Future<Map<String, @Nullable Object>> runAsync(String ruleUID, boolean considerConditions,
            @Nullable Map<String, @Nullable Object> context) {
        return runAsync(ruleUID, considerConditions, context, false);
    }

    /**
     * @param triggered whether the rule is executed because of one of its triggers, and not manually
     */
    private Future<Map<String, @Nullable Object>> runAsync(String ruleUID, boolean considerConditions,
            @Nullable Map<String, @Nullable Object> context, boolean triggered) {
        final WrappedRule rule = getManagedRule(ruleUID);
        if (rule == null) {
            logger.warn("Failed to execute rule '{}': Invalid rule UID", ruleUID);
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid rule UID: " + ruleUID));
        }

        TriggerHandlerCallbackImpl thCallback;
        synchronized (this) {
            thCallback = thCallbacks.get(ruleUID);
        }
        if (thCallback == null) {
            RuleStatus ruleStatus;
            synchronized (this) {
                ruleStatus = getRuleStatus(ruleUID);
            }
            logger.error("Failed to execute rule '{}' with status '{}': could not acquire rule thread", ruleUID,
                    ruleStatus == null ? "UNKNOWN" : ruleStatus.name());
            return CompletableFuture.failedFuture(new IllegalStateException(
                    "Could not acquire rule thread for rule '" + ruleUID + "' for rule execution"));
        }

        Future<Map<String, @Nullable Object>> future;
        try {
            future = thCallback.getScheduler()
                    .submit(new RunRuleCallable(rule, considerConditions, context, triggered));
        } catch (RejectedExecutionException e) {
            logger.warn("Failed to execute rule '{}' because the rule executor rejected execution: {}", ruleUID,
                    e.getMessage());
            return CompletableFuture.failedFuture(e);
        }
        return future;
    }

    /**
     * Clears all dynamic parameters from the {@link Rule}'s context.
     *
     * @param ruleUID the UID of the rule whose context must be cleared.
     */
    protected void clearContext(String ruleUID) {
        Map<String, @Nullable Object> context = contextMap.get(ruleUID);
        if (context != null) {
            context.clear();
        }
    }

    /**
     * The method updates {@link Output} of the {@link Trigger} with a new triggered data.
     *
     * @param td new Triggered data.
     */
    private void setTriggerOutputs(String ruleUID, TriggerData td) {
        Trigger t = td.getTrigger();
        updateContext(ruleUID, t.getId(), td.getOutputs());
    }

    /**
     * Updates current context of rule engine.
     *
     * @param moduleUID uid of updated module.
     *
     * @param outputs new output values.
     */
    private void updateContext(String ruleUID, String moduleUID, @Nullable Map<String, ?> outputs) {
        Map<String, @Nullable Object> context = getContext(ruleUID, null);
        if (outputs != null) {
            for (Map.Entry<String, ?> entry : outputs.entrySet()) {
                String key = moduleUID + OUTPUT_SEPARATOR + entry.getKey();
                context.put(key, entry.getValue());
            }
        }
    }

    /**
     * @return copy of current context in rule engine
     */
    private Map<String, @Nullable Object> getContext(String ruleUID, @Nullable Set<Connection> connections) {
        Map<String, @Nullable Object> context = contextMap.computeIfAbsent(ruleUID, k -> new HashMap<>());
        if (context == null) {
            throw new IllegalStateException("context cannot be null at that point - please report a bug.");
        }
        if (connections != null) {
            StringBuilder sb = new StringBuilder();
            for (Connection c : connections) {
                String outputModuleId = c.getOutputModuleId();
                if (outputModuleId != null) {
                    sb.append(outputModuleId).append(OUTPUT_SEPARATOR).append(c.getOutputName());
                    Object outputValue = context.get(sb.toString());
                    sb.setLength(0);
                    if (outputValue != null) {
                        if (c.getReference() == null) {
                            context.put(c.getInputName(), outputValue);
                        } else {
                            context.put(c.getInputName(), ReferenceResolver.resolveComplexDataReference(outputValue,
                                    ReferenceResolver.splitReferenceToTokens(c.getReference())));
                        }
                    }
                } else {
                    // get reference from context
                    String ref = c.getReference();
                    final Object value = ReferenceResolver.resolveReference(ref, context);

                    if (value != null) {
                        context.put(c.getInputName(), value);
                    }
                }
            }
        }
        return context;
    }

    /**
     * This method compiles conditions of the {@link Rule} when they exist.
     * It is called when the rule is initialized.
     *
     * @param rule compiled rule.
     */
    private void compileConditions(WrappedRule rule) {
        final Collection<WrappedCondition> conditions = rule.getConditions();
        if (conditions.isEmpty()) {
            return;
        }
        logger.trace("Compiling conditions of {}", rule.getUID());
        for (WrappedCondition wrappedCondition : conditions) {
            final Condition condition = wrappedCondition.unwrap();
            ConditionHandler cHandler = wrappedCondition.getModuleHandler();
            if (cHandler != null) {
                try {
                    cHandler.compile();
                } catch (Throwable t) {
                    String errMessage = "Failed to compile condition: " + condition.getId() + "(" + t.getMessage()
                            + ")";
                    throw new RuntimeException(errMessage, t);
                }
            }
        }
    }

    /**
     * This method checks if all rule's condition are satisfied or not.
     *
     * @param rule the checked rule
     * @return true when all conditions of the rule are satisfied, false otherwise.
     */
    private boolean calculateConditions(WrappedRule rule) {
        List<WrappedCondition> conditions = rule.getConditions();
        if (conditions.isEmpty()) {
            return true;
        }
        final String ruleUID = rule.getUID();
        RuleStatus ruleStatus;
        for (WrappedCondition wrappedCondition : conditions) {
            ruleStatus = getRuleStatus(ruleUID);
            if (ruleStatus != RuleStatus.RUNNING) {
                return false;
            }
            final Condition condition = wrappedCondition.unwrap();
            ConditionHandler tHandler = wrappedCondition.getModuleHandler();
            Map<String, @Nullable Object> context = getContext(ruleUID, wrappedCondition.getConnections());
            if (tHandler != null && !tHandler.isSatisfied(Collections.unmodifiableMap(context))) {
                logger.debug("The condition '{}' of rule '{}' is unsatisfied.", condition.getId(), ruleUID);
                return false;
            }
        }
        return true;
    }

    /**
     * This method compiles actions of the {@link Rule} when they exist.
     * It is called when the rule is initialized.
     *
     * @param rule compiled rule.
     */
    private void compileActions(WrappedRule rule) {
        final Collection<WrappedAction> actions = rule.getActions();
        if (actions.isEmpty()) {
            return;
        }
        logger.trace("Compiling actions of rule {}", rule.getUID());
        for (WrappedAction wrappedAction : actions) {
            final Action action = wrappedAction.unwrap();
            ActionHandler aHandler = wrappedAction.getModuleHandler();
            if (aHandler != null) {
                try {
                    aHandler.compile();
                } catch (Throwable t) {
                    String errMessage = "Failed to compile action: " + action.getId() + "(" + t.getMessage() + ")";
                    throw new RuntimeException(errMessage, t);
                }
            }
        }
    }

    /**
     * This method evaluates actions of the {@link Rule} and set their {@link Output}s when they exist.
     *
     * @param rule executed rule.
     */
    private void executeActions(WrappedRule rule, boolean stopOnFirstFail) {
        final String ruleUID = rule.getUID();
        final Collection<WrappedAction> actions = rule.getActions();
        if (actions.isEmpty()) {
            return;
        }
        RuleStatus ruleStatus;
        for (WrappedAction wrappedAction : actions) {
            ruleStatus = getRuleStatus(ruleUID);
            if (ruleStatus != RuleStatus.RUNNING) {
                return;
            }
            final Action action = wrappedAction.unwrap();
            ActionHandler aHandler = wrappedAction.getModuleHandler();
            if (aHandler != null) {
                Map<String, @Nullable Object> context = getContext(ruleUID, wrappedAction.getConnections());
                try {
                    Map<String, @Nullable ?> outputs = aHandler.execute(Collections.unmodifiableMap(context));
                    if (outputs != null) {
                        context = getContext(ruleUID, null);
                        updateContext(ruleUID, action.getId(), outputs);
                    }
                } catch (Throwable t) {
                    String errMessage = "Failed to execute action '" + action.getId() + "' of rule '" + ruleUID + "': "
                            + t.getMessage();
                    if (stopOnFirstFail) {
                        logger.debug("Action {}-{} threw an exception: ", ruleUID, action.getId(), t);
                        throw new RuntimeException(errMessage, t);
                    } else {
                        logger.warn(errMessage, t);
                    }
                }
            }
        }
    }

    /**
     * This method gets rule's status object.
     *
     * @param rUID rule's UID
     * @return status of the rule or null when such rule does not exist.
     */
    protected @Nullable RuleStatus getRuleStatus(String rUID) {
        RuleStatusInfo info = getStatusInfo(rUID);
        if (info != null) {
            return info.getStatus();
        }
        return null;
    }

    synchronized ScheduledExecutorService getScheduledExecutor() {
        final ScheduledExecutorService currentExecutor = executor;
        if (currentExecutor != null && !currentExecutor.isShutdown()) {
            return currentExecutor;
        }
        final ScheduledExecutorService newExecutor = Executors
                .newSingleThreadScheduledExecutor(new NamedThreadFactory("ruleengine"));
        executor = newExecutor;
        return newExecutor;
    }

    /**
     * Validates IDs of modules. The module ids must be alphanumeric with only underscores and dashes.
     *
     * @param rule the rule to validate
     * @throws IllegalArgumentException when a module id contains illegal characters
     */
    private void validateModuleIDs(WrappedRule rule) {
        for (final WrappedModule<?, ?> mm : rule.getModules()) {
            final Module m = mm.unwrap();
            String mId = m.getId();
            if (!mId.matches("[A-Za-z0-9_-]*")) {
                rule.setStatusInfo(new RuleStatusInfo(RuleStatus.UNINITIALIZED, RuleStatusDetail.INVALID_RULE,
                        "It is null or not fit to the pattern: [A-Za-z0-9_-]*"));
                throw new IllegalArgumentException(
                        "Invalid module uid: " + mId + ". It is null or not fit to the pattern: [A-Za-z0-9_-]*");
            }
        }
    }

    /**
     * The auto mapping tries to link not connected module inputs to output of other modules. The auto mapping will link
     * input to output only when following criteria are done: 1) input must not be connected. The auto mapping will not
     * overwrite explicit connections done by the user. 2) input tags must be subset of the output tags. 3) condition
     * inputs can be connected only to triggers' outputs 4) action outputs can be connected to both conditions and
     * actions
     * outputs 5) There is only one output, based on previous criteria, where the input can connect to. If more then one
     * candidate outputs exists for connection, this is a conflict and the auto mapping leaves the input unconnected.
     * Auto mapping is always applied when the rule is added or updated. It changes initial value of inputs of
     * conditions and actions participating in the rule. If an "auto map" connection has to be removed, the tags of
     * corresponding input/output have to be changed.
     *
     * @param rule updated rule
     */
    private void autoMapConnections(WrappedRule rule) {
        Map<Set<String>, OutputRef> triggerOutputTags = new HashMap<>(11);
        for (WrappedTrigger mt : rule.getTriggers()) {
            final Trigger t = mt.unwrap();
            TriggerType tt = (TriggerType) mtRegistry.get(t.getTypeUID());
            if (tt != null) {
                initTagsMap(t.getId(), tt.getOutputs(), triggerOutputTags);
            }
        }
        Map<Set<String>, OutputRef> actionOutputTags = new HashMap<>(11);
        for (WrappedAction ma : rule.getActions()) {
            final Action a = ma.unwrap();
            ActionType at = (ActionType) mtRegistry.get(a.getTypeUID());
            if (at != null) {
                initTagsMap(a.getId(), at.getOutputs(), actionOutputTags);
            }
        }
        // auto mapping of conditions
        if (!triggerOutputTags.isEmpty()) {
            for (WrappedCondition mc : rule.getConditions()) {
                final Condition c = mc.unwrap();
                boolean isConnectionChanged = false;
                ConditionType ct = (ConditionType) mtRegistry.get(c.getTypeUID());
                if (ct != null) {
                    Set<Connection> connections = copyConnections(mc.getConnections());

                    for (Input input : ct.getInputs()) {
                        if (isConnected(input, connections)) {
                            continue; // the input is already connected. Skip it.
                        }
                        if (addAutoMapConnections(input, triggerOutputTags, connections)) {
                            isConnectionChanged = true;
                        }
                    }
                    if (isConnectionChanged) {
                        // update condition inputs
                        Map<String, String> connectionMap = getConnectionMap(connections);
                        mc.setInputs(connectionMap);
                        mc.setConnections(connections);
                    }
                }
            }
        }
        // auto mapping of actions
        if (!triggerOutputTags.isEmpty() || !actionOutputTags.isEmpty()) {
            for (final WrappedAction ma : rule.getActions()) {
                final Action a = ma.unwrap();
                boolean isConnectionChanged = false;
                ActionType at = (ActionType) mtRegistry.get(a.getTypeUID());
                if (at != null) {
                    Set<Connection> connections = copyConnections(ma.getConnections());
                    for (Input input : at.getInputs()) {
                        if (isConnected(input, connections)) {
                            continue; // the input is already connected. Skip it.
                        }
                        if (addAutoMapConnections(input, triggerOutputTags, connections)) {
                            isConnectionChanged = true;
                        }
                        if (addAutoMapConnections(input, actionOutputTags, connections)) {
                            isConnectionChanged = true;
                        }
                    }
                    if (isConnectionChanged) {
                        // update condition inputs
                        Map<String, String> connectionMap = getConnectionMap(connections);
                        ma.setInputs(connectionMap);
                        ma.setConnections(connections);
                    }
                }
            }
        }
    }

    /**
     * Try to connect a free input to available outputs.
     *
     * @param input a free input which has to be connected
     * @param outputTagMap a map of set of tags to outptu references
     * @param currentConnections current connections of this module
     * @return true when only one output which meets auto mapping criteria is found. False otherwise.
     */
    private boolean addAutoMapConnections(Input input, Map<Set<String>, OutputRef> outputTagMap,
            Set<Connection> currentConnections) {
        boolean result = false;
        Set<String> inputTags = input.getTags();
        OutputRef outputRef = null;
        boolean conflict = false;
        if (!inputTags.isEmpty()) {
            for (Entry<Set<String>, OutputRef> entry : outputTagMap.entrySet()) {
                if (entry.getKey().containsAll(inputTags)) { // input tags must be subset of the output ones
                    if (outputRef == null) {
                        outputRef = entry.getValue();
                    } else {
                        conflict = true; // already exist candidate for autoMap
                        break;
                    }
                }
            }
            if (!conflict && outputRef != null) {
                currentConnections
                        .add(new Connection(input.getName(), outputRef.getModuleId(), outputRef.getOutputName(), null));
                result = true;
            }
        }
        return result;
    }

    private void initTagsMap(String moduleId, List<Output> outputs, Map<Set<String>, OutputRef> tagMap) {
        for (Output output : outputs) {
            Set<String> tags = output.getTags();
            if (!tags.isEmpty()) {
                if (tagMap.get(tags) != null) {
                    // this set of output tags already exists. (conflict)
                    tagMap.remove(tags);
                } else {
                    tagMap.put(tags, new OutputRef(moduleId, output.getName()));
                }
            }
        }
    }

    private boolean isConnected(Input input, Set<Connection> connections) {
        for (Connection connection : connections) {
            if (connection.getInputName().equals(input.getName())) {
                return true;
            }
        }
        return false;
    }

    private Map<String, String> getConnectionMap(Set<Connection> connections) {
        Map<String, String> connectionMap = new HashMap<>();
        for (Connection connection : connections) {
            connectionMap.put(connection.getInputName(),
                    connection.getOutputModuleId() + "." + connection.getOutputName());
        }
        return connectionMap;
    }

    /**
     * Utility method creating deep copy of passed connection set.
     *
     * @param connections connections used by this module.
     * @return copy of passed connections.
     */
    private Set<Connection> copyConnections(Set<Connection> connections) {
        Set<Connection> result = new HashSet<>(connections.size());
        for (Connection c : connections) {
            result.add(new Connection(c.getInputName(), c.getOutputModuleId(), c.getOutputName(), c.getReference()));
        }
        return result;
    }

    static class OutputRef {

        private final String moduleId;
        private final String outputName;

        public OutputRef(String moduleId, String outputName) {
            this.moduleId = moduleId;
            this.outputName = outputName;
        }

        public String getModuleId() {
            return moduleId;
        }

        public String getOutputName() {
            return outputName;
        }
    }

    @Override
    public void onReadyMarkerAdded(ReadyMarker readyMarker) {
        compileRules();
        if (disabledRulesCleanupDelayMinutes > 0) {
            getOrCreateDisabledRulesCleaner().start(disabledRulesCleanupDelayMinutes);
        }
    }

    @Override
    public void onReadyMarkerRemoved(ReadyMarker readyMarker) {
        started = false;
    }

    /**
     * This method compiles the conditions and actions of all enabled rules.
     * It is called when the rule engine is started.
     * By compiling when the rule engine is started, we make sure all conditions and actions are compiled, even if their
     * handlers weren't available when the rule was added to the rule engine.
     */
    private void compileRules() {
        logger.debug("Compiling all enabled rules");
        getScheduledExecutor().submit(() -> {
            ruleRegistry.stream() //
                    .filter(r -> isEnabled(r.getUID())) //
                    .forEach(r -> compileRule(r.getUID()));
            executeRulesWithStartLevel();
        });
    }

    private Future<Map<String, @Nullable Object>> runAtStartLevel(String ruleUID, int startLevel) {
        return runAsync(ruleUID, true, Map.of(SystemTriggerHandler.OUT_STARTLEVEL, StartLevelService.STARTLEVEL_RULES,
                "event", SystemEventFactory.createStartlevelEvent(startLevel, "org.openhab.core.automation")), true);
    }

    private void executeRulesWithStartLevel() {
        getScheduledExecutor().submit(() -> {
            List<Future<Map<String, @Nullable Object>>> futures = ruleRegistry.stream() //
                    .filter(r -> Boolean.TRUE.equals(isEnabled(r.getUID()))) //
                    .filter(this::mustTrigger) //
                    .map(r -> runAtStartLevel(r.getUID(), StartLevelService.STARTLEVEL_RULES)) //
                    .toList();

            // Wait for the rule executions to complete before announcing to be "started"
            for (Future<Map<String, @Nullable Object>> future : futures) {
                try {
                    future.get();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    logger.warn("Interrupted while executing rules with startlevels");
                    return;
                } catch (ExecutionException e) {
                    logger.warn("Failed to execute rule at startlevel: {}", e.getMessage());
                    logger.trace("", e);
                }
            }
            started = true;
            managedRules.values().forEach(this::handleOverdueOneShotRule);
            readyService.markReady(MARKER);
            logger.info("Rule engine started.");
        });
    }

    @Modified
    protected void modified(Map<String, Object> configuration) {
        long old = disabledRulesCleanupDelayMinutes;
        updateDisabledRulesCleanupDelay(configuration);
        if (old != disabledRulesCleanupDelayMinutes) {
            DisabledRulesCleaner prev = disabledRulesCleaner.getAndSet(null);
            if (prev != null) {
                prev.stop();
            }
            if (disabledRulesCleanupDelayMinutes > 0
                    && startLevelService.getStartLevel() >= StartLevelService.STARTLEVEL_RULES) {
                getOrCreateDisabledRulesCleaner().start(disabledRulesCleanupDelayMinutes);
            }
        }
    }

    private void updateDisabledRulesCleanupDelay(Map<String, Object> configuration) {
        if (configuration == null) {
            disabledRulesCleanupDelayMinutes = 30L;
            return;
        }
        Object v = configuration.get(DISABLED_RULES_CLEANUP_DELAY_PROP);
        if (v == null) {
            disabledRulesCleanupDelayMinutes = 30L;
            return;
        }
        try {
            if (v instanceof Number) {
                disabledRulesCleanupDelayMinutes = ((Number) v).longValue();
            } else {
                disabledRulesCleanupDelayMinutes = Long.parseLong(v.toString());
            }
        } catch (Exception e) {
            logger.warn("Invalid configuration for {}: {} - using default 30 minutes",
                    DISABLED_RULES_CLEANUP_DELAY_PROP, v);
            disabledRulesCleanupDelayMinutes = 30L;
        }
    }

    private boolean mustTrigger(Rule r) {
        for (Trigger t : r.getTriggers()) {
            if (SystemTriggerHandler.STARTLEVEL_MODULE_TYPE_ID.equals(t.getTypeUID())) {
                int sl = ((BigDecimal) t.getConfiguration().get(SystemTriggerHandler.CFG_STARTLEVEL)).intValue();
                if (sl <= StartLevelService.STARTLEVEL_RULEENGINE) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Returns whether the rule engine has been started
     *
     * @return true, if the rule engine has been started
     */
    public boolean isStarted() {
        return started;
    }

    @Override
    public Stream<RuleExecution> simulateRuleExecutions(ZonedDateTime from, ZonedDateTime until) {
        return new RuleExecutionSimulator(this.ruleRegistry, this).simulateRuleExecutions(from, until);
    }

    private class RunRuleCallable implements Callable<Map<String, @Nullable Object>> {

        private final WrappedRule rule;
        private final boolean considerConditions;
        private final @Nullable Map<String, @Nullable Object> context;
        private final boolean triggered;

        public RunRuleCallable(WrappedRule rule, boolean considerConditions,
                @Nullable Map<String, @Nullable Object> context, boolean triggered) {
            this.triggered = triggered;
            this.rule = rule;
            this.considerConditions = considerConditions;
            this.context = context;
        }

        @Override
        public Map<String, @Nullable Object> call() throws Exception {
            String ruleUID = rule.getUID();
            Map<String, @Nullable Object> returnContext = new HashMap<>();
            final boolean oneShot = triggered && isOneShot(rule.unwrap());
            synchronized (RuleEngineImpl.this) {
                final RuleStatus ruleStatus = getRuleStatus(ruleUID);
                if (ruleStatus != null && ruleStatus != RuleStatus.IDLE) {
                    logger.error("Failed to execute rule '{}' with status '{}'", ruleUID, ruleStatus.name());
                    return Map.of();
                }
                if (oneShot && !consumeOneShot(rule)) {
                    return Map.of();
                }
                // change state to RUNNING
                setStatus(ruleUID, new RuleStatusInfo(RuleStatus.RUNNING));
            }
            long startTime = System.nanoTime();
            try {
                clearContext(ruleUID);
                Map<String, @Nullable Object> context = this.context;
                if (context != null && !context.isEmpty()) {
                    getContext(ruleUID, null).putAll(context);
                }
                if (!considerConditions || calculateConditions(rule)) {
                    executeActions(rule, false);
                }
                logger.debug("The rule '{}' was executed.", ruleUID);
                returnContext.putAll(getContext(ruleUID, null));
            } catch (Throwable t) {
                logger.error("Failed to execute rule '{}': ", ruleUID, t);
            } finally {
                // change state to IDLE only if the rule has not been DISABLED.
                long duration = (System.nanoTime() - startTime) / 1_000_000;
                synchronized (RuleEngineImpl.this) {
                    if (getRuleStatus(ruleUID) == RuleStatus.RUNNING) {
                        setStatus(ruleUID, new RuleStatusInfo(RuleStatus.IDLE, RuleStatusDetail.NONE, null, duration));
                    }
                }
                if (oneShot) {
                    scheduleOneShotRemoval(ruleUID);
                }
            }
            return returnContext;
        }
    }
}
