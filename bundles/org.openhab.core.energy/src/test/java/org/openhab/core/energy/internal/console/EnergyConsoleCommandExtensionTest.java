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
package org.openhab.core.energy.internal.console;

import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipantRegistry;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.internal.DeclarationStatusReporter;
import org.openhab.core.energy.spi.DeclarationOrigin;
import org.openhab.core.energy.spi.ParticipantDeclaration;
import org.openhab.core.io.console.Console;

/**
 * Tests the energy console commands.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
public class EnergyConsoleCommandExtensionTest {

    private static final EnergyConsumer WALLBOX = EnergyConsumer.of("wallbox", "Wallbox_Current",
            ControllableProfile.amperes(6, 32), 1);
    private static final EnergyProvider GRID = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);

    private @Mock @NonNullByDefault({}) EnergyParticipantRegistry registryMock;
    private @Mock @NonNullByDefault({}) DeclarationStatusReporter statusMock;
    private @Mock @NonNullByDefault({}) Console consoleMock;

    private @NonNullByDefault({}) EnergyConsoleCommandExtension extension;

    @BeforeEach
    public void setup() {
        extension = new EnergyConsoleCommandExtension(registryMock, statusMock);
    }

    @Test
    public void listNamesEveryParticipantWithItsItemAndSource() {
        when(registryMock.getParticipants()).thenReturn(List.of(GRID, WALLBOX));
        when(registryMock.getEffectiveDeclaration("wallbox"))
                .thenReturn(new ParticipantDeclaration("metadata", WALLBOX, DeclarationOrigin.EXPLICIT));
        when(registryMock.getEffectiveDeclaration("grid"))
                .thenReturn(new ParticipantDeclaration("metadata", GRID, DeclarationOrigin.EXPLICIT));

        extension.execute(new String[] { "list" }, consoleMock);

        verify(consoleMock).println("grid (grid, Item Grid_Power, priority 100, source metadata)");
        verify(consoleMock).println(
                "wallbox (consumer, controllable 6 A to 32 A, Item Wallbox_Current, priority 1, source metadata)");
    }

    @Test
    public void listSaysSoWhenNothingIsDeclared() {
        when(registryMock.getParticipants()).thenReturn(List.of());

        extension.execute(new String[] { "list" }, consoleMock);

        verify(consoleMock).println("No energy participants are declared.");
    }

    @Test
    public void problemsNamesTheItemAndTheReason() {
        when(statusMock.getRejections()).thenReturn(Map.of("Boiler_Switch", "unknown profile 'unicycle'"));

        extension.execute(new String[] { "problems" }, consoleMock);

        verify(consoleMock).println("Item Boiler_Switch: unknown profile 'unicycle'");
    }

    @Test
    public void problemsSaysSoWhenNothingWasRefused() {
        when(statusMock.getRejections()).thenReturn(Map.of());

        extension.execute(new String[] { "problems" }, consoleMock);

        verify(consoleMock).println("No energy declaration was refused.");
    }

    @Test
    public void anythingElsePrintsTheUsage() {
        extension.execute(new String[] { "nonsense" }, consoleMock);

        verify(consoleMock, atLeastOnce()).printUsage(contains("list"));
    }
}
