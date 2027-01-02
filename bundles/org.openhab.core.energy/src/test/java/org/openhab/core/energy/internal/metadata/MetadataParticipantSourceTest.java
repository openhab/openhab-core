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
package org.openhab.core.energy.internal.metadata;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.DeclarationProblem;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.internal.EnergyParticipantRegistryImpl;
import org.openhab.core.items.Metadata;
import org.openhab.core.items.MetadataKey;
import org.openhab.core.items.MetadataRegistry;

/**
 * Tests that the registry follows what the user declares in Item metadata, and that one bad declaration costs only
 * itself.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class MetadataParticipantSourceTest {

    /** What the metadata registry holds, which is what counts when an event says something else. */
    private final Map<MetadataKey, Metadata> held = new HashMap<>();

    private @NonNullByDefault({}) MetadataRegistry metadataRegistryMock;
    private @NonNullByDefault({}) MetadataParticipantSource source;
    private @NonNullByDefault({}) EnergyParticipantRegistryImpl registry;

    @BeforeEach
    public void setup() {
        metadataRegistryMock = mock(MetadataRegistry.class);
        when(metadataRegistryMock.stream()).thenAnswer(invocation -> List.copyOf(held.values()).stream());
        when(metadataRegistryMock.get(any())).thenAnswer(invocation -> held.get(invocation.getArgument(0)));
        source = new MetadataParticipantSource(metadataRegistryMock);
        registry = new EnergyParticipantRegistryImpl(source);
    }

    private static Metadata energy(String itemName, Map<String, Object> configuration) {
        return new Metadata(new MetadataKey("energy", itemName), "provider", configuration);
    }

    private void declare(String itemName, Map<String, Object> configuration) {
        Metadata metadata = energy(itemName, configuration);
        Metadata previous = held.put(metadata.getUID(), metadata);
        if (previous == null) {
            source.added(metadata);
        } else {
            source.updated(previous, metadata);
        }
    }

    private void delete(String itemName) {
        Metadata metadata = energy(itemName, Map.of());
        held.remove(metadata.getUID());
        source.removed(metadata);
    }

    private List<String> ids() {
        return registry.getParticipants().stream().map(EnergyParticipant::id).toList();
    }

    @Test
    public void whatIsDeclaredBeforeTheStartIsThereInTheOrderOfTheIds() {
        Metadata solar = energy("Solar_Power", Map.of("role", "solar"));
        Metadata grid = energy("Grid_Power", Map.of("role", "grid", "id", "main"));
        held.put(grid.getUID(), grid);
        held.put(solar.getUID(), solar);

        source.activate();

        EnergyProvider main = new EnergyProvider("main", "Grid_Power", ProviderRole.GRID, null, false);
        assertThat(ids(), contains("Solar_Power", "main"));
        assertThat(registry.getProviders(),
                contains(new EnergyProvider("Solar_Power", "Solar_Power", ProviderRole.PV, null, false), main));
        assertThat(registry.getParticipant("main"), is(main));
        assertThat(registry.getParticipant("Grid_Power"), is(nullValue()));
        assertThat(registry.getProblems(), is(empty()));
    }

    @Test
    public void aDeclarationThatIsMadeEditedOrDeletedIsFollowed() {
        source.activate();
        assertThat(ids(), is(empty()));

        declare("Grid_Power", Map.of("role", "grid"));
        assertThat(ids(), contains("Grid_Power"));

        declare("Grid_Power", Map.of("role", "grid", "id", "main"));
        assertThat(ids(), contains("main"));

        delete("Grid_Power");
        assertThat(ids(), is(empty()));
    }

    /** An .items file that is loaded again removes and adds the metadata of one Item after the other. */
    @Test
    public void anItemThatIsLoadedAgainIsMissingUntilItIsBack() {
        source.activate();
        declare("Battery_A", Map.of("role", "battery", "id", "battery"));
        declare("Battery_B", Map.of("role", "battery", "id", "battery"));
        declare("Grid_Power", Map.of("role", "grid"));
        Collection<EnergyParticipant> before = registry.getParticipants();
        List<DeclarationProblem> problemsBefore = registry.getProblems();

        delete("Grid_Power");
        assertThat(ids(), contains("battery"));
        declare("Grid_Power", Map.of("role", "grid"));

        delete("Battery_A");
        assertThat(registry.getParticipant("battery"),
                is(new EnergyProvider("battery", "Battery_B", ProviderRole.BATTERY, null, false)));
        declare("Battery_A", Map.of("role", "battery", "id", "battery"));

        assertThat(registry.getParticipants(), is(before));
        assertThat(registry.getProblems(), is(problemsBefore));
    }

    @Test
    public void aRefusedDeclarationIsAProblemUntilItIsCorrectedAndLeavesTheOthersAlone() {
        source.activate();
        declare("Grid_Power", Map.of("role", "grid"));
        declare("Wind_Power", Map.of());

        assertThat(ids(), contains("Grid_Power"));
        assertThat(registry.getProblems(), contains(new DeclarationProblem("Wind_Power", true,
                "provider needs a role: grid, pv, battery, wind, generator or producer")));

        declare("Wind_Power", Map.of("role", "wind"));
        assertThat(ids(), contains("Grid_Power", "Wind_Power"));
        assertThat(registry.getProblems(), is(empty()));
    }

    @Test
    public void anUnknownKeyIsAProblemButTheDeclarationStands() {
        source.activate();
        declare("Grid_Power", Map.of("role", "grid", "typo", "1"));

        assertThat(ids(), contains("Grid_Power"));
        assertThat(registry.getProblems(),
                contains(new DeclarationProblem("Grid_Power", false, "unknown key 'typo' is ignored")));
    }

    @Test
    public void aMisspelledRoleKeyIsNamedNextToTheRefusal() {
        source.activate();
        declare("Wind_Power", Map.of("Role", "wind"));

        assertThat(ids(), is(empty()));
        assertThat(registry.getProblems(),
                contains(new DeclarationProblem("Wind_Power", false, "unknown key 'Role' is ignored"),
                        new DeclarationProblem("Wind_Power", true,
                                "provider needs a role: grid, pv, battery, wind, generator or producer")));
    }

    @Test
    public void theFirstItemByNameHasASharedIdAndTheOtherTakesOverWhenItGoes() {
        source.activate();
        declare("Battery_B", Map.of("role", "battery", "id", "battery"));
        declare("Battery_A", Map.of("role", "battery", "id", "battery"));

        assertThat(registry.getParticipants(),
                contains(new EnergyProvider("battery", "Battery_A", ProviderRole.BATTERY, null, false)));
        assertThat(registry.getProblems(), contains(new DeclarationProblem("Battery_B", true,
                "id 'battery' is declared by item 'Battery_A' too, which keeps it")));

        delete("Battery_A");
        assertThat(registry.getParticipants(),
                contains(new EnergyProvider("battery", "Battery_B", ProviderRole.BATTERY, null, false)));
        assertThat(registry.getProblems(), is(empty()));
    }

    @Test
    public void anEventThatArrivesLateDoesNotBringBackWhatIsGone() {
        source.activate();
        declare("Grid_Power", Map.of("role", "grid"));
        delete("Grid_Power");

        source.added(energy("Grid_Power", Map.of("role", "grid")));

        assertThat(ids(), is(empty()));
    }

    @Test
    public void metadataOfAnotherNamespaceIsIgnored() {
        Metadata other = new Metadata(new MetadataKey("expire", "Grid_Power"), "provider", Map.of("role", "grid"));
        held.put(other.getUID(), other);
        source.activate();
        source.added(other);

        assertThat(ids(), is(empty()));
        assertThat(registry.getProblems(), is(empty()));
    }

    @Test
    public void stoppingEndsTheListening() {
        source.activate();
        source.deactivate();

        verify(metadataRegistryMock).addRegistryChangeListener(source);
        verify(metadataRegistryMock).removeRegistryChangeListener(source);
    }
}
