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
package org.openhab.core.persistence;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.core.items.Item;
import org.openhab.core.library.items.StringItem;
import org.openhab.core.library.types.StringType;
import org.openhab.core.types.State;
import org.openhab.core.types.TimeSeries;

/**
 * The {@link ModifiablePersistenceServiceTest} contains tests for the default time series implementations of the
 * {@link ModifiablePersistenceService}.
 *
 * @author Bernd Weymann - Initial contribution
 */
@NonNullByDefault
public class ModifiablePersistenceServiceTest {
    private static final String ITEM_NAME = "testItem";
    private static final String ALIAS = "testAlias";
    private static final String SERVICE_ID = "testModifiablePersistenceService";

    private static final Item ITEM = new StringItem(ITEM_NAME);

    private static final Instant BEGIN = Instant.parse("2026-01-15T10:00:00Z");
    private static final Instant MIDDLE = BEGIN.plusSeconds(5);
    private static final Instant END = BEGIN.plusSeconds(10);

    private final RecordingPersistenceService service = new RecordingPersistenceService();

    @Test
    public void storingAddPolicyStoresEveryEntry() {
        TimeSeries timeSeries = new TimeSeries(TimeSeries.Policy.ADD);
        timeSeries.add(BEGIN, new StringType("one"));
        timeSeries.add(MIDDLE, new StringType("two"));

        service.store(ITEM, timeSeries, null);

        assertThat(service.removedFilters, empty());
        assertThat(service.storedEntries,
                contains(new StoredEntry(BEGIN.atZone(ZoneId.systemDefault()), new StringType("one"), null),
                        new StoredEntry(MIDDLE.atZone(ZoneId.systemDefault()), new StringType("two"), null)));
        assertThat(service.events, contains("store", "store"));
    }

    @Test
    public void storingReplacePolicyRemovesRangeBeforeStoring() {
        TimeSeries timeSeries = new TimeSeries(TimeSeries.Policy.REPLACE);
        timeSeries.add(BEGIN, new StringType("one"));
        timeSeries.add(MIDDLE, new StringType("two"));
        timeSeries.add(END, new StringType("three"));

        service.store(ITEM, timeSeries, null);

        assertThat(service.events, contains("remove", "store", "store", "store"));
        assertThat(service.removedFilters, hasSize(1));
        FilterCriteria filter = service.removedFilters.getFirst();
        assertThat(filter.getItemName(), is(ITEM_NAME));
        assertThat(filter.getBeginDate(), is(BEGIN.atZone(ZoneId.systemDefault())));
        assertThat(filter.getEndDate(), is(END.atZone(ZoneId.systemDefault())));
        assertThat(service.storedEntries, hasSize(3));
    }

    @Test
    public void storingEmptyTimeSeriesDoesNothing() {
        service.store(ITEM, new TimeSeries(TimeSeries.Policy.REPLACE), null);
        service.store(ITEM, new TimeSeries(TimeSeries.Policy.ADD), null);

        assertThat(service.events, empty());
    }

    @Test
    public void storingPassesAliasToRemovalAndStoring() {
        TimeSeries timeSeries = new TimeSeries(TimeSeries.Policy.REPLACE);
        timeSeries.add(BEGIN, new StringType("one"));

        service.store(ITEM, timeSeries, ALIAS);

        // the default remove implementation of the interface replaces the item name with the alias
        assertThat(service.removedFilters, hasSize(1));
        assertThat(service.removedFilters.getFirst().getItemName(), is(ALIAS));
        assertThat(service.storedEntries, hasSize(1));
        assertThat(service.storedEntries.getFirst().alias(), is(ALIAS));
    }

    @Test
    public void storingConvertsTimestampsToSystemDefaultTimeZone() {
        TimeSeries timeSeries = new TimeSeries(TimeSeries.Policy.ADD);
        timeSeries.add(BEGIN, new StringType("one"));

        service.store(ITEM, timeSeries, null);

        ZonedDateTime timestamp = service.storedEntries.getFirst().timestamp();
        assertThat(timestamp.getZone(), is(ZoneId.systemDefault()));
        assertThat(timestamp.toInstant(), is(BEGIN));
    }

    @Test
    public void failingRemovalStopsStoring() {
        RecordingPersistenceService failingService = new RecordingPersistenceService(true);
        TimeSeries timeSeries = new TimeSeries(TimeSeries.Policy.REPLACE);
        timeSeries.add(BEGIN, new StringType("one"));

        assertThrows(IllegalArgumentException.class, () -> failingService.store(ITEM, timeSeries, null));

        assertThat(failingService.events, contains("remove"));
    }

    private record StoredEntry(ZonedDateTime timestamp, State state, @Nullable String alias) {
    }

    private static class RecordingPersistenceService implements ModifiablePersistenceService {
        private final boolean failOnRemove;
        private final List<String> events = new ArrayList<>();
        private final List<FilterCriteria> removedFilters = new ArrayList<>();
        private final List<StoredEntry> storedEntries = new ArrayList<>();

        RecordingPersistenceService() {
            this(false);
        }

        RecordingPersistenceService(boolean failOnRemove) {
            this.failOnRemove = failOnRemove;
        }

        @Override
        public void store(Item item, ZonedDateTime date, State state) {
            store(item, date, state, null);
        }

        @Override
        public void store(Item item, ZonedDateTime date, State state, @Nullable String alias) {
            events.add("store");
            storedEntries.add(new StoredEntry(date, state, alias));
        }

        @Override
        public boolean remove(FilterCriteria filter) throws IllegalArgumentException {
            events.add("remove");
            if (failOnRemove) {
                throw new IllegalArgumentException("removal failed");
            }
            removedFilters.add(filter);
            return true;
        }

        @Override
        public Iterable<HistoricItem> query(FilterCriteria filter) {
            return List.of();
        }

        @Override
        public String getId() {
            return SERVICE_ID;
        }

        @Override
        public String getLabel(@Nullable Locale locale) {
            return SERVICE_ID;
        }

        @Override
        public void store(Item item) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void store(Item item, @Nullable String alias) {
            throw new UnsupportedOperationException();
        }
    }
}
