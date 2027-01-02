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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.DeclarationProblem;
import org.openhab.core.energy.EnergyParticipantRegistry;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.io.console.Console;

/**
 * Tests the energy console commands.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EnergyConsoleCommandExtensionTest {

    private final EnergyParticipantRegistry registryMock = mock(EnergyParticipantRegistry.class);
    private final Console consoleMock = mock(Console.class);
    private final EnergyConsoleCommandExtension extension = new EnergyConsoleCommandExtension(registryMock);

    @Test
    public void listShowsEverythingThatIsDeclared() {
        when(registryMock.getParticipants()).thenReturn(
                List.of(new EnergyProvider("battery", "Battery_Power", ProviderRole.BATTERY, "Battery_Level", true),
                        new EnergyProvider("main", "Grid_Power", ProviderRole.GRID, null, false)));

        extension.execute(new String[] { "list" }, consoleMock);

        verify(consoleMock).println("battery (battery, Item Battery_Power, soc Battery_Level, inverted)");
        verify(consoleMock).println("main (grid, Item Grid_Power)");
    }

    @Test
    public void problemsNamesTheItemAndMarksAWarning() {
        when(registryMock.getProblems())
                .thenReturn(List.of(new DeclarationProblem("Grid_Power", false, "unknown key 'typo' is ignored"),
                        new DeclarationProblem("Wind_Power", true, "unknown role 'windmill'")));

        extension.execute(new String[] { "problems" }, consoleMock);

        verify(consoleMock).println("Item Grid_Power (warning): unknown key 'typo' is ignored");
        verify(consoleMock).println("Item Wind_Power: unknown role 'windmill'");
    }

    @Test
    public void nothingToShowIsSaid() {
        when(registryMock.getParticipants()).thenReturn(List.of());
        when(registryMock.getProblems()).thenReturn(List.of());

        extension.execute(new String[] { "list" }, consoleMock);
        extension.execute(new String[] { "problems" }, consoleMock);

        verify(consoleMock).println("No energy participants are declared.");
        verify(consoleMock).println("No energy declaration has a problem.");
    }

    @Test
    public void anythingElsePrintsTheUsage() {
        extension.execute(new String[] { "nonsense" }, consoleMock);

        verify(consoleMock).printUsage(contains("energy list"));
        verify(consoleMock).printUsage(contains("energy problems"));
    }
}
