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
package org.openhab.core.persistence.extensions;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.items.Item;
import org.openhab.core.persistence.FilterCriteria;
import org.openhab.core.persistence.HistoricItem;
import org.openhab.core.persistence.ModifiablePersistenceService;
import org.openhab.core.persistence.PersistenceItemInfo;
import org.openhab.core.persistence.strategy.PersistenceStrategy;
import org.openhab.core.types.State;

/**
 * A {@link ModifiablePersistenceService} that records what it was asked to store, so that tests can check the states
 * the persistence paths pass on.
 *
 * @author Michael Weger - Initial contribution
 */
@NonNullByDefault
public class TestRecordingPersistenceService implements ModifiablePersistenceService {

    public static final String ID = "testRecording";

    /**
     * A state the service was asked to store.
     */
    public record StoredState(Item item, ZonedDateTime timestamp, State state, @Nullable String alias) {
    }

    private final List<StoredState> storedStates = new ArrayList<>();
    private final List<FilterCriteria> removeFilters = new ArrayList<>();

    public List<StoredState> getStoredStates() {
        return storedStates;
    }

    public List<FilterCriteria> getRemoveFilters() {
        return removeFilters;
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public String getLabel(@Nullable Locale locale) {
        return ID;
    }

    @Override
    public void store(Item item) {
        store(item, null);
    }

    @Override
    public void store(Item item, @Nullable String alias) {
        store(item, ZonedDateTime.now(), item.getState(), alias);
    }

    @Override
    public void store(Item item, ZonedDateTime date, State state) {
        store(item, date, state, null);
    }

    @Override
    public void store(Item item, ZonedDateTime date, State state, @Nullable String alias) {
        storedStates.add(new StoredState(item, date, state, alias));
    }

    @Override
    public boolean remove(FilterCriteria filter) throws IllegalArgumentException {
        removeFilters.add(filter);
        return true;
    }

    @Override
    public Iterable<HistoricItem> query(FilterCriteria filter) {
        return List.of();
    }

    @Override
    public Set<PersistenceItemInfo> getItemInfo() {
        return Set.of();
    }

    @Override
    public List<PersistenceStrategy> getDefaultStrategies() {
        return List.of();
    }
}
