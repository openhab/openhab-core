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
package org.openhab.core.persistence.internal.console;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.io.console.Console;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.library.items.NumberItem;
import org.openhab.core.library.items.SwitchItem;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.persistence.FilterCriteria;
import org.openhab.core.persistence.FilterCriteria.Ordering;
import org.openhab.core.persistence.HistoricItem;
import org.openhab.core.persistence.ModifiablePersistenceService;
import org.openhab.core.persistence.PersistenceItemInfo;
import org.openhab.core.persistence.PersistenceService;
import org.openhab.core.persistence.PersistenceServiceRegistry;
import org.openhab.core.persistence.QueryablePersistenceService;
import org.openhab.core.persistence.registry.PersistenceServiceConfiguration;
import org.openhab.core.persistence.registry.PersistenceServiceConfigurationRegistry;
import org.openhab.core.types.State;

/**
 * Unit tests for {@link PersistenceConsoleCommandExtension}.
 *
 * @author Pauli Anttila - Initial contribution
 */
@NonNullByDefault
class PersistenceConsoleCommandExtensionTest {

    private @NonNullByDefault({}) PersistenceServiceRegistry persistenceServiceRegistry;
    private @NonNullByDefault({}) PersistenceServiceConfigurationRegistry configRegistry;
    private @NonNullByDefault({}) ItemRegistry itemRegistry;
    private @NonNullByDefault({}) TimeZoneProvider timeZoneProvider;
    private @NonNullByDefault({}) PersistenceConsoleCommandExtension extension;

    private List<String> output = new ArrayList<>();
    private @NonNullByDefault({}) Console console;

    @BeforeEach
    void setUp() {
        persistenceServiceRegistry = mock(PersistenceServiceRegistry.class);
        configRegistry = mock(PersistenceServiceConfigurationRegistry.class);
        itemRegistry = mock(ItemRegistry.class);
        timeZoneProvider = mock(TimeZoneProvider.class);
        when(timeZoneProvider.getTimeZone()).thenReturn(ZoneOffset.UTC);

        extension = new PersistenceConsoleCommandExtension(persistenceServiceRegistry, configRegistry, itemRegistry,
                timeZoneProvider);

        output = new ArrayList<>();
        console = mock(Console.class);
        doAnswer(inv -> {
            output.add(inv.getArgument(0));
            return null;
        }).when(console).println(anyString());
    }

    @Test
    void listServicesDisplaysCapabilitiesAndDefaultMarker() {
        ModifiablePersistenceService jdbc = mock(ModifiablePersistenceService.class);
        when(jdbc.getId()).thenReturn("jdbc");
        when(jdbc.getLabel(null)).thenReturn("JDBC");

        QueryablePersistenceService mapdb = mock(QueryablePersistenceService.class);
        when(mapdb.getId()).thenReturn("mapdb");
        when(mapdb.getLabel(null)).thenReturn("MapDB");

        PersistenceService writeOnly = mock(PersistenceService.class);
        when(writeOnly.getId()).thenReturn("writeonly");
        when(writeOnly.getLabel(null)).thenReturn("WriteOnly");

        when(persistenceServiceRegistry.getAll()).thenReturn(Set.of(jdbc, mapdb, writeOnly));
        when(persistenceServiceRegistry.getDefaultId()).thenReturn("jdbc");

        extension.execute(new String[] { "services" }, console);

        assertTrue(output.stream()
                .anyMatch(l -> l.contains("jdbc") && l.contains("queryable, modifiable") && l.endsWith("*")));
        assertTrue(output.stream().anyMatch(l -> l.contains("mapdb") && l.contains("queryable")));
        assertTrue(output.stream().anyMatch(l -> l.contains("writeonly") && l.contains("-")));
    }

    @Test
    void listItemsUsesDefaultOrExplicitService() {
        QueryablePersistenceService jdbc = mock(QueryablePersistenceService.class);
        when(jdbc.getId()).thenReturn("jdbc");
        PersistenceItemInfo info = new PersistenceItemInfo() {
            @Override
            public String getName() {
                return "Outdoor_Temp";
            }

            @Override
            public @Nullable Integer getCount() {
                return 42;
            }

            @Override
            public @Nullable Date getEarliest() {
                return Date.from(Instant.parse("2026-12-01T00:00:00Z"));
            }

            @Override
            public @Nullable Date getLatest() {
                return Date.from(Instant.parse("2026-12-19T12:00:00Z"));
            }
        };
        when(jdbc.getItemInfo()).thenReturn(Set.of(info));
        when(persistenceServiceRegistry.getDefault()).thenReturn(jdbc);

        extension.execute(new String[] { "items" }, console);

        assertTrue(output.stream().anyMatch(l -> l.contains("Outdoor_Temp") && l.contains("42")));

        output.clear();
        QueryablePersistenceService rrd4j = mock(QueryablePersistenceService.class);
        when(rrd4j.getId()).thenReturn("rrd4j");
        when(rrd4j.getItemInfo()).thenThrow(new UnsupportedOperationException("not supported"));
        when(persistenceServiceRegistry.get("rrd4j")).thenReturn(rrd4j);

        extension.execute(new String[] { "items", "rrd4j" }, console);

        assertTrue(output.stream().anyMatch(l -> l.contains("does not support listing persisted items")));
    }

    @Test
    void queryAppliesFilterOptionsAndAutoResolvesAlias() {
        QueryablePersistenceService jdbc = mock(QueryablePersistenceService.class);
        when(jdbc.getId()).thenReturn("jdbc");
        when(persistenceServiceRegistry.get("jdbc")).thenReturn(jdbc);

        PersistenceServiceConfiguration serviceConfig = new PersistenceServiceConfiguration("jdbc", List.of(),
                Map.of("Outdoor_Temp", "outdoor_alias"), List.of(), List.of());
        when(configRegistry.get("jdbc")).thenReturn(serviceConfig);

        HistoricItem entry = createHistoricItem("Outdoor_Temp", new DecimalType(21.5),
                Instant.parse("2026-12-19T10:00:00Z"));
        when(jdbc.query(any(FilterCriteria.class), eq("outdoor_alias"))).thenReturn(List.of(entry));

        extension.execute(new String[] { "query", "jdbc", "Outdoor_Temp", "--from", "2026-12-18T00:00:00Z", "--to",
                "2026-12-19T12:00:00Z", "--limit", "10", "--page", "1", "--order", "asc" }, console);

        ArgumentCaptor<FilterCriteria> captor = ArgumentCaptor.forClass(FilterCriteria.class);
        verify(jdbc).query(captor.capture(), eq("outdoor_alias"));
        FilterCriteria filter = captor.getValue();
        assertEquals("Outdoor_Temp", filter.getItemName());
        assertEquals(ZonedDateTime.parse("2026-12-18T00:00:00Z"), filter.getBeginDate());
        assertEquals(ZonedDateTime.parse("2026-12-19T12:00:00Z"), filter.getEndDate());
        assertEquals(10, filter.getPageSize());
        assertEquals(1, filter.getPageNumber());
        assertEquals(Ordering.ASCENDING, filter.getOrdering());

        assertTrue(output.stream().anyMatch(l -> l.contains("2026-12-19 10:00:00Z") && l.contains("21.5")));
        assertTrue(output.stream().anyMatch(l -> l.contains("Showing 1 entry ")));
    }

    @Test
    void queryEnforcesClientSideLimitAndExplicitAlias() {
        QueryablePersistenceService rrd4j = mock(QueryablePersistenceService.class);
        when(rrd4j.getId()).thenReturn("rrd4j");
        when(persistenceServiceRegistry.getDefault()).thenReturn(rrd4j);

        List<HistoricItem> many = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            many.add(createHistoricItem("Power", new DecimalType(i),
                    Instant.parse("2026-12-19T10:00:00Z").plusSeconds(i * 60L)));
        }
        when(rrd4j.query(any(FilterCriteria.class), eq("custom_alias"))).thenReturn(many);

        extension.execute(new String[] { "query", "default", "Power", "-n", "3", "-a", "custom_alias" }, console);

        assertTrue(output.stream().anyMatch(l -> l.contains("Showing 3 entries ") && l.contains("truncated")));
    }

    @Test
    void queryReportsInvalidOptionsAndNonQueryableService() {
        PersistenceService writeOnly = mock(PersistenceService.class);
        when(writeOnly.getId()).thenReturn("writeonly");
        when(persistenceServiceRegistry.get("writeonly")).thenReturn(writeOnly);

        extension.execute(new String[] { "query", "writeonly", "SomeItem" }, console);
        assertTrue(output.stream().anyMatch(l -> l.contains("does not support queries")));

        output.clear();
        QueryablePersistenceService jdbc = mock(QueryablePersistenceService.class);
        when(jdbc.getId()).thenReturn("jdbc");
        when(persistenceServiceRegistry.get("jdbc")).thenReturn(jdbc);

        extension.execute(new String[] { "query", "jdbc", "SomeItem", "--limit", "0" }, console);
        assertTrue(output.stream().anyMatch(l -> l.contains("Invalid --limit")));

        output.clear();
        extension.execute(new String[] { "query", "jdbc", "SomeItem", "--from", "not-a-date" }, console);
        assertTrue(output.stream().anyMatch(l -> l.contains("Invalid --from")));

        output.clear();
        extension.execute(new String[] { "query", "jdbc", "SomeItem", "--from", "+99999999999999999w" }, console);
        assertTrue(output.stream().anyMatch(l -> l.contains("Invalid --from")));

        output.clear();
        extension.execute(new String[] { "query", "jdbc", "SomeItem", "--from", "2026-12-19", "--to", "2026-12-18" },
                console);
        assertTrue(output.stream().anyMatch(l -> l.contains("Invalid time range")));
    }

    @Test
    void queryTruncatesVeryLongStatesAndHandlesNullServiceLabel() {
        PersistenceService nullLabelService = mock(PersistenceService.class);
        when(nullLabelService.getId()).thenReturn("nolabel");
        doReturn(null).when(nullLabelService).getLabel(null);
        when(persistenceServiceRegistry.getAll()).thenReturn(Set.of(nullLabelService));

        extension.execute(new String[] { "services" }, console);
        assertTrue(output.stream().anyMatch(l -> l.contains("nolabel")));

        output.clear();
        QueryablePersistenceService jdbc = mock(QueryablePersistenceService.class);
        when(jdbc.getId()).thenReturn("jdbc");
        when(persistenceServiceRegistry.get("jdbc")).thenReturn(jdbc);

        String hugePayload = "X".repeat(300);
        HistoricItem hugeEntry = createHistoricItem("BigItem",
                new org.openhab.core.library.types.StringType(hugePayload), Instant.parse("2026-12-19T10:00:00Z"));
        when(jdbc.query(any(FilterCriteria.class), isNull())).thenReturn(List.of(hugeEntry));

        extension.execute(new String[] { "query", "jdbc", "BigItem" }, console);
        assertTrue(output.stream().anyMatch(l -> l.contains("... (300 chars)")));
    }

    @Test
    void formatStateEscapesTerminalControlCharacters() {
        assertEquals("21.5 °C", PersistenceConsoleCommandExtension.formatState("21.5 °C"));
        assertEquals("\\u001B[31mRED\\u001B[0m\\r\\nline2\\tcol\\u009B2J",
                PersistenceConsoleCommandExtension.formatState("\u001B[31mRED\u001B[0m\r\nline2\tcol\u009B2J"));
    }

    @Test
    void parseTimestampHandlesIsoAndRelativeFormats() {
        ZoneId utc = ZoneOffset.UTC;
        assertNotNull(PersistenceConsoleCommandExtension.parseTimestamp("now", utc));
        assertNotNull(PersistenceConsoleCommandExtension.parseTimestamp("-30m", utc));
        assertNotNull(PersistenceConsoleCommandExtension.parseTimestamp("-24h", utc));
        assertNotNull(PersistenceConsoleCommandExtension.parseTimestamp("-7d", utc));
        assertNotNull(PersistenceConsoleCommandExtension.parseTimestamp("-24H", utc));
        assertNotNull(PersistenceConsoleCommandExtension.parseTimestamp("+2h", utc));
        assertEquals(ZonedDateTime.parse("2026-12-19T10:15:30Z"),
                PersistenceConsoleCommandExtension.parseTimestamp("2026-12-19T10:15:30Z", utc));
        assertEquals(ZonedDateTime.parse("2026-12-19T10:15:30Z"),
                PersistenceConsoleCommandExtension.parseTimestamp("2026-12-19T10:15:30", utc));
        assertEquals(ZonedDateTime.parse("2026-12-19T00:00:00Z"),
                PersistenceConsoleCommandExtension.parseTimestamp("2026-12-19", utc));
        assertNull(PersistenceConsoleCommandExtension.parseTimestamp("invalid", utc));
        assertNull(PersistenceConsoleCommandExtension.parseTimestamp("", utc));
        assertNull(PersistenceConsoleCommandExtension.parseTimestamp("+99999999999999999w", utc));
        assertNull(PersistenceConsoleCommandExtension.parseTimestamp("-99999999999999999w", utc));
    }

    @Test
    void queryHandlesExceptionDuringLazyResultIteration() {
        QueryablePersistenceService jdbc = mock(QueryablePersistenceService.class);
        when(jdbc.getId()).thenReturn("jdbc");
        when(persistenceServiceRegistry.get("jdbc")).thenReturn(jdbc);

        Iterable<HistoricItem> failingIterable = () -> {
            throw new IllegalStateException("database connection lost");
        };
        when(jdbc.query(any(FilterCriteria.class), isNull())).thenReturn(failingIterable);

        extension.execute(new String[] { "query", "jdbc", "SomeItem" }, console);

        assertTrue(output.stream().anyMatch(
                l -> l.contains("Failed to query 'jdbc' for 'SomeItem'") && l.contains("database connection lost")));
    }

    @Test
    void tabCompletionSuggestsSubcommandsServicesItemsAndOptions() {
        QueryablePersistenceService jdbc = mock(QueryablePersistenceService.class);
        when(jdbc.getId()).thenReturn("jdbc");
        when(persistenceServiceRegistry.getAll()).thenReturn(Set.of(jdbc));
        when(itemRegistry.getItems()).thenReturn(List.of(new NumberItem("Temp"), new SwitchItem("Light")));

        List<String> subCmds = new ArrayList<>();
        extension.complete(new String[] { "" }, 0, 0, subCmds);
        assertTrue(subCmds.stream().map(String::trim).toList().containsAll(List.of("services", "items", "query")));

        List<String> services = new ArrayList<>();
        extension.complete(new String[] { "query", "" }, 1, 0, services);
        assertTrue(services.stream().map(String::trim).toList().containsAll(List.of("default", "jdbc")));

        List<String> items = new ArrayList<>();
        extension.complete(new String[] { "query", "jdbc", "" }, 2, 0, items);
        assertTrue(items.stream().map(String::trim).toList().containsAll(List.of("Light", "Temp")));

        List<String> orders = new ArrayList<>();
        extension.complete(new String[] { "query", "jdbc", "Temp", "--order", "" }, 4, 0, orders);
        assertTrue(orders.stream().map(String::trim).toList().containsAll(List.of("asc", "desc")));

        List<String> times = new ArrayList<>();
        extension.complete(new String[] { "query", "jdbc", "Temp", "--from", "" }, 4, 0, times);
        assertTrue(times.stream().map(String::trim).toList().containsAll(List.of("now", "-1h", "-24h", "-7d")));

        List<String> afterLimit = new ArrayList<>();
        assertFalse(extension.complete(new String[] { "query", "jdbc", "Temp", "--limit", "" }, 4, 0, afterLimit));
        assertTrue(afterLimit.isEmpty());
    }

    private static HistoricItem createHistoricItem(String name, State state, Instant instant) {
        return new HistoricItem() {
            @Override
            public Instant getInstant() {
                return instant;
            }

            @Override
            public ZonedDateTime getTimestamp() {
                return instant.atZone(ZoneOffset.UTC);
            }

            @Override
            public State getState() {
                return state;
            }

            @Override
            public String getName() {
                return name;
            }
        };
    }
}
