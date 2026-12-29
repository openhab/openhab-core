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
package org.openhab.core.energy;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

/**
 * Tests the invariants of the participant model data types.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ParticipantModelTest {

    @Test
    public void everyRoleButTheGridAndABatteryIsProduction() {
        assertThat(Arrays.stream(ProviderRole.values()).filter(ProviderRole::isProduction).toList(),
                contains(ProviderRole.PV, ProviderRole.WIND, ProviderRole.GENERATOR, ProviderRole.PRODUCER));
    }

    @Test
    public void providerRolesParseTheirAliasesInAnyCase() {
        for (ProviderRole role : ProviderRole.values()) {
            role.names().forEach(name -> assertThat(ProviderRole.parse(name), is(Optional.of(role))));
        }
        assertThat(ProviderRole.parse(" Solar "), is(Optional.of(ProviderRole.PV)));
        assertThat(ProviderRole.parse("windmill"), is(Optional.empty()));
    }

    @Test
    public void aProviderRefusesABlankName() {
        assertThrows(IllegalArgumentException.class,
                () -> new EnergyProvider(" ", "Grid_Power", ProviderRole.GRID, null, false));
        assertThrows(IllegalArgumentException.class,
                () -> new EnergyProvider("grid", "", ProviderRole.GRID, null, false));
        assertThrows(IllegalArgumentException.class,
                () -> new EnergyProvider("battery", "Battery_Power", ProviderRole.BATTERY, " ", false));
    }
}
