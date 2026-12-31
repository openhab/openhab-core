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
package org.openhab.core.thing.internal.status;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.common.ThreadPoolManager;
import org.openhab.core.common.registry.RegistryChangeListener;
import org.openhab.core.config.core.ConfigParser;
import org.openhab.core.config.core.ConfigurableService;
import org.openhab.core.events.AbstractTypedEventSubscriber;
import org.openhab.core.events.EventSubscriber;
import org.openhab.core.i18n.I18nUtil;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingRegistry;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.events.ThingStatusInfoChangedEvent;
import org.openhab.core.thing.i18n.ThingStatusInfoI18nLocalizationService;
import org.openhab.core.thing.internal.status.HistoryMetaEntity.SessionEntity;
import org.openhab.core.thing.internal.status.ThingHistoryEntity.TransitionEntity;
import org.openhab.core.thing.internal.status.ThingStatusStatisticsCalculator.CountedOutage;
import org.openhab.core.thing.internal.status.ThingStatusStatisticsCalculator.Interval;
import org.openhab.core.thing.internal.status.ThingStatusStatisticsCalculator.Result;
import org.openhab.core.thing.status.ThingStatusHistoryService;
import org.openhab.core.thing.status.ThingStatusMaintenanceWindow;
import org.openhab.core.thing.status.ThingStatusMaintenanceWindow.Occurrence;
import org.openhab.core.thing.status.ThingStatusOutage;
import org.openhab.core.thing.status.ThingStatusOutage.Cause;
import org.openhab.core.thing.status.ThingStatusStatistics;
import org.openhab.core.thing.status.ThingStatusTransition;
import org.osgi.framework.Constants;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Persists thing status transitions in the JSON storage and derives outage statistics from them.
 * <p>
 * All mutable state is guarded by {@link #lock}. Status changes are rare, so a single lock is sufficient; the lock is
 * never held while calling the thing registry or the localization service.
 *
 * @author Arne Seime - Initial contribution
 */
@Component(immediate = true, service = { EventSubscriber.class,
        ThingStatusHistoryService.class }, configurationPid = ThingStatusHistoryServiceImpl.CONFIG_PID, //
        property = Constants.SERVICE_PID + "=" + ThingStatusHistoryServiceImpl.CONFIG_PID)
@ConfigurableService(category = "system", label = "Thing Status History", description_uri = ThingStatusHistoryServiceImpl.CONFIG_URI)
@NonNullByDefault
public class ThingStatusHistoryServiceImpl extends AbstractTypedEventSubscriber<ThingStatusInfoChangedEvent>
        implements ThingStatusHistoryService, RegistryChangeListener<Thing> {

    static final String CONFIG_PID = "org.openhab.thingstatushistory";
    static final String CONFIG_URI = "system:thingstatushistory";
    static final String CONFIG_RETENTION_DAYS = "retentionDays";
    static final String CONFIG_MAX_TRANSITIONS = "maxTransitionsPerThing";
    static final int DEFAULT_RETENTION_DAYS = 30;
    static final int DEFAULT_MAX_TRANSITIONS = 100;
    private static final int MIN_MAX_TRANSITIONS = 10;

    static final String STORAGE_NAME = "org.openhab.core.thing.ThingStatusHistory";
    static final String META_STORAGE_NAME = STORAGE_NAME + ".meta";
    static final String MAINTENANCE_STORAGE_NAME = STORAGE_NAME + ".maintenance";
    private static final String META_KEY = "meta";
    private static final Duration HEARTBEAT_INTERVAL = Duration.ofHours(1);
    private static final String ONLINE = ThingStatus.ONLINE.name();

    private final Logger logger = LoggerFactory.getLogger(ThingStatusHistoryServiceImpl.class);

    private final ThingRegistry thingRegistry;
    private final ThingStatusInfoI18nLocalizationService localizationService;
    private final TimeZoneProvider timeZoneProvider;
    private final Storage<ThingHistoryEntity> storage;
    private final Storage<HistoryMetaEntity> metaStorage;
    private final Storage<MaintenanceWindowEntity> maintenanceStorage;
    private final Clock clock;
    private final ScheduledExecutorService scheduler;

    private final Object lock = new Object();
    private final Map<String, ThingHistoryEntity> entities = new HashMap<>();
    // keys of entities with changes of only the description that are not stored yet; they are stored with the next
    // heartbeat, so that bindings that put a retry counter in the description do not cause a write on every retry
    private final Set<String> unsaved = new HashSet<>();
    private final Map<String, ThingStatusMaintenanceWindow> maintenanceWindows = new HashMap<>();
    private HistoryMetaEntity meta = new HistoryMetaEntity();
    private boolean active;
    // Counts registry changes, so that pruning can tell whether its registry snapshot is still current. Guarded by
    // lock.
    private long registryChanges;
    private int retentionDays = DEFAULT_RETENTION_DAYS;
    private int maxTransitions = DEFAULT_MAX_TRANSITIONS;

    private @Nullable ScheduledFuture<?> heartbeatJob;
    private @Nullable ScheduledFuture<?> pruneJob;

    @Activate
    public ThingStatusHistoryServiceImpl(final @Reference ThingRegistry thingRegistry,
            final @Reference StorageService storageService,
            final @Reference ThingStatusInfoI18nLocalizationService localizationService,
            final @Reference TimeZoneProvider timeZoneProvider) {
        this(thingRegistry, storageService, localizationService, timeZoneProvider, Clock.systemUTC(),
                ThreadPoolManager.getScheduledPool(ThreadPoolManager.THREAD_POOL_NAME_COMMON));
    }

    ThingStatusHistoryServiceImpl(ThingRegistry thingRegistry, StorageService storageService,
            ThingStatusInfoI18nLocalizationService localizationService, TimeZoneProvider timeZoneProvider, Clock clock,
            ScheduledExecutorService scheduler) {
        super(ThingStatusInfoChangedEvent.TYPE);
        this.thingRegistry = thingRegistry;
        this.localizationService = localizationService;
        this.timeZoneProvider = timeZoneProvider;
        ClassLoader classLoader = getClass().getClassLoader();
        this.storage = storageService.getStorage(STORAGE_NAME, classLoader);
        this.metaStorage = storageService.getStorage(META_STORAGE_NAME, classLoader);
        this.maintenanceStorage = storageService.getStorage(MAINTENANCE_STORAGE_NAME, classLoader);
        this.clock = clock;
        this.scheduler = scheduler;
    }

    @Activate
    protected void activate(@Nullable Map<String, Object> config) {
        applyConfig(config);
        synchronized (lock) {
            long now = clock.millis();
            HistoryMetaEntity stored = metaStorage.get(META_KEY);
            meta = stored != null ? stored : new HistoryMetaEntity();
            if (stored == null) {
                meta.trackingStart = now;
            }
            entities.clear();
            for (String key : storage.getKeys()) {
                ThingHistoryEntity entity = storage.get(key);
                if (entity != null) {
                    entities.put(key, entity);
                }
            }

            Long previousStart = meta.currentSessionStart;
            if (previousStart != null) {
                // openHAB was not shut down cleanly; the session ended some time after the last heartbeat, but not
                // before the last status change that was recorded in it, for any Thing
                long end = previousStart;
                Long heartbeat = meta.heartbeat;
                if (heartbeat != null) {
                    end = Math.max(end, heartbeat);
                }
                for (ThingHistoryEntity entity : entities.values()) {
                    if (!entity.transitions.isEmpty()) {
                        TransitionEntity last = entity.transitions.getLast();
                        Long latestDescriptionAt = last.latestDescriptionAt;
                        long lastChange = latestDescriptionAt != null ? Math.max(last.timestamp, latestDescriptionAt)
                                : last.timestamp;
                        end = Math.max(end, Math.min(now, lastChange));
                    }
                }
                meta.sessions.add(new SessionEntity(previousStart, end));
            }
            meta.currentSessionStart = now;
            meta.heartbeat = now;
            metaStorage.put(META_KEY, meta);
            maintenanceWindows.clear();
            for (String id : maintenanceStorage.getKeys()) {
                MaintenanceWindowEntity entity = maintenanceStorage.get(id);
                ThingStatusMaintenanceWindow window = entity != null ? toWindow(id, entity) : null;
                if (window != null) {
                    maintenanceWindows.put(id, window);
                } else {
                    logger.warn("Ignoring invalid stored maintenance window '{}'", id);
                }
            }
            active = true;
        }

        thingRegistry.addRegistryChangeListener(this);
        thingRegistry.getAll().forEach(this::observe);
        // after observing, which clears the removal mark of things that are there, so that their history is kept
        prune();

        long heartbeatMillis = HEARTBEAT_INTERVAL.toMillis();
        heartbeatJob = scheduler.scheduleWithFixedDelay(this::heartbeat, heartbeatMillis, heartbeatMillis,
                TimeUnit.MILLISECONDS);
        pruneJob = scheduler.scheduleWithFixedDelay(this::prune, 1, 1, TimeUnit.DAYS);
    }

    @Modified
    protected void modified(@Nullable Map<String, Object> config) {
        applyConfig(config);
        prune();
    }

    @Deactivate
    protected void deactivate() {
        cancel(heartbeatJob);
        heartbeatJob = null;
        cancel(pruneJob);
        pruneJob = null;
        thingRegistry.removeRegistryChangeListener(this);
        synchronized (lock) {
            saveUnsavedLocked();
            active = false;
            long now = clock.millis();
            Long start = meta.currentSessionStart;
            if (start != null) {
                meta.sessions.add(new SessionEntity(start, Math.max(start, now)));
            }
            meta.currentSessionStart = null;
            meta.heartbeat = now;
            metaStorage.put(META_KEY, meta);
            entities.clear();
            unsaved.clear();
            maintenanceWindows.clear();
        }
    }

    private void applyConfig(@Nullable Map<String, Object> config) {
        Map<String, Object> properties = config != null ? config : Map.of();
        int days = ConfigParser.valueAsOrElse(properties.get(CONFIG_RETENTION_DAYS), Integer.class,
                DEFAULT_RETENTION_DAYS);
        int max = ConfigParser.valueAsOrElse(properties.get(CONFIG_MAX_TRANSITIONS), Integer.class,
                DEFAULT_MAX_TRANSITIONS);
        synchronized (lock) {
            retentionDays = Math.max(1, days);
            maxTransitions = Math.max(MIN_MAX_TRANSITIONS, max);
        }
    }

    private static void cancel(@Nullable ScheduledFuture<?> job) {
        if (job != null) {
            job.cancel(false);
        }
    }

    @Override
    protected void receiveTypedEvent(ThingStatusInfoChangedEvent event) {
        ThingUID thingUID = event.getThingUID();
        ThingStatusInfo to = event.getStatusInfo();
        // Status changes made on different threads may be delivered out of order. An event whose new status is no
        // longer the status of the thing is outdated; the change it reports is filled in by record() when the event of
        // the newer change arrives.
        Thing thing = thingRegistry.get(thingUID);
        if (thing != null && !sameStatus(thing.getStatusInfo(), to)) {
            return;
        }
        String description = to.getDescription();
        if (thing != null && description != null && I18nUtil.isConstant(description)) {
            // the event could not be translated, as the thing had no handler yet when it changed its status
            ThingStatusInfo localized = localizationService.getLocalizedThingStatusInfo(thing, null);
            if (sameStatus(localized, to)) {
                to = localized;
            }
        }
        record(thingUID.getAsString(), event.getOldStatusInfo(), to, false);
    }

    @Override
    public void added(Thing element) {
        synchronized (lock) {
            registryChanges++;
        }
        observe(element);
    }

    @Override
    public void removed(Thing element) {
        synchronized (lock) {
            registryChanges++;
            String key = element.getUID().getAsString();
            ThingHistoryEntity entity = entities.get(key);
            if (active && entity != null) {
                entity.removedAt = clock.millis();
                saveLocked(key, entity);
            }
        }
    }

    @Override
    public void updated(Thing oldElement, Thing element) {
        // the status change itself is reported through an event
    }

    /**
     * Records the current status of a thing if it differs from the last recorded one, e.g. after a restart or when
     * the thing is (re-)added.
     */
    private void observe(Thing thing) {
        ThingStatusInfo current = localizationService.getLocalizedThingStatusInfo(thing, null);
        record(thing.getUID().getAsString(), null, current, true);
    }

    private void record(String key, @Nullable ThingStatusInfo from, ThingStatusInfo to, boolean clearRemoved) {
        synchronized (lock) {
            if (!active) {
                return;
            }
            ThingHistoryEntity entity = entityLocked(key);
            boolean changed = false;
            if (clearRemoved && entity.removedAt != null) {
                entity.removedAt = null;
                changed = true;
            }
            Instant now = clock.instant();
            ThingStatusInfo last = lastStatus(entity);
            if (from != null && last != null && !sameStatus(last, from)) {
                // the change to the old status of this event was not recorded, as its event was outdated on arrival
                appendLocked(entity, last, from, now);
                last = from;
                changed = true;
            }
            if (last == null || !sameStatus(last, to)) {
                appendLocked(entity, from != null ? from : (last != null ? last : to), to, now);
                changed = true;
            } else if (!Objects.equals(last.getDescription(), to.getDescription())) {
                // keep the description the status started with, which usually tells the cause, and the latest one
                TransitionEntity transition = entity.transitions.getLast();
                transition.descriptionChanges = descriptionChanges(transition) + 1;
                transition.latestDescription = to.getDescription();
                transition.latestDescriptionAt = now.toEpochMilli();
                if (!changed) {
                    unsaved.add(key);
                }
            }
            if (changed) {
                saveLocked(key, entity);
            }
        }
    }

    private void saveLocked(String key, ThingHistoryEntity entity) {
        storage.put(key, entity);
        unsaved.remove(key);
    }

    private void saveUnsavedLocked() {
        for (String key : unsaved) {
            ThingHistoryEntity entity = entities.get(key);
            if (entity != null) {
                storage.put(key, entity);
            }
        }
        unsaved.clear();
    }

    private void appendLocked(ThingHistoryEntity entity, ThingStatusInfo from, ThingStatusInfo to, Instant now) {
        // the all-time counters cannot be corrected later, so they skip outages that start in a maintenance window,
        // even if the thing is still not online when the window ends
        if (from.getStatus() == ThingStatus.ONLINE && !inMaintenanceLocked(now)) {
            Cause cause = ThingStatusStatisticsCalculator.classifyDeparture(to);
            if (cause == Cause.OWN) {
                entity.ownOutagesTotal++;
            } else if (cause == Cause.BRIDGE) {
                entity.bridgeOutagesTotal++;
            }
        }
        entity.transitions.add(toEntity(now.toEpochMilli(), from, to));
        limitLocked(entity.transitions);
    }

    /**
     * Removes the oldest transitions beyond {@link #maxTransitions}. If the oldest remaining transition would be within
     * an outage, the transition where the outage started is kept instead of the oldest transitions within it, as the
     * outage can only be calculated from its start.
     */
    private void limitLocked(List<TransitionEntity> transitions) {
        int excess = transitions.size() - maxTransitions;
        if (excess <= 0) {
            return;
        }
        int start = outageStart(transitions, excess);
        if (start == excess) {
            transitions.subList(0, excess).clear();
        } else {
            transitions.subList(start + 1, excess + 1).clear();
            transitions.subList(0, start).clear();
        }
    }

    /**
     * @return the index of the transition where the outage that the transition at the given index lies within
     *         started, the given index if it is not within an outage, or 0 if the outage started before the first
     *         transition
     */
    private static int outageStart(List<TransitionEntity> transitions, int index) {
        int start = index;
        while (start > 0 && !ONLINE.equals(transitions.get(start).toStatus)
                && !ONLINE.equals(transitions.get(start).fromStatus)) {
            start--;
        }
        return start;
    }

    private static int descriptionChanges(TransitionEntity transition) {
        Integer changes = transition.descriptionChanges;
        return changes != null ? changes : 0;
    }

    private static boolean sameStatus(ThingStatusInfo a, ThingStatusInfo b) {
        return a.getStatus() == b.getStatus() && a.getStatusDetail() == b.getStatusDetail();
    }

    private ThingHistoryEntity entityLocked(String key) {
        ThingHistoryEntity entity = entities.get(key);
        if (entity == null) {
            entity = new ThingHistoryEntity();
            entities.put(key, entity);
        }
        return entity;
    }

    private void heartbeat() {
        synchronized (lock) {
            if (active) {
                saveUnsavedLocked();
                meta.heartbeat = clock.millis();
                metaStorage.put(META_KEY, meta);
            }
        }
    }

    private void prune() {
        final long changes;
        synchronized (lock) {
            changes = registryChanges;
        }
        // read outside the lock, which is not held while calling the registry
        Set<String> present = thingRegistry.getAll().stream().map(thing -> thing.getUID().getAsString())
                .collect(Collectors.toSet());
        synchronized (lock) {
            if (active) {
                long now = clock.millis();
                // a thing added or removed meanwhile may be missing from the snapshot, or still be in it; its mark is
                // set by the registry events, and the others are marked at the next pruning
                if (changes == registryChanges) {
                    markRemovedLocked(present, now);
                }
                pruneLocked(now);
            }
        }
    }

    /**
     * Marks the history of things that are not in the registry as removed, so that it is pruned after the retention
     * period. A thing removed while this service was not running is not reported as removed. The mark is cleared for
     * things that are in the registry, should one have been added after its history was marked.
     *
     * @param present UIDs of the things in the registry
     * @param now the current time
     */
    private void markRemovedLocked(Set<String> present, long now) {
        entities.forEach((key, entity) -> {
            boolean removed = !present.contains(key);
            if (removed != (entity.removedAt != null)) {
                entity.removedAt = removed ? now : null;
                saveLocked(key, entity);
            }
        });
    }

    private void pruneLocked(long now) {
        long cutoff = now - Duration.ofDays(retentionDays).toMillis();
        for (var iterator = entities.entrySet().iterator(); iterator.hasNext();) {
            Map.Entry<String, ThingHistoryEntity> entry = iterator.next();
            ThingHistoryEntity entity = entry.getValue();
            Long removedAt = entity.removedAt;
            if (removedAt != null && removedAt < cutoff) {
                iterator.remove();
                storage.remove(entry.getKey());
                unsaved.remove(entry.getKey());
                continue;
            }
            List<TransitionEntity> transitions = entity.transitions;
            int sizeBefore = transitions.size();
            // keep the newest transition before the cutoff, it holds the status at the start of the window
            int firstInWindow = 0;
            while (firstInWindow < transitions.size() && transitions.get(firstInWindow).timestamp < cutoff) {
                firstInWindow++;
            }
            // during an outage, also keep the transition where it started: a maintenance window that ends after the
            // cutoff moves the start of the outage into the window, which can only be calculated from there
            int keepFrom = outageStart(transitions, firstInWindow - 1);
            if (keepFrom > 0) {
                transitions.subList(0, keepFrom).clear();
            }
            limitLocked(transitions);
            if (transitions.size() != sizeBefore) {
                saveLocked(entry.getKey(), entity);
            }
        }
        boolean sessionsChanged = meta.sessions.removeIf(session -> session.end < cutoff);
        if (sessionsChanged) {
            metaStorage.put(META_KEY, meta);
        }
    }

    @Override
    public Instant getTrackingStart() {
        synchronized (lock) {
            return Instant.ofEpochMilli(meta.trackingStart);
        }
    }

    @Override
    public List<ThingStatusStatistics> getStatistics() {
        Map<String, @Nullable ThingUID> things = new HashMap<>();
        for (Thing thing : thingRegistry.getAll()) {
            things.put(thing.getUID().getAsString(), thing.getBridgeUID());
        }
        List<ThingStatusStatistics> result = new ArrayList<>();
        synchronized (lock) {
            Instant now = clock.instant();
            // the maintenance windows of all things, from the oldest recorded transition on
            Instant from = now.minus(Duration.ofDays(retentionDays));
            for (ThingHistoryEntity entity : entities.values()) {
                if (!entity.transitions.isEmpty()) {
                    Instant first = Instant.ofEpochMilli(entity.transitions.getFirst().timestamp);
                    from = first.isBefore(from) ? first : from;
                }
            }
            List<Interval> maintenance = maintenanceIntervalsLocked(from, now);
            things.forEach((key, bridgeUID) -> {
                ThingHistoryEntity entity = entities.get(key);
                if (entity != null) {
                    ThingStatusStatistics statistics = calculateLocked(new ThingUID(key), bridgeUID, entity, now,
                            maintenance);
                    if (statistics != null) {
                        result.add(statistics);
                    }
                }
            });
        }
        return result;
    }

    @Override
    public @Nullable ThingStatusStatistics getStatistics(ThingUID thingUID) {
        Thing thing = thingRegistry.get(thingUID);
        ThingUID bridgeUID = thing != null ? thing.getBridgeUID() : null;
        synchronized (lock) {
            ThingHistoryEntity entity = entities.get(thingUID.getAsString());
            return entity != null ? calculateLocked(thingUID, bridgeUID, entity, clock.instant(), null) : null;
        }
    }

    @Override
    public List<ThingStatusTransition> getTransitions(ThingUID thingUID) {
        synchronized (lock) {
            ThingHistoryEntity entity = entities.get(thingUID.getAsString());
            return entity != null ? toTransitions(entity) : List.of();
        }
    }

    @Override
    public List<ThingStatusOutage> getOutages(ThingUID thingUID) {
        synchronized (lock) {
            ThingHistoryEntity entity = entities.get(thingUID.getAsString());
            if (entity == null) {
                return List.of();
            }
            List<ThingStatusTransition> transitions = toTransitions(entity);
            Instant now = clock.instant();
            Instant windowStart = windowStartLocked(transitions, now);
            return ThingStatusStatisticsCalculator.calculate(transitions, sessionsLocked(now),
                    maintenanceIntervalsLocked(transitions, windowStart, now), windowStart, now).outages();
        }
    }

    @Override
    public void dismiss(ThingUID thingUID) {
        update(thingUID, entity -> entity.dismissedAt = clock.millis());
    }

    @Override
    public void setSilenced(ThingUID thingUID, boolean silenced) {
        update(thingUID, entity -> entity.silenced = silenced);
    }

    @Override
    public List<ThingStatusMaintenanceWindow> getMaintenanceWindows() {
        synchronized (lock) {
            return maintenanceWindows.values().stream()
                    .sorted(Comparator.comparing(ThingStatusMaintenanceWindow::label)).toList();
        }
    }

    @Override
    public void saveMaintenanceWindow(ThingStatusMaintenanceWindow window) {
        synchronized (lock) {
            if (active) {
                maintenanceWindows.put(window.id(), window);
                maintenanceStorage.put(window.id(), toEntity(window));
            }
        }
    }

    @Override
    public boolean removeMaintenanceWindow(String id) {
        synchronized (lock) {
            if (!active || maintenanceWindows.remove(id) == null) {
                return false;
            }
            maintenanceStorage.remove(id);
            return true;
        }
    }

    @Override
    public List<Occurrence> getMaintenanceOccurrences(Instant from, Instant to) {
        synchronized (lock) {
            return occurrencesLocked(from, to);
        }
    }

    private List<Occurrence> occurrencesLocked(Instant from, Instant to) {
        ZoneId zone = timeZoneProvider.getTimeZone();
        return maintenanceWindows.values().stream().flatMap(window -> window.occurrences(from, to, zone).stream())
                .sorted(Comparator.comparing(Occurrence::start)).toList();
    }

    /**
     * Maintenance windows from the first recorded transition on: a window that covers the start of an outage before
     * the retention window can move its start into the retention window.
     */
    private List<Interval> maintenanceIntervalsLocked(List<ThingStatusTransition> transitions, Instant windowStart,
            Instant to) {
        Instant from = transitions.isEmpty() || windowStart.isBefore(transitions.getFirst().timestamp()) ? windowStart
                : transitions.getFirst().timestamp();
        return maintenanceIntervalsLocked(from, to);
    }

    private List<Interval> maintenanceIntervalsLocked(Instant from, Instant to) {
        return occurrencesLocked(from, to).stream()
                .map(occurrence -> new Interval(occurrence.start(), occurrence.end())).toList();
    }

    private boolean inMaintenanceLocked(Instant now) {
        return !occurrencesLocked(now, now.plusMillis(1)).isEmpty();
    }

    private void update(ThingUID thingUID, Consumer<ThingHistoryEntity> change) {
        synchronized (lock) {
            if (!active) {
                return;
            }
            String key = thingUID.getAsString();
            ThingHistoryEntity entity = entityLocked(key);
            change.accept(entity);
            saveLocked(key, entity);
        }
    }

    /**
     * @param maintenance the maintenance windows from the first transition of the thing on, or {@code null} to look
     *            them up
     */
    private @Nullable ThingStatusStatistics calculateLocked(ThingUID thingUID, @Nullable ThingUID bridgeUID,
            ThingHistoryEntity entity, Instant now, @Nullable List<Interval> maintenance) {
        List<ThingStatusTransition> transitions = toTransitions(entity);
        if (transitions.isEmpty()) {
            return null;
        }
        Instant windowStart = windowStartLocked(transitions, now);
        Result result = ThingStatusStatisticsCalculator.calculate(transitions, sessionsLocked(now),
                maintenance != null ? maintenance : maintenanceIntervalsLocked(transitions, windowStart, now),
                windowStart, now);
        List<ThingStatusOutage> outages = result.outages();

        int own = 0;
        int bridge = 0;
        int unacknowledgedOwn = 0;
        int unacknowledgedBridge = 0;
        Duration outageDuration = Duration.ZERO;
        Long dismissedMillis = entity.dismissedAt;
        Instant dismissedAt = dismissedMillis != null ? Instant.ofEpochMilli(dismissedMillis) : null;
        for (CountedOutage counted : result.countedOutages()) {
            ThingStatusOutage outage = counted.outage();
            // dismissal acknowledges what happened up to then, even if a maintenance window moved the reported start
            boolean unacknowledged = dismissedAt == null || counted.departure().isAfter(dismissedAt);
            if (outage.cause() == Cause.OWN) {
                own++;
                unacknowledgedOwn += unacknowledged ? 1 : 0;
            } else {
                bridge++;
                unacknowledgedBridge += unacknowledged ? 1 : 0;
            }
            outageDuration = outageDuration.plus(outage.duration());
        }

        ThingStatusTransition last = transitions.getLast();
        ThingHistoryEntity bridgeEntity = bridgeUID != null ? entities.get(bridgeUID.getAsString()) : null;
        boolean bridgeSilenced = bridgeEntity != null && bridgeEntity.silenced;
        ThingStatusInfo current = Objects.requireNonNullElse(lastStatus(entity), last.to());
        boolean needsAttention = ThingStatusStatisticsCalculator.needsAttention(current, entity.silenced,
                bridgeSilenced, unacknowledgedOwn, unacknowledgedBridge);
        return new ThingStatusStatistics(thingUID, bridgeUID, current, last.timestamp(), windowStart, own, bridge,
                result.onlineDuration(), outageDuration,
                result.onlinePeriods() > 0 ? result.onlineDuration().dividedBy(result.onlinePeriods()) : null,
                outages.isEmpty() ? null : outageDuration.dividedBy(outages.size()),
                outages.isEmpty() ? null : outages.getLast(), ThingStatusStatisticsCalculator.longest(outages),
                entity.ownOutagesTotal, entity.bridgeOutagesTotal, dismissedAt, unacknowledgedOwn, unacknowledgedBridge,
                entity.silenced, bridgeSilenced, needsAttention);
    }

    private Instant windowStartLocked(List<ThingStatusTransition> transitions, Instant now) {
        Instant retentionStart = now.minus(Duration.ofDays(retentionDays));
        if (transitions.isEmpty()) {
            return retentionStart;
        }
        // nothing is known before the first retained transition
        Instant first = transitions.getFirst().timestamp();
        return first.isAfter(retentionStart) ? first : retentionStart;
    }

    private List<Interval> sessionsLocked(Instant now) {
        List<Interval> sessions = new ArrayList<>();
        for (SessionEntity session : meta.sessions) {
            sessions.add(new Interval(Instant.ofEpochMilli(session.start), Instant.ofEpochMilli(session.end)));
        }
        Long current = meta.currentSessionStart;
        if (current != null) {
            sessions.add(new Interval(Instant.ofEpochMilli(current), now));
        }
        return sessions;
    }

    /**
     * @return the last recorded status, with its latest description
     */
    private static @Nullable ThingStatusInfo lastStatus(ThingHistoryEntity entity) {
        if (entity.transitions.isEmpty()) {
            return null;
        }
        // only the last transition can be updated with a later description
        TransitionEntity transition = entity.transitions.getLast();
        return toInfo(transition.toStatus, transition.toDetail,
                descriptionChanges(transition) > 0 ? transition.latestDescription : transition.toDescription);
    }

    private static List<ThingStatusTransition> toTransitions(ThingHistoryEntity entity) {
        List<ThingStatusTransition> result = new ArrayList<>(entity.transitions.size());
        for (TransitionEntity transition : entity.transitions) {
            ThingStatusInfo from = toInfo(transition.fromStatus, transition.fromDetail, transition.fromDescription);
            ThingStatusInfo to = toInfo(transition.toStatus, transition.toDetail, transition.toDescription);
            if (from != null && to != null) {
                Long latestDescriptionAt = transition.latestDescriptionAt;
                result.add(new ThingStatusTransition(Instant.ofEpochMilli(transition.timestamp), from, to,
                        descriptionChanges(transition), transition.latestDescription,
                        latestDescriptionAt != null ? Instant.ofEpochMilli(latestDescriptionAt) : null));
            }
        }
        return result;
    }

    private static MaintenanceWindowEntity toEntity(ThingStatusMaintenanceWindow window) {
        MaintenanceWindowEntity entity = new MaintenanceWindowEntity();
        entity.label = window.label();
        entity.type = window.type().name();
        Instant start = window.start();
        entity.start = start != null ? start.toEpochMilli() : null;
        Instant end = window.end();
        entity.end = end != null ? end.toEpochMilli() : null;
        entity.days = window.days().stream().sorted().map(DayOfWeek::name).toList();
        LocalTime time = window.time();
        entity.time = time != null ? time.toString() : null;
        Duration duration = window.duration();
        entity.duration = duration != null ? duration.toMillis() : null;
        return entity;
    }

    /**
     * @return the window, or {@code null} if the stored values are not valid
     */
    private static @Nullable ThingStatusMaintenanceWindow toWindow(String id, MaintenanceWindowEntity entity) {
        try {
            String type = entity.type;
            String time = entity.time;
            Long start = entity.start;
            Long end = entity.end;
            Long duration = entity.duration;
            Set<DayOfWeek> days = new HashSet<>();
            entity.days.forEach(day -> days.add(DayOfWeek.valueOf(day)));
            String label = entity.label;
            return new ThingStatusMaintenanceWindow(id, label != null ? label : id,
                    ThingStatusMaintenanceWindow.Type.valueOf(type != null ? type : ""),
                    start != null ? Instant.ofEpochMilli(start) : null, end != null ? Instant.ofEpochMilli(end) : null,
                    days, time != null ? LocalTime.parse(time) : null,
                    duration != null ? Duration.ofMillis(duration) : null);
        } catch (IllegalArgumentException | DateTimeException e) {
            return null;
        }
    }

    private static TransitionEntity toEntity(long timestamp, ThingStatusInfo from, ThingStatusInfo to) {
        TransitionEntity entity = new TransitionEntity();
        entity.timestamp = timestamp;
        entity.fromStatus = from.getStatus().name();
        entity.fromDetail = from.getStatusDetail().name();
        entity.fromDescription = from.getDescription();
        entity.toStatus = to.getStatus().name();
        entity.toDetail = to.getStatusDetail().name();
        entity.toDescription = to.getDescription();
        return entity;
    }

    /**
     * @return the status info, or {@code null} if the stored values are missing or no longer valid enum names
     */
    private static @Nullable ThingStatusInfo toInfo(@Nullable String status, @Nullable String detail,
            @Nullable String description) {
        if (status == null || detail == null) {
            return null;
        }
        try {
            return new ThingStatusInfo(ThingStatus.valueOf(status), ThingStatusDetail.valueOf(detail), description);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
