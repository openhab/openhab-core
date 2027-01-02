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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * A source of energy on the site: the grid connection, PV production, a battery, or another producer such as a wind
 * turbine or a generator.
 * <p>
 * Readings are signed grid positive = export, production positive = producing, battery positive = charging. The Item
 * keeps the sign of the device: whoever reads it negates the value when {@link #invert()} is set.
 * <p>
 * Only openHAB creates this. More components will follow, so use the accessors and neither the constructor nor a record
 * pattern.
 *
 * @param id the stable participant id
 * @param itemName the Item holding the live power reading
 * @param role the role this provider plays
 * @param socItemName the Item holding the state of charge, or {@code null} if none is declared
 * @param invert whether the device counts the opposite way round to the sign convention
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record EnergyProvider(String id, String itemName, ProviderRole role, @Nullable String socItemName,
        boolean invert) implements EnergyParticipant {

    /**
     * Validates the provider.
     *
     * @throws IllegalArgumentException if the id or an Item name is blank
     */
    public EnergyProvider {
        id = requireText(id, "id");
        itemName = requireText(itemName, "itemName");
        String soc = socItemName;
        if (soc != null) {
            socItemName = requireText(soc, "socItemName");
        }
    }

    private static String requireText(String value, String name) {
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return trimmed;
    }
}
