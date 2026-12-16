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
package org.openhab.core.items;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.common.ThreadPoolManager;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.items.events.ItemEventFactory;
import org.openhab.core.service.CommandDescriptionService;
import org.openhab.core.service.StateDescriptionService;
import org.openhab.core.types.Command;
import org.openhab.core.types.CommandDescription;
import org.openhab.core.types.CommandDescriptionBuilder;
import org.openhab.core.types.CommandOption;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.State;
import org.openhab.core.types.StateDescription;
import org.openhab.core.types.TimeSeries;
import org.openhab.core.types.UnDefType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The abstract base class for all items. It provides all relevant logic
 * for the infrastructure, such as publishing updates to the event bus
 * or notifying listeners.
 *
 * @author Kai Kreuzer - Initial contribution
 * @author Andre Fuechsel - Added tags
 * @author Stefan Bußweiler - Migration to new ESH event concept
 * @author Jan N. Klug - Added time series support
 * @author Mark Herwege - Added setState override to restore all item state information
 */
@NonNullByDefault
public abstract class GenericItem implements ActiveItem {

    private final Logger logger = LoggerFactory.getLogger(GenericItem.class);

    private static final String ITEM_THREADPOOLNAME = "items";

    protected @Nullable EventPublisher eventPublisher;

    protected Set<StateChangeListener> listeners = new CopyOnWriteArraySet<>(
            Collections.newSetFromMap(new WeakHashMap<>()));

    protected Set<TimeSeriesListener> timeSeriesListeners = new CopyOnWriteArraySet<>(
            Collections.newSetFromMap(new WeakHashMap<>()));

    protected List<String> groupNames = new ArrayList<>();

    protected Set<String> tags = new HashSet<>();

    protected final String name;

    protected final String type;

    protected State state = UnDefType.NULL;
    protected @Nullable State lastState;

    protected @Nullable ZonedDateTime lastStateUpdate;
    protected @Nullable ZonedDateTime lastStateChange;

    protected @Nullable String label;

    protected @Nullable String category;

    private @Nullable StateDescriptionService stateDescriptionService;

    private @Nullable CommandDescriptionService commandDescriptionService;

    protected @Nullable ItemStateConverter itemStateConverter;

    public GenericItem(String type, String name) {
        this.name = name;
        this.type = type;
    }

    @Override
    public State getState() {
        return state;
    }

    @Override
    public <T extends State> @Nullable T getStateAs(Class<T> typeClass) {
        return state.as(typeClass);
    }

    @Override
    public @Nullable State getLastState() {
        return lastState;
    }

    @Override
    public @Nullable ZonedDateTime getLastStateUpdate() {
        return lastStateUpdate;
    }

    @Override
    public @Nullable ZonedDateTime getLastStateChange() {
        return lastStateChange;
    }

    @Override
    public String getUID() {
        return getName();
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public String getType() {
        return type;
    }

    @Override
    public List<String> getGroupNames() {
        return List.copyOf(groupNames);
    }

    /**
     * Adds a group name to the {@link GenericItem}.
     *
     * @param groupItemName group item name to add
     * @throws IllegalArgumentException if groupItemName is {@code null}
     */
    @Override
    public void addGroupName(String groupItemName) {
        if (!groupNames.contains(groupItemName)) {
            groupNames.add(groupItemName);
        }
    }

    @Override
    public void addGroupNames(String... groupItemNames) {
        for (String groupItemName : groupItemNames) {
            addGroupName(groupItemName);
        }
    }

    @Override
    public void addGroupNames(List<String> groupItemNames) {
        for (String groupItemName : groupItemNames) {
            addGroupName(groupItemName);
        }
    }

    /**
     * Removes a group item name from the {@link GenericItem}.
     *
     * @param groupItemName group item name to remove
     * @throws IllegalArgumentException if groupItemName is {@code null}
     */
    @Override
    public void removeGroupName(String groupItemName) {
        groupNames.remove(groupItemName);
    }

    /**
     * Disposes this item. Clears all injected services and unregisters all change listeners.
     * This does not remove this item from its groups. Removing from groups should be done externally to retain the
     * member order in case this item is exchanged in a group.
     */
    public void dispose() {
        this.listeners.clear();
        this.eventPublisher = null;
        this.stateDescriptionService = null;
        this.commandDescriptionService = null;
        this.itemStateConverter = null;
    }

    public void setEventPublisher(@Nullable EventPublisher eventPublisher) {
        this.eventPublisher = eventPublisher;
    }

    public void setStateDescriptionService(@Nullable StateDescriptionService stateDescriptionService) {
        this.stateDescriptionService = stateDescriptionService;
    }

    public void setCommandDescriptionService(@Nullable CommandDescriptionService commandDescriptionService) {
        this.commandDescriptionService = commandDescriptionService;
    }

    public void setItemStateConverter(@Nullable ItemStateConverter itemStateConverter) {
        this.itemStateConverter = itemStateConverter;
    }

    protected void internalSend(Command command, @Nullable String source) {
        // try to send the command to the bus
        if (eventPublisher instanceof EventPublisher publisher) {
            publisher.post(ItemEventFactory.createCommandEvent(this.getName(), command, source));
        }
    }

    /**
     * Set a new state.
     *
     * Subclasses may override this method in order to do necessary conversions upfront. Afterwards,
     * {@link #applyState(State, String)} should be called by classes overriding this method.
     *
     * @param state new state of this item
     * @param source the source of the state update. See
     *            https://www.openhab.org/docs/developer/utils/events.html#the-core-events
     */
    public void setState(State state, @Nullable String source) {
        applyState(state, source);
    }

    /**
     * Set a new state.
     *
     * @param state new state of this item
     */
    public final void setState(State state) {
        setState(state, null);
    }

    /**
     * Set a new state, lastState, lastStateUpdate and lastStateChange. This method is intended to be used for restoring
     * from persistence.
     *
     * @param state new state of this item
     * @param lastState last state of this item
     * @param lastStateUpdate last state update of this item
     * @param lastStateChange last state change of this item
     */
    public void setState(State state, @Nullable State lastState, @Nullable ZonedDateTime lastStateUpdate,
            @Nullable ZonedDateTime lastStateChange, @Nullable String source) {
        State oldState = this.state;
        this.state = state;
        this.lastState = lastState != null ? lastState : this.lastState;
        this.lastStateUpdate = lastStateUpdate != null ? lastStateUpdate : this.lastStateUpdate;
        this.lastStateChange = lastStateChange != null ? lastStateChange : this.lastStateChange;
        notifyListeners(oldState, state);
        sendStateUpdatedEvent(state, lastStateUpdate, source);
        if (!oldState.equals(state)) {
            sendStateChangedEvent(state, oldState, lastStateUpdate, lastStateChange, source);
        }
    }

    /**
     * Sets new state, notifies listeners and sends events.
     *
     * Classes overriding the {@link #setState(State)} method should call this method in order to actually set the
     * state, inform listeners and send the event.
     *
     * @param state new state of this item
     */
    protected final void applyState(State state, @Nullable String source) {
        ZonedDateTime now = ZonedDateTime.now();
        State oldState = this.state;
        boolean stateChanged = !oldState.equals(state);
        this.state = state;
        if (stateChanged) {
            lastState = oldState; // update before we notify listeners
        }
        notifyListeners(oldState, state);
        sendStateUpdatedEvent(state, lastStateUpdate, source);
        if (stateChanged) {
            sendStateChangedEvent(state, oldState, lastStateUpdate, lastStateChange, source);
            lastStateChange = now; // update after we've notified listeners
        }
        lastStateUpdate = now;
    }

    /**
     * Set a new time series.
     * <p/>
     * Subclasses may override this method in order to do necessary conversions upfront. Afterwards,
     * {@link #applyTimeSeries(TimeSeries)} should be called by classes overriding this method.
     * <p/>
     * A time series may only contain events that are compatible with the item's internal state.
     *
     * @param timeSeries new time series of this item
     */
    public void setTimeSeries(TimeSeries timeSeries) {
        applyTimeSeries(timeSeries);
    }

    /**
     * Sets new time series, notifies listeners and sends events.
     * <p />
     * Classes overriding the {@link #setTimeSeries(TimeSeries)} method should call this method in order to actually set
     * the time series, inform listeners and send the event.
     * <p/>
     * A time series may only contain events that are compatible with the item's internal state.
     *
     * @param timeSeries new time series of this item
     */
    protected final void applyTimeSeries(TimeSeries timeSeries) {
        // notify listeners
        Set<TimeSeriesListener> clonedListeners = new CopyOnWriteArraySet<>(timeSeriesListeners);
        ExecutorService pool = ThreadPoolManager.getPool(ITEM_THREADPOOLNAME);
        clonedListeners.forEach(listener -> pool.execute(() -> {
            try {
                listener.timeSeriesUpdated(GenericItem.this, timeSeries);
            } catch (Exception e) {
                logger.warn("failed notifying listener '{}' about timeseries update of item {}: {}", listener,
                        GenericItem.this.getName(), e.getMessage(), e);
            }
        }));

        // send event
        EventPublisher eventPublisher1 = this.eventPublisher;
        if (eventPublisher1 != null) {
            eventPublisher1.post(ItemEventFactory.createTimeSeriesUpdatedEvent(this.name, timeSeries, null));
        }
    }

    private void sendStateUpdatedEvent(State newState, @Nullable ZonedDateTime lastStateUpdate,
            @Nullable String source) {
        EventPublisher eventPublisher1 = this.eventPublisher;
        if (eventPublisher1 != null) {
            eventPublisher1
                    .post(ItemEventFactory.createStateUpdatedEvent(this.name, newState, lastStateUpdate, source));
        }
    }

    private void sendStateChangedEvent(State newState, State oldState, @Nullable ZonedDateTime lastStateUpdate,
            @Nullable ZonedDateTime lastStateChange, @Nullable String source) {
        EventPublisher eventPublisher1 = this.eventPublisher;
        if (eventPublisher1 != null) {
            eventPublisher1.post(ItemEventFactory.createStateChangedEvent(this.name, newState, oldState,
                    lastStateUpdate, lastStateChange, source));
        }
    }

    /**
     * Send a REFRESH command to the item.
     */
    public void send(RefreshType command) {
        internalSend(command, null);
    }

    /**
     * Send a REFRESH command to the item.
     *
     * @param command the command to be sent
     * @param source the source of the command. See
     *            https://www.openhab.org/docs/developer/utils/events.html#the-core-events
     */
    public void send(RefreshType command, @Nullable String source) {
        internalSend(command, source);
    }

    protected void notifyListeners(final State oldState, final State newState) {
        // if nothing has changed, we send update notifications
        Set<StateChangeListener> clonedListeners = new CopyOnWriteArraySet<>(listeners);
        ExecutorService pool = ThreadPoolManager.getPool(ITEM_THREADPOOLNAME);
        try {
            final boolean stateChanged = !newState.equals(oldState);
            clonedListeners.forEach(listener -> pool.execute(() -> {
                try {
                    listener.stateUpdated(GenericItem.this, newState);
                    if (stateChanged) {
                        listener.stateChanged(GenericItem.this, oldState, newState);
                    }
                } catch (Exception e) {
                    logger.warn("failed notifying listener '{}' about state update of item {}: {}", listener,
                            GenericItem.this.getName(), e.getMessage(), e);
                }
            }));
        } catch (IllegalArgumentException e) {
            logger.warn("failed comparing oldState '{}' to newState '{}' for item {}: {}", oldState, newState,
                    GenericItem.this.getName(), e.getMessage(), e);
        }
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append(getName());
        sb.append(" (");
        sb.append("Type=");
        sb.append(getClass().getSimpleName());
        sb.append(", ");
        sb.append("State=");
        sb.append(getState());
        sb.append(", ");
        sb.append("Label=");
        sb.append(getLabel());
        sb.append(", ");
        sb.append("Category=");
        sb.append(getCategory());
        if (!getTags().isEmpty()) {
            sb.append(", ");
            sb.append("Tags=[");
            sb.append(String.join(", ", getTags()));
            sb.append("]");
        }
        if (!getGroupNames().isEmpty()) {
            sb.append(", ");
            sb.append("Groups=[");
            sb.append(String.join(", ", getGroupNames()));
            sb.append("]");
        }
        sb.append(")");
        return sb.toString();
    }

    public void addStateChangeListener(StateChangeListener listener) {
        synchronized (listeners) {
            listeners.add(listener);
        }
    }

    public void removeStateChangeListener(StateChangeListener listener) {
        synchronized (listeners) {
            listeners.remove(listener);
        }
    }

    public void addTimeSeriesListener(TimeSeriesListener listener) {
        synchronized (timeSeriesListeners) {
            timeSeriesListeners.add(listener);
        }
    }

    public void removeTimeSeriesListener(TimeSeriesListener listener) {
        synchronized (timeSeriesListeners) {
            timeSeriesListeners.remove(listener);
        }
    }

    @Override
    public int hashCode() {
        final int prime = 31;
        int result = 1;
        result = prime * result + name.hashCode();
        return result;
    }

    @Override
    public boolean equals(@Nullable Object obj) {
        if (this == obj) {
            return true;
        }
        if (obj == null) {
            return false;
        }
        if (getClass() != obj.getClass()) {
            return false;
        }
        GenericItem other = (GenericItem) obj;
        if (!name.equals(other.name)) {
            return false;
        }
        return true;
    }

    @Override
    public Set<String> getTags() {
        return Set.copyOf(tags);
    }

    @Override
    public boolean hasTag(String tag) {
        return tags.stream().anyMatch(t -> t.equalsIgnoreCase(tag));
    }

    @Override
    public void addTag(String tag) {
        tags.add(tag);
    }

    @Override
    public void addTags(Collection<String> tags) {
        this.tags.addAll(tags);
    }

    @Override
    public void addTags(String... tags) {
        this.tags.addAll(Arrays.asList(tags));
    }

    @Override
    public void removeTag(String tag) {
        tags.remove(tags.stream().filter(t -> t.equalsIgnoreCase(tag)).findFirst().orElse(tag));
    }

    @Override
    public void removeAllTags() {
        tags.clear();
    }

    @Override
    public @Nullable String getLabel() {
        return this.label;
    }

    @Override
    public void setLabel(@Nullable String label) {
        this.label = label;
    }

    @Override
    public @Nullable String getCategory() {
        return category;
    }

    @Override
    public void setCategory(@Nullable String category) {
        this.category = category;
    }

    @Override
    public @Nullable StateDescription getStateDescription() {
        return getStateDescription(null);
    }

    @Override
    public @Nullable StateDescription getStateDescription(@Nullable Locale locale) {
        if (stateDescriptionService instanceof StateDescriptionService service) {
            return service.getStateDescription(this.name, locale);
        }
        return null;
    }

    @Override
    public @Nullable CommandDescription getCommandDescription(@Nullable Locale locale) {
        CommandDescription commandOptions = getCommandOptions(locale);
        if (commandOptions != null) {
            return commandOptions;
        }

        StateDescription stateDescription = getStateDescription(locale);
        if (stateDescription != null && !stateDescription.getOptions().isEmpty()) {
            return stateOptions2CommandOptions(stateDescription);
        }

        return null;
    }

    /**
     * Tests if state is within acceptedDataTypes list or a subclass of one of them
     *
     * @param acceptedDataTypes list of datatypes this items accepts as a state
     * @param state to be tested
     * @return true if state is an acceptedDataType or subclass thereof
     */
    public boolean isAcceptedState(List<Class<? extends State>> acceptedDataTypes, State state) {
        return acceptedDataTypes.stream().anyMatch(type -> type.isInstance(state));
    }

    /**
     * Normalizes an incoming state without modifying this item or publishing events.
     *
     * @param state the incoming state
     * @return the normalized state, or {@code null} when it cannot be accepted
     * @since 5.3
     */
    public @Nullable State normalizeState(State state) {
        return isAcceptedState(getAcceptedDataTypes(), state) ? state : null;
    }

    protected void logSetTypeError(State state) {
        logger.error("Tried to set invalid state {} ({}) on item {} of type {}, ignoring it", state,
                state.getClass().getSimpleName(), getName(), getClass().getSimpleName());
    }

    protected void logSetTypeError(TimeSeries timeSeries) {
        logger.error("Tried to set invalid state in time series {} on item {} of type {}, ignoring it", timeSeries,
                getName(), getClass().getSimpleName());
    }

    protected @Nullable CommandDescription getCommandOptions(@Nullable Locale locale) {
        if (commandDescriptionService instanceof CommandDescriptionService service) {
            return service.getCommandDescription(this.name, locale);
        }

        return null;
    }

    private CommandDescription stateOptions2CommandOptions(StateDescription stateDescription) {
        CommandDescriptionBuilder builder = CommandDescriptionBuilder.create();
        stateDescription.getOptions()
                .forEach(so -> builder.withCommandOption(new CommandOption(so.getValue(), so.getLabel())));
        return builder.build();
    }
}
