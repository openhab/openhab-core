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
package org.openhab.core.persistence.internal;

import static org.openhab.core.persistence.FilterCriteria.Ordering.ASCENDING;
import static org.openhab.core.persistence.strategy.PersistenceStrategy.Globals.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.common.NamedThreadFactory;
import org.openhab.core.common.SafeCaller;
import org.openhab.core.items.GenericItem;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemNotFoundException;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.items.ItemRegistryChangeListener;
import org.openhab.core.items.StateChangeListener;
import org.openhab.core.items.TimeSeriesListener;
import org.openhab.core.persistence.FilterCriteria;
import org.openhab.core.persistence.HistoricItem;
import org.openhab.core.persistence.ModifiablePersistenceService;
import org.openhab.core.persistence.PersistedItem;
import org.openhab.core.persistence.PersistenceItemConfiguration;
import org.openhab.core.persistence.PersistenceManager;
import org.openhab.core.persistence.PersistenceService;
import org.openhab.core.persistence.QueryablePersistenceService;
import org.openhab.core.persistence.config.PersistenceAllConfig;
import org.openhab.core.persistence.config.PersistenceConfig;
import org.openhab.core.persistence.config.PersistenceGroupConfig;
import org.openhab.core.persistence.config.PersistenceGroupExcludeConfig;
import org.openhab.core.persistence.config.PersistenceItemConfig;
import org.openhab.core.persistence.config.PersistenceItemExcludeConfig;
import org.openhab.core.persistence.registry.PersistenceServiceConfiguration;
import org.openhab.core.persistence.registry.PersistenceServiceConfigurationRegistry;
import org.openhab.core.persistence.registry.PersistenceServiceConfigurationRegistryChangeListener;
import org.openhab.core.persistence.strategy.PersistenceCronStrategy;
import org.openhab.core.persistence.strategy.PersistenceStrategy;
import org.openhab.core.scheduler.CronScheduler;
import org.openhab.core.scheduler.ScheduledCompletableFuture;
import org.openhab.core.scheduler.Scheduler;
import org.openhab.core.service.ReadyMarker;
import org.openhab.core.service.ReadyMarkerFilter;
import org.openhab.core.service.ReadyService;
import org.openhab.core.service.ReadyService.ReadyTracker;
import org.openhab.core.service.StartLevelService;
import org.openhab.core.types.State;
import org.openhab.core.types.TimeSeries;
import org.openhab.core.types.UnDefType;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * This class implements a persistence manager to manage all persistence services etc.
 *
 * @author Kai Kreuzer - Initial contribution
 * @author Markus Rathgeb - Separation of persistence core and model, drop Quartz usage.
 * @author Jan N. Klug - Refactored to use service configuration registry
 * @author Jan N. Klug - Added time series support
 * @author Mark Herwege - Added restoring lastState, lastStateChange and lastStateUpdate
 * @author Mark Herwege - Make default strategy to be only a configuration suggestion
 * @author Mark Herwege - Fix and enhance handling of time series and external persistence updates
 * @author Michael Weger - Retry failed forecast queries
 * @author Bernd Weymann - Store time series in a single service call
 * @author Bernd Weymann - Keep the forecast job chain when time series are replaced
 */
@Component(immediate = true, service = PersistenceManager.class)
@NonNullByDefault
public class PersistenceManagerImpl implements ItemRegistryChangeListener, StateChangeListener, ReadyTracker,
        PersistenceServiceConfigurationRegistryChangeListener, TimeSeriesListener, PersistenceManager {
    private static final String PERSISTENCE_SOURCE = "org.openhab.core.persistence";
    private static final Duration FORECAST_RETRY_INITIAL_DELAY = Duration.ofSeconds(30);
    private static final Duration FORECAST_RETRY_MAX_DELAY = Duration.ofMinutes(10);

    private final Logger logger = LoggerFactory.getLogger(PersistenceManagerImpl.class);

    private final ReadyMarker marker = new ReadyMarker("persistence", "restore");

    // the scheduler used for timer events
    private final CronScheduler cronScheduler;
    private final Scheduler scheduler;
    private final ItemRegistry itemRegistry;
    private final SafeCaller safeCaller;
    private final ReadyService readyService;
    private final PersistenceServiceConfigurationRegistry persistenceServiceConfigurationRegistry;
    private final Clock clock;

    private volatile boolean started = false;

    private final Map<String, PersistenceServiceContainer> persistenceServiceContainers = new ConcurrentHashMap<>();

    @Activate
    public PersistenceManagerImpl(final @Reference CronScheduler cronScheduler, final @Reference Scheduler scheduler,
            final @Reference ItemRegistry itemRegistry, final @Reference SafeCaller safeCaller,
            final @Reference ReadyService readyService,
            final @Reference PersistenceServiceConfigurationRegistry persistenceServiceConfigurationRegistry) {
        this(cronScheduler, scheduler, itemRegistry, safeCaller, readyService, persistenceServiceConfigurationRegistry,
                Clock.systemDefaultZone());
    }

    PersistenceManagerImpl(CronScheduler cronScheduler, Scheduler scheduler, ItemRegistry itemRegistry,
            SafeCaller safeCaller, ReadyService readyService,
            PersistenceServiceConfigurationRegistry persistenceServiceConfigurationRegistry, Clock clock) {
        this.cronScheduler = cronScheduler;
        this.scheduler = scheduler;
        this.itemRegistry = itemRegistry;
        this.safeCaller = safeCaller;
        this.readyService = readyService;
        this.persistenceServiceConfigurationRegistry = persistenceServiceConfigurationRegistry;
        this.clock = clock;

        persistenceServiceConfigurationRegistry.addRegistryChangeListener(this);
        readyService.registerTracker(this, new ReadyMarkerFilter().withType(StartLevelService.STARTLEVEL_MARKER_TYPE)
                .withIdentifier(Integer.toString(StartLevelService.STARTLEVEL_MODEL)));
    }

    @Deactivate
    protected void deactivate() {
        itemRegistry.removeRegistryChangeListener(this);
        persistenceServiceConfigurationRegistry.removeRegistryChangeListener(this);
        started = false;

        persistenceServiceContainers.values().forEach(PersistenceServiceContainer::cancelPersistJobs);
        persistenceServiceContainers.values().forEach(PersistenceServiceContainer::cancelForecastJobs);

        // remove item state change listeners
        itemRegistry.stream().filter(GenericItem.class::isInstance)
                .forEach(item -> ((GenericItem) item).removeStateChangeListener(this));
    }

    @Reference(cardinality = ReferenceCardinality.MULTIPLE, policy = ReferencePolicy.DYNAMIC)
    protected void addPersistenceService(PersistenceService persistenceService) {
        String serviceId = persistenceService.getId();
        logger.debug("Initializing {} persistence service.", serviceId);
        PersistenceServiceContainer container = new PersistenceServiceContainer(persistenceService,
                persistenceServiceConfigurationRegistry.get(serviceId));

        PersistenceServiceContainer oldContainer = persistenceServiceContainers.put(serviceId, container);

        if (oldContainer != null) { // cancel all jobs if the persistence service is set and an old configuration is
                                    // already present
            oldContainer.cancelPersistJobs();
            oldContainer.cancelForecastJobs();
        }

        if (started) {
            startEventHandling(container);
        }
    }

    protected void removePersistenceService(PersistenceService persistenceService) {
        PersistenceServiceContainer container = persistenceServiceContainers.remove(persistenceService.getId());
        if (container != null) {
            container.cancelPersistJobs();
            container.cancelForecastJobs();
        }
    }

    /**
     * Calls all persistence services which use change or update policy for the given item
     *
     * @param item the item to persist
     * @param changed true, if it has the change strategy, false otherwise
     */
    private void handleStateEvent(Item item, boolean changed) {
        PersistenceStrategy changeStrategy = changed ? PersistenceStrategy.Globals.CHANGE
                : PersistenceStrategy.Globals.UPDATE;

        persistenceServiceContainers.values().forEach(container -> storeItem(container, item, changeStrategy));
    }

    private void storeItem(PersistenceServiceContainer container, Item item, PersistenceStrategy changeStrategy) {
        container.getMatchingConfigurations(changeStrategy).filter(itemConfig -> appliesToItem(itemConfig, item))
                .filter(itemConfig -> itemConfig.filters().stream().allMatch(filter -> filter.apply(item)))
                .forEach(itemConfig -> {
                    itemConfig.filters().forEach(filter -> filter.persisted(item));
                    container.getPersistenceService().store(item, container.getAlias(item));
                });
    }

    /**
     * Checks if a given persistence configuration entry is relevant for an item
     *
     * @param itemConfig the persistence configuration entry
     * @param item to check if the configuration applies to
     * @return true, if the configuration applies to the item
     */
    private boolean appliesToItem(PersistenceItemConfiguration itemConfig, Item item) {
        boolean applies = false;
        for (PersistenceConfig itemCfg : itemConfig.items()) {
            if (itemCfg instanceof PersistenceAllConfig) {
                applies = true;
            } else if (itemCfg instanceof PersistenceItemConfig persistenceItemConfig) {
                if (item.getName().equals(persistenceItemConfig.getItem())) {
                    applies = true;
                }
            } else if (itemCfg instanceof PersistenceItemExcludeConfig persistenceItemExcludeConfig) {
                if (item.getName().equals(persistenceItemExcludeConfig.getItem())) {
                    return false;
                }
            } else if (itemCfg instanceof PersistenceGroupConfig persistenceGroupConfig) {
                try {
                    Item gItem = itemRegistry.getItem(persistenceGroupConfig.getGroup());
                    if (gItem instanceof GroupItem gItem2 && gItem2.getAllStateMembers().contains(item)) {
                        applies = true;
                    }
                } catch (ItemNotFoundException e) {
                    // do nothing
                }
            } else if (itemCfg instanceof PersistenceGroupExcludeConfig persistenceGroupExcludeConfig) {
                try {
                    Item gItem = itemRegistry.getItem(persistenceGroupExcludeConfig.getGroup());
                    if (gItem instanceof GroupItem gItem2 && gItem2.getAllStateMembers().contains(item)) {
                        return false;
                    }
                } catch (ItemNotFoundException e) {
                    // do nothing
                }
            }
        }
        return applies;
    }

    /**
     * Retrieves all items for which the persistence configuration applies to.
     *
     * @param config the persistence configuration entry
     * @return all items that this configuration applies to
     */
    private Iterable<Item> getAllItems(PersistenceItemConfiguration config) {
        Set<Item> items = new HashSet<>();
        Set<Item> excludeItems = new HashSet<>();
        for (Object itemCfg : config.items()) {
            if (itemCfg instanceof PersistenceAllConfig) {
                items.addAll(itemRegistry.getItems());
            } else if (itemCfg instanceof PersistenceItemConfig persistenceItemConfig) {
                String itemName = persistenceItemConfig.getItem();
                try {
                    items.add(itemRegistry.getItem(itemName));
                } catch (ItemNotFoundException e) {
                    logger.debug("Item '{}' does not exist.", itemName);
                }
            } else if (itemCfg instanceof PersistenceGroupConfig persistenceGroupConfig) {
                String groupName = persistenceGroupConfig.getGroup();
                try {
                    Item gItem = itemRegistry.getItem(groupName);
                    if (gItem instanceof GroupItem groupItem) {
                        items.addAll(groupItem.getAllStateMembers());
                    }
                } catch (ItemNotFoundException e) {
                    logger.debug("Item group '{}' does not exist.", groupName);
                }
            } else if (itemCfg instanceof PersistenceItemExcludeConfig persistenceItemConfig) {
                String itemName = persistenceItemConfig.getItem();
                try {
                    excludeItems.add(itemRegistry.getItem(itemName));
                } catch (ItemNotFoundException e) {
                    logger.debug("Item '{}' does not exist.", itemName);
                }
            } else if (itemCfg instanceof PersistenceGroupExcludeConfig persistenceGroupConfig) {
                String groupName = persistenceGroupConfig.getGroup();
                try {
                    Item gItem = itemRegistry.getItem(groupName);
                    if (gItem instanceof GroupItem groupItem) {
                        excludeItems.addAll(groupItem.getAllStateMembers());
                    }
                } catch (ItemNotFoundException e) {
                    logger.debug("Item group '{}' does not exist.", groupName);
                }
            }
        }
        items.removeAll(excludeItems);
        return items;
    }

    private void startEventHandling(PersistenceServiceContainer serviceContainer) {
        serviceContainer.restoreStatesAndScheduleForecastJobs();
        serviceContainer.schedulePersistJobs();
    }

    // ItemStateChangeListener methods

    @Override
    public void allItemsChanged(Collection<String> oldItemNames) {
        addPersistenceListeners(oldItemNames);
        addToPersistenceServiceContainer(oldItemNames);
    }

    public void addPersistenceListeners(Collection<String> oldItemNames) {
        itemRegistry.getItems().forEach(this::addItemToPersistenceListeners);
    }

    public void addToPersistenceServiceContainer(Collection<String> oldItemNames) {
        itemRegistry.getItems().forEach(this::addItemToPersistenceServiceContainer);
    }

    @Override
    public void added(Item item) {
        addItemToPersistenceListeners(item);
        addItemToPersistenceServiceContainer(item);
    }

    public void addItemToPersistenceServiceContainer(Item item) {
        persistenceServiceContainers.values().forEach(container -> container.addItem(item));
    }

    public void addItemToPersistenceListeners(Item item) {
        if (item instanceof GenericItem genericItem) {
            genericItem.addStateChangeListener(this);
            genericItem.addTimeSeriesListener(this);
        }
    }

    @Override
    public void removed(Item item) {
        persistenceServiceContainers.values().forEach(container -> container.removeItem(item.getName()));
        if (item instanceof GenericItem genericItem) {
            genericItem.removeStateChangeListener(this);
            genericItem.removeTimeSeriesListener(this);
        }
    }

    @Override
    public void updated(Item oldItem, Item item) {
        removed(oldItem);
        added(item);
    }

    @Override
    public void stateChanged(Item item, State oldState, State newState) {
        handleStateEvent(item, true);
    }

    @Override
    public void stateUpdated(Item item, State state) {
        handleStateEvent(item, false);
    }

    @Override
    public void timeSeriesUpdated(Item item, TimeSeries timeSeries) {
        if (timeSeries.size() == 0) {
            // discard empty time series
            return;
        }
        persistenceServiceContainers.values().stream()
                .filter(container -> container.persistenceService instanceof ModifiablePersistenceService && Stream
                        .concat(container.getMatchingConfigurations(UPDATE),
                                container.getMatchingConfigurations(FORECAST))
                        .anyMatch(itemConfig -> appliesToItem(itemConfig, item)))
                .forEach(container -> {
                    ModifiablePersistenceService service = (ModifiablePersistenceService) container
                            .getPersistenceService();
                    long generation = container.forecastGeneration;
                    // cancel before the service call, otherwise the job can fire with a superseded value while the
                    // range is rewritten
                    ForecastUpdate begin = container.markForecastUpdate(item, timeSeries);
                    boolean stored = false;
                    try {
                        service.store(item, timeSeries, container.getAlias(item));
                        stored = true;
                    } catch (RuntimeException e) {
                        logger.warn("Failed to store time series for item '{}' in persistence service '{}': {}",
                                item.getName(), service.getId(), e.getMessage());
                        logger.debug("Failure details:", e);
                    }
                    // a forecast that was scheduled during the service call may be replaced as well
                    ForecastUpdate end = container.markForecastUpdate(item, timeSeries);
                    Instant now = clock.instant();
                    // update item states in the future
                    // the time series only reflects the persisted data if it was stored completely and without
                    // interference from another update of the same item
                    boolean consistent = stored && end.itemGeneration == begin.itemGeneration + 1;
                    Optional<TimeSeries.Entry> nextEntry = consistent
                            ? timeSeries.getStates().filter(s -> s.timestamp().isAfter(now)).findFirst()
                            : Optional.empty();
                    if (nextEntry.isPresent()) {
                        TimeSeries.Entry entry = nextEntry.get();
                        consistent = container.scheduleForecastIfEarlier(item, entry.timestamp(), entry.state(), now,
                                end.itemGeneration);
                    }
                    ForecastJob cancelledJob = end.cancelledJob != null ? end.cancelledJob : begin.cancelledJob;
                    // it is unknown whether a forecast that was cancelled at the end was persisted before or after the
                    // range was replaced
                    if (!consistent || end.cancelledJob != null || (cancelledJob != null && nextEntry.isEmpty())) {
                        container.recoverForecast(item, stored ? null : cancelledJob, generation);
                    }
                    if (!stored) {
                        return;
                    }
                    // update current item state if last entry in the past in time series is after last update
                    // of item
                    timeSeries.getStates().filter(s -> s.timestamp().isBefore(now))
                            .max(Comparator.comparing(TimeSeries.Entry::timestamp)).ifPresent(s -> {
                                ZonedDateTime lastStateUpdate = item.getLastStateUpdate();
                                ZonedDateTime timestamp = s.timestamp().atZone(ZoneId.systemDefault());
                                if (lastStateUpdate == null || timestamp.isAfter(lastStateUpdate)) {
                                    container.restoreItemStateFromTimeSeriesEntry(item, timestamp, s.state());
                                }
                            });
                });
    }

    @Override
    public void onReadyMarkerAdded(ReadyMarker readyMarker) {
        ExecutorService scheduler = Executors.newSingleThreadExecutor(new NamedThreadFactory("persistenceManager"));
        scheduler.submit(() -> {
            allItemsChanged(Set.of());
            persistenceServiceContainers.values().forEach(this::startEventHandling);
            started = true;
            readyService.markReady(marker);
            itemRegistry.addRegistryChangeListener(this);
        });
        scheduler.shutdown();
    }

    @Override
    public void onReadyMarkerRemoved(ReadyMarker readyMarker) {
        readyService.unmarkReady(marker);
    }

    @Override
    public void added(PersistenceServiceConfiguration element) {
        PersistenceServiceContainer container = persistenceServiceContainers.get(element.getUID());
        if (container != null) {
            container.setConfiguration(element);
            if (started) {
                startEventHandling(container);
            }
        }
    }

    @Override
    public void removed(PersistenceServiceConfiguration element) {
        PersistenceServiceContainer container = persistenceServiceContainers.get(element.getUID());
        if (container != null) {
            container.setConfiguration(null);
            if (started) {
                startEventHandling(container);
            }
        }
    }

    @Override
    public void updated(PersistenceServiceConfiguration oldElement, PersistenceServiceConfiguration element) {
        // no need to remove before, configuration is overwritten if possible
        added(element);
    }

    @Override
    public void handleExternalPersistenceDataChange(PersistenceService persistenceService, Item item) {
        if (!(persistenceService instanceof QueryablePersistenceService)) {
            return;
        }
        persistenceServiceContainers.values().stream()
                .filter(container -> container.persistenceService.equals(persistenceService) && Stream
                        .concat(container.getMatchingConfigurations(UPDATE),
                                Stream.concat(container.getMatchingConfigurations(CHANGE),
                                        container.getMatchingConfigurations(FORECAST)))
                        .distinct().anyMatch(itemConf -> appliesToItem(itemConf, item)))
                .forEach(container -> {
                    container.restoreItemStateFromPersistenceUpdate(item);
                    container.scheduleNextPersistedForecastForItem(item);
                });
    }

    private void storeInOtherServices(PersistenceService persistenceService, Item item, State oldState) {
        boolean changed = !item.getState().equals(oldState);
        persistenceServiceContainers.values().stream()
                .filter(container -> !container.persistenceService.equals(persistenceService)).forEach(container -> {
                    if (changed) {
                        storeItem(container, item, PersistenceStrategy.Globals.CHANGE);
                    }
                    storeItem(container, item, PersistenceStrategy.Globals.UPDATE);
                });
    }

    /**
     * A pending retry of a failed forecast query. Retries are compared by instance, so that an outdated retry can
     * neither replace nor end a newer one for the same item.
     */
    private static final class ForecastRetry {
        private @Nullable ScheduledCompletableFuture<?> job;

        private void cancel() {
            ScheduledCompletableFuture<?> job = this.job;
            if (job != null) {
                // no interruption, as this may be called from the retry job itself
                job.cancel(false);
            }
        }
    }

    /**
     * A scheduled forecast. Cancelling the scheduled job alone does not stop a callback that is already queued, so the
     * callback has to claim the forecast before it applies it. A claimed forecast can no longer be cancelled.
     */
    private static final class ForecastJob {
        private final Instant time;
        private @Nullable ScheduledCompletableFuture<?> job;
        private boolean claimed;
        private boolean cancelled;

        private ForecastJob(Instant time) {
            this.time = time;
        }

        private synchronized boolean claim() {
            claimed = !cancelled;
            return claimed;
        }

        private void setJob(ScheduledCompletableFuture<?> job) {
            synchronized (this) {
                this.job = job;
                if (!cancelled) {
                    return;
                }
            }
            job.cancel(true);
        }

        private void cancel() {
            ScheduledCompletableFuture<?> job;
            synchronized (this) {
                if (claimed) {
                    return;
                }
                cancelled = true;
                job = this.job;
            }
            if (job != null) {
                job.cancel(true);
            }
        }
    }

    /**
     * The beginning or the end of an update of persisted data.
     *
     * @param itemGeneration the number of the update mark, consecutive if no other update interferes
     * @param cancelledJob the forecast that was cancelled because it is replaced
     */
    private record ForecastUpdate(long itemGeneration, @Nullable ForecastJob cancelledJob) {
    }

    private class PersistenceServiceContainer {
        private final PersistenceService persistenceService;
        private final Set<ScheduledCompletableFuture<?>> persistJobs = new HashSet<>();
        private final Map<String, ForecastJob> forecastJobs = new ConcurrentHashMap<>();
        private final Map<String, ForecastRetry> forecastRetries = new ConcurrentHashMap<>();
        // incremented under the forecastJobs lock whenever the forecast jobs are cancelled, so that queries that
        // started before can neither register a retry nor schedule a forecast
        private volatile long forecastGeneration;
        // incremented under the forecastJobs lock at the beginning and at the end of each update of persisted data of
        // the
        // item, so that concurrent updates are detected and queries that started before are repeated
        private final Map<String, Long> itemGenerations = new ConcurrentHashMap<>();
        private final Map<PersistenceStrategy, Collection<PersistenceItemConfiguration>> strategyCache = new ConcurrentHashMap<>();

        private PersistenceServiceConfiguration configuration;

        public PersistenceServiceContainer(PersistenceService persistenceService,
                @Nullable PersistenceServiceConfiguration configuration) {
            this.persistenceService = persistenceService;
            this.configuration = Objects.requireNonNullElseGet(configuration, this::getEmptyConfig);
        }

        public PersistenceService getPersistenceService() {
            return persistenceService;
        }

        /**
         * Set a new configuration for this persistence service (also cancels all cron jobs)
         *
         * @param configuration the new {@link PersistenceServiceConfiguration}, if {@code null} all configuration will
         *            be removed
         */
        public void setConfiguration(@Nullable PersistenceServiceConfiguration configuration) {
            cancelPersistJobs();
            cancelForecastJobs();
            this.configuration = Objects.requireNonNullElseGet(configuration, this::getEmptyConfig);
            strategyCache.clear();
        }

        /**
         * Get all item configurations from this service that match a certain strategy
         *
         * @param strategy the {@link PersistenceStrategy} to look for
         * @return a {@link Stream<PersistenceItemConfiguration>} of the result
         */
        public Stream<PersistenceItemConfiguration> getMatchingConfigurations(PersistenceStrategy strategy) {
            return Objects.requireNonNull(strategyCache.computeIfAbsent(strategy, s -> {
                return configuration.getConfigs().stream()
                        .filter(itemConfig -> itemConfig.strategies().contains(strategy)).toList();
            })).stream();
        }

        public @Nullable String getAlias(Item item) {
            return configuration.getAliases().get(item.getName());
        }

        private PersistenceServiceConfiguration getEmptyConfig() {
            return new PersistenceServiceConfiguration(persistenceService.getId(), List.of(), Map.of(), List.of(),
                    List.of());
        }

        /**
         * Cancel all scheduled cron jobs / strategies for this service
         */
        public void cancelPersistJobs() {
            synchronized (persistJobs) {
                persistJobs.forEach(job -> job.cancel(true));
                persistJobs.clear();
            }
            logger.debug("Removed scheduled cron jobs for persistence service '{}'", configuration.getUID());
        }

        public void cancelForecastJobs() {
            synchronized (forecastJobs) {
                forecastJobs.values().forEach(ForecastJob::cancel);
                forecastJobs.clear();
                forecastRetries.values().forEach(ForecastRetry::cancel);
                forecastRetries.clear();
                forecastGeneration++;
            }
            logger.debug("Removed scheduled forecast jobs for persistence service '{}'", configuration.getUID());
        }

        /**
         * Schedule all necessary cron jobs / strategies for this service
         */
        public void schedulePersistJobs() {
            configuration.getStrategies().stream().filter(PersistenceCronStrategy.class::isInstance)
                    .forEach(strategy -> {
                        PersistenceCronStrategy cronStrategy = (PersistenceCronStrategy) strategy;
                        String cronExpression = cronStrategy.getCronExpression();
                        List<PersistenceItemConfiguration> itemConfigs = getMatchingConfigurations(strategy).toList();
                        persistJobs.add(cronScheduler.schedule(() -> persistJob(itemConfigs), cronExpression));

                        logger.debug("Scheduled strategy {} with cron expression {} for service {}",
                                cronStrategy.getName(), cronExpression, configuration.getUID());

                    });
        }

        public void restoreStatesAndScheduleForecastJobs() {
            itemRegistry.getItems().forEach(this::addItem);
        }

        public void addItem(Item item) {
            if (persistenceService instanceof QueryablePersistenceService) {
                if (UnDefType.NULL.equals(item.getState())
                        && (getMatchingConfigurations(RESTORE)
                                .anyMatch(configuration -> appliesToItem(configuration, item)))
                        || getMatchingConfigurations(FORECAST)
                                .anyMatch(configuration -> appliesToItem(configuration, item))) {
                    restoreItemStateOnStartup(item);
                }
                if (getMatchingConfigurations(FORECAST).anyMatch(configuration -> appliesToItem(configuration, item))) {
                    scheduleNextPersistedForecastForItem(item);
                }
            }
        }

        /**
         * Marks the beginning or the end of an update of persisted data. Invalidates running forecast queries of the
         * item. If data is replaced, the forecast job of the item is cancelled if it is scheduled within the range of
         * the time series, including the boundaries.
         */
        public ForecastUpdate markForecastUpdate(Item item, TimeSeries timeSeries) {
            String itemName = item.getName();
            long itemGeneration;
            ForecastJob forecastJob;
            synchronized (forecastJobs) {
                itemGeneration = getItemGeneration(itemName) + 1;
                itemGenerations.put(itemName, itemGeneration);
                forecastJob = forecastJobs.get(itemName);
                if (forecastJob == null || timeSeries.getPolicy() != TimeSeries.Policy.REPLACE
                        || forecastJob.time.isBefore(timeSeries.getBegin())
                        || forecastJob.time.isAfter(timeSeries.getEnd())) {
                    return new ForecastUpdate(itemGeneration, null);
                }
                forecastJobs.remove(itemName);
            }
            forecastJob.cancel();
            return new ForecastUpdate(itemGeneration, forecastJob);
        }

        private long getItemGeneration(String itemName) {
            Long itemGeneration = itemGenerations.get(itemName);
            return itemGeneration == null ? 0 : itemGeneration;
        }

        /**
         * Continues the forecast job chain from the persisted data if it cannot be derived from a time series. The
         * persisted data is queried in a scheduler thread to not block the caller.
         *
         * @param cancelledJob a cancelled forecast that may still be persisted
         * @param generation the {@link #forecastGeneration} before the update
         */
        public void recoverForecast(Item item, @Nullable ForecastJob cancelledJob, long generation) {
            scheduler.at(() -> {
                if (generation != forecastGeneration) {
                    return;
                }
                scheduleNextPersistedForecastForItem(item, Instant.EPOCH, generation, null,
                        FORECAST_RETRY_INITIAL_DELAY);
                if (cancelledJob != null && !cancelledJob.time.isAfter(clock.instant())) {
                    // the cancelled forecast became due in the meantime
                    restoreItemStateFromPersistenceUpdate(item);
                }
            }, clock.instant());
        }

        public void removeItem(String itemName) {
            ForecastJob job = forecastJobs.remove(itemName);
            if (job != null) {
                job.cancel();
            }
            synchronized (forecastJobs) {
                ForecastRetry retry = forecastRetries.remove(itemName);
                if (retry != null) {
                    retry.cancel();
                }
            }
        }

        private @Nullable PersistedItem getPersistedItem(Item item) {
            QueryablePersistenceService queryService = (QueryablePersistenceService) persistenceService;
            String alias = getAlias(item);

            PersistedItem persistedItem = safeCaller.create(queryService, QueryablePersistenceService.class)
                    .onTimeout(
                            () -> logger.warn("Querying persistence service '{}' to restore '{}' takes more than {}ms.",
                                    queryService.getId(), item.getName(), SafeCaller.DEFAULT_TIMEOUT))
                    .onException(e -> logger.error(
                            "Exception occurred while querying persistence service '{}' to restore '{}': {}",
                            queryService.getId(), item.getName(), e.getMessage(), e))
                    .build().persistedItem(item.getName(), alias);
            return persistedItem;
        }

        /**
         * Schedules the forecast unless an earlier one is pending.
         *
         * @return {@code false} if the persisted data has been updated since the given generation
         */
        public boolean scheduleForecastIfEarlier(Item item, Instant time, State state, Instant now,
                long itemGeneration) {
            ForecastJob job = new ForecastJob(time);
            ForecastJob oldJob;
            synchronized (forecastJobs) {
                if (itemGeneration != getItemGeneration(item.getName())) {
                    return false;
                }
                oldJob = forecastJobs.get(item.getName());
                if (oldJob != null) {
                    if (!oldJob.time.isAfter(now)) {
                        // job is overdue but still queued, it may miss this time series. Unregister it without
                        // cancelling to make sure the new forecast is scheduled
                        oldJob = null;
                    } else if (oldJob.time.isBefore(time)) {
                        return true;
                    }
                }
                forecastJobs.put(item.getName(), job);
            }
            startForecastJob(item, state, job, oldJob);
            return true;
        }

        /**
         * Starts a registered forecast job. Must not be called while holding the forecastJobs lock.
         */
        private void startForecastJob(Item item, State state, ForecastJob job, @Nullable ForecastJob oldJob) {
            if (oldJob != null) {
                oldJob.cancel();
            }
            job.setJob(scheduler.at(() -> applyForecast(item, state, job), job.time));
            logger.trace("Scheduled forecasted value for {} at {}", item.getName(), job.time);
        }

        private void applyForecast(Item item, State state, ForecastJob job) {
            long generation;
            synchronized (forecastJobs) {
                if (!job.claim()) {
                    return;
                }
                forecastJobs.remove(item.getName(), job);
                generation = forecastGeneration;
            }
            try {
                restoreItemStateFromTimeSeriesEntry(item, job.time.atZone(ZoneId.systemDefault()), state);
            } catch (RuntimeException e) {
                logger.warn("Failed to apply forecasted value for item '{}': {}", item.getName(), e.getMessage());
                logger.debug("Failure details:", e);
            }
            // the job may run slightly early, do not find the same forecast again
            scheduleNextPersistedForecastForItem(item, job.time, generation, null, FORECAST_RETRY_INITIAL_DELAY);
        }

        public void scheduleNextPersistedForecastForItem(Item item) {
            scheduleNextPersistedForecastForItem(item, Instant.EPOCH, forecastGeneration, null,
                    FORECAST_RETRY_INITIAL_DELAY);
        }

        /**
         * Queries the next forecast of the item and schedules it, or retries the query if it fails.
         *
         * @param previous the time of the previous forecast, only later forecasts are considered
         * @param generation the {@link #forecastGeneration} when the first query of this item was started
         * @param retry the retry that runs this query, or {@code null} if it is not a retry
         * @param retryDelay the delay of the next retry if this query fails
         */
        private void scheduleNextPersistedForecastForItem(Item item, Instant previous, long generation,
                @Nullable ForecastRetry retry, Duration retryDelay) {
            if (!(item instanceof GenericItem)) {
                return;
            }
            String itemName = item.getName();
            while (true) {
                long itemGeneration;
                ForecastJob pendingJob;
                synchronized (forecastJobs) {
                    itemGeneration = getItemGeneration(itemName);
                    pendingJob = forecastJobs.get(itemName);
                }
                Instant now = clock.instant();
                Instant begin = previous.isAfter(now) ? previous : now;
                Iterable<HistoricItem> historicItems = queryForecast(item, begin);
                if (historicItems == null) {
                    // in case of an exception or timeout, the safe caller returns null
                    scheduleForecastRetry(item, generation, retry, retryDelay);
                    return;
                }
                HistoricItem nextForecast = null;
                for (HistoricItem next : historicItems) {
                    if (next.getInstant().isAfter(begin)) {
                        nextForecast = next;
                        break;
                    }
                }
                ForecastJob job;
                ForecastJob oldJob;
                synchronized (forecastJobs) {
                    // the forecast jobs or this retry have been cancelled while querying
                    if (generation != forecastGeneration
                            || (retry != null && !retry.equals(forecastRetries.get(itemName)))) {
                        return;
                    }
                    if (itemGeneration != getItemGeneration(itemName)) {
                        // the persisted data has been updated while querying
                        continue;
                    }
                    if (retry != null) {
                        forecastRetries.remove(itemName, retry);
                    }
                    if (nextForecast == null) {
                        return;
                    }
                    oldJob = forecastJobs.get(itemName);
                    if (oldJob != null && !oldJob.equals(pendingJob)
                            && !oldJob.time.isAfter(nextForecast.getInstant())) {
                        // an earlier forecast has been scheduled while querying
                        return;
                    }
                    job = new ForecastJob(nextForecast.getInstant());
                    forecastJobs.put(itemName, job);
                }
                startForecastJob(item, nextForecast.getState(), job, oldJob);
                return;
            }
        }

        private @Nullable Iterable<HistoricItem> queryForecast(Item item, Instant begin) {
            QueryablePersistenceService queryService = (QueryablePersistenceService) persistenceService;
            FilterCriteria filter = new FilterCriteria().setItemName(item.getName())
                    .setBeginDate(begin.atZone(ZoneId.systemDefault())).setOrdering(ASCENDING);
            return safeCaller.create(queryService, QueryablePersistenceService.class)
                    .onTimeout(() -> logger.warn("Querying persistence service '{}' takes more than {}ms.",
                            queryService.getId(), SafeCaller.DEFAULT_TIMEOUT))
                    .onException(e -> logger.error("Exception occurred while querying persistence service '{}': {}",
                            queryService.getId(), e.getMessage(), e))
                    .build().query(filter, getAlias(item));
        }

        /**
         * Retries a failed forecast query, as otherwise no further forecast would be scheduled for the item. Failures
         * are often transient, e.g. slow queries due to cold database caches after a restart.
         * <p>
         * Retries are kept separate from the forecast jobs, so that they neither replace a pending forecast nor prevent
         * a forecast from a time series update from being scheduled. There is at most one retry per item: a failed
         * query that is not a retry only starts one if none is pending, and a failed retry is only followed by another
         * one as long as it has not been cancelled. A pending retry is not ended by a successful query from another
         * source, it then only repeats that query once.
         * <p>
         * Retries are registered and scheduled while holding the forecastJobs lock, so that cancelling the forecast
         * jobs cannot miss a retry that is being registered.
         *
         * @param generation the {@link #forecastGeneration} when the first query of this item was started
         * @param previous the retry that failed, or {@code null} if the failed query was not a retry
         * @param delay the delay of this retry
         */
        private void scheduleForecastRetry(Item item, long generation, @Nullable ForecastRetry previous,
                Duration delay) {
            String itemName = item.getName();
            if (getMatchingConfigurations(FORECAST).noneMatch(configuration -> appliesToItem(configuration, item))) {
                if (previous != null) {
                    forecastRetries.remove(itemName, previous);
                }
                return;
            }
            Duration doubledDelay = delay.multipliedBy(2);
            Duration nextDelay = doubledDelay.compareTo(FORECAST_RETRY_MAX_DELAY) < 0 ? doubledDelay
                    : FORECAST_RETRY_MAX_DELAY;
            ForecastRetry retry = new ForecastRetry();
            synchronized (forecastJobs) {
                if (generation != forecastGeneration) {
                    return;
                }
                boolean registered = previous == null ? forecastRetries.putIfAbsent(itemName, retry) == null
                        : forecastRetries.replace(itemName, previous, retry);
                if (!registered) {
                    return;
                }
                retry.job = scheduler.at(() -> retryForecastQuery(itemName, generation, retry, nextDelay),
                        clock.instant().plus(delay));
            }
            logger.debug("Retrying forecast query of persistence service '{}' for item '{}' in {}s",
                    persistenceService.getId(), itemName, delay.toSeconds());
        }

        private void retryForecastQuery(String itemName, long generation, ForecastRetry retry, Duration nextDelay) {
            // look up the item, as it may have been updated or removed since the retry has been scheduled
            Item item = itemRegistry.get(itemName);
            if (item == null) {
                forecastRetries.remove(itemName, retry);
                return;
            }
            scheduleNextPersistedForecastForItem(item, Instant.EPOCH, generation, retry, nextDelay);
        }

        private void restoreItemStateOnStartup(Item item) {
            PersistedItem persistedItem = getPersistedItem(item);
            if (persistedItem == null) {
                // in case of an exception or timeout, the safe caller returns null
                return;
            }

            PersistedItem newItemState = itemState(item, persistedItem);
            if (newItemState == null) {
                return;
            }

            GenericItem genericItem = (GenericItem) item;
            genericItem.removeStateChangeListener(PersistenceManagerImpl.this);
            try {
                genericItem.setState(newItemState.getState(), newItemState.getLastState(), newItemState.getTimestamp(),
                        newItemState.getLastStateChange(), PERSISTENCE_SOURCE);
            } finally {
                genericItem.addStateChangeListener(PersistenceManagerImpl.this);
            }
            if (logger.isDebugEnabled()) {
                logger.debug("Restored item state from '{}' for item '{}' -> '{}'",
                        DateTimeFormatter.ISO_ZONED_DATE_TIME.format(persistedItem.getTimestamp()), item.getName(),
                        persistedItem.getState());
            }
        }

        private void restoreItemStateFromTimeSeriesEntry(Item item, ZonedDateTime timestamp, State state) {
            PersistedItem persistedItem = new PersistedItem() {

                @Override
                public ZonedDateTime getTimestamp() {
                    return timestamp;
                }

                @Override
                public State getState() {
                    return state;
                }

                @Override
                public String getName() {
                    return item.getName();
                }

                @Override
                public @Nullable ZonedDateTime getLastStateChange() {
                    return null;
                }

                @Override
                public @Nullable State getLastState() {
                    return null;
                }
            };
            restoreItemStateFromPersistenceUpdate(item, persistedItem);
        }

        public void restoreItemStateFromPersistenceUpdate(Item item) {
            PersistedItem persistedItem = getPersistedItem(item);
            if (persistedItem != null) {
                restoreItemStateFromPersistenceUpdate(item, persistedItem);
            }
        }

        private void restoreItemStateFromPersistenceUpdate(Item item, PersistedItem persistedItem) {
            PersistedItem newItemState = itemState(item, persistedItem);
            if (newItemState == null) {
                return;
            }

            GenericItem genericItem = (GenericItem) item;
            State oldState = item.getState();
            genericItem.removeStateChangeListener(PersistenceManagerImpl.this);
            try {
                genericItem.setState(newItemState.getState(), newItemState.getLastState(), newItemState.getTimestamp(),
                        newItemState.getLastStateChange(), PERSISTENCE_SOURCE);
                // other services with update or change strategy should persist new state
                storeInOtherServices(persistenceService, item, oldState);
            } finally {
                genericItem.addStateChangeListener(PersistenceManagerImpl.this);
            }
            if (logger.isDebugEnabled()) {
                logger.debug("Reset item state from '{}' for item '{}' -> '{}'",
                        DateTimeFormatter.ISO_ZONED_DATE_TIME.format(persistedItem.getTimestamp()), item.getName(),
                        persistedItem.getState());
            }
        }

        private @Nullable PersistedItem itemState(Item item, PersistedItem persistedItem) {
            ZonedDateTime itemLastStateUpdate = item.getLastStateUpdate();
            ZonedDateTime persistedItemTimestamp = persistedItem.getTimestamp();
            State itemState = item.getState();

            if (itemState != UnDefType.NULL && itemLastStateUpdate != null
                    && persistedItemTimestamp.isBefore(itemLastStateUpdate)) {
                return null;
            }

            State persistedItemState = persistedItem.getState();
            State persistedItemLastState = persistedItem.getLastState();
            ZonedDateTime persistedItemLastStateChange = persistedItem.getLastStateChange();
            State itemLastState = item.getLastState();
            ZonedDateTime itemLastStateChange = item.getLastStateChange();

            State state;
            ZonedDateTime lastStateUpdate = persistedItemTimestamp;
            State lastState;
            ZonedDateTime lastStateChange;

            if (itemState.equals(persistedItemState)) {
                state = itemState;
                lastState = itemLastState;
                lastStateChange = (persistedItemLastStateChange != null && itemLastStateChange != null
                        && persistedItemLastStateChange.isAfter(itemLastStateChange)) ? persistedItemLastStateChange
                                : itemLastStateChange;
            } else {
                state = persistedItemState;
                if (itemState == UnDefType.NULL || (persistedItemLastStateChange != null
                        && persistedItemLastState != null && itemLastStateUpdate != null
                        && persistedItemLastStateChange.isAfter(itemLastStateUpdate))) {
                    lastState = persistedItemLastState;
                    lastStateChange = persistedItemLastStateChange;
                } else {
                    lastState = itemState;
                    lastStateChange = persistedItemTimestamp;
                }
            }

            // Check again if item has not been updated in the mean time before commit
            itemLastStateUpdate = item.getLastStateUpdate();
            itemState = item.getState();
            if (itemState != UnDefType.NULL && itemLastStateUpdate != null
                    && persistedItemTimestamp.isBefore(itemLastStateUpdate)) {
                return null;
            }

            return new PersistedItem() {

                @Override
                public ZonedDateTime getTimestamp() {
                    return lastStateUpdate;
                }

                @Override
                public State getState() {
                    return state;
                }

                @Override
                public String getName() {
                    return item.getName();
                }

                @Override
                public @Nullable ZonedDateTime getLastStateChange() {
                    return lastStateChange;
                }

                @Override
                public @Nullable State getLastState() {
                    return lastState;
                }
            };
        }

        private void persistJob(List<PersistenceItemConfiguration> itemConfigs) {
            itemConfigs.forEach(itemConfig -> {
                for (Item item : getAllItems(itemConfig)) {
                    if (itemConfig.filters().stream().allMatch(filter -> filter.apply(item))) {
                        long startTime = System.nanoTime();
                        itemConfig.filters().forEach(filter -> filter.persisted(item));
                        persistenceService.store(item, getAlias(item));
                        logger.trace("Storing item '{}' with persistence service '{}' took {}ms", item.getName(),
                                configuration.getUID(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startTime));
                    }
                }
            });
        }
    }
}
