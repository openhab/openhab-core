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
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;

/**
 * Tests how one {@code energy} item-metadata entry is read.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EnergyMetadataParserTest {

    private static EnergyParticipant parse(String itemName, String value, Map<String, Object> configuration)
            throws EnergyMetadataParseException {
        return EnergyMetadataParser.parse(itemName, value, configuration, new ArrayList<>());
    }

    private static String refusal(String value, Map<String, Object> configuration) {
        return String.valueOf(
                assertThrows(EnergyMetadataParseException.class, () -> parse("Battery_Power", value, configuration))
                        .getMessage());
    }

    @Test
    public void gridSolarAndBatteryAreDeclaredAsProviders() throws EnergyMetadataParseException {
        assertThat(parse("Grid_Power", "provider", Map.of("role", "grid")),
                is(new EnergyProvider("Grid_Power", "Grid_Power", ProviderRole.GRID, null, false)));
        assertThat(parse("Solar_Power", "Provider", Map.of("role", "Solar")),
                is(new EnergyProvider("Solar_Power", "Solar_Power", ProviderRole.PV, null, false)));
        assertThat(
                parse("Battery_Power", "provider",
                        Map.of("id", "battery", "role", "battery", "soc", "Battery_Level", "invert", true)),
                is(new EnergyProvider("battery", "Battery_Power", ProviderRole.BATTERY, "Battery_Level", true)));
    }

    @Test
    public void aFlagIsReadFromABooleanOrFromText() throws EnergyMetadataParseException {
        for (Object declared : List.of(true, "true", "TRUE", false, "False", "")) {
            assertThat(parse("Battery_Power", "provider", Map.of("role", "battery", "invert", declared)),
                    is(new EnergyProvider("Battery_Power", "Battery_Power", ProviderRole.BATTERY, null,
                            "true".equalsIgnoreCase(declared.toString()))));
        }
    }

    @Test
    public void aFlagThatIsNeitherTrueNorFalseIsRefused() {
        assertThat(refusal("provider", Map.of("role", "battery", "invert", "yes")),
                is("invert must be true or false, not 'yes'"));
    }

    @Test
    public void aValueOtherThanProviderIsRefused() {
        assertThat(refusal("consumer", Map.of()), is("the value must be 'provider', not 'consumer'"));
        assertThat(refusal("", Map.of()), is("the value must be 'provider', not ''"));
    }

    @Test
    public void aProviderWithoutAReadableRoleIsToldTheRoles() {
        String roles = "grid, pv, battery, wind, generator or producer";
        assertThat(refusal("provider", Map.of()), is("provider needs a role: " + roles));
        assertThat(refusal("provider", Map.of("role", "windmill")), is("unknown role 'windmill', use " + roles));
    }

    @Test
    public void anUnknownKeyIsReportedButDoesNotDropTheDeclaration() throws EnergyMetadataParseException {
        List<String> warnings = new ArrayList<>();
        EnergyMetadataParser.parse("Grid_Power", "provider", Map.of("role", "grid", "Soc", "Some_Item"), warnings);
        assertThat(warnings, contains("unknown key 'Soc' is ignored"));
    }
}
