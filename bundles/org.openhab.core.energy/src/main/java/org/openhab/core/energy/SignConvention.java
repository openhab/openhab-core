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

/**
 * The sign convention for every reading, setpoint and derived figure: grid positive = export, PV positive =
 * producing, battery positive = charging, consumers positive = consuming. A setpoint takes the sign of its provider's
 * reading; a device that counts the other way round is normalized at the edge, see {@link EnergyProvider#invert()}.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public final class SignConvention {

    private SignConvention() {
    }

    /**
     * Normalizes a raw device reading or setpoint onto the site convention.
     *
     * @param rawWatts the value as the device reports or accepts it
     * @param invert whether the device counts the opposite way round
     * @return the value in the site convention
     */
    public static double normalize(double rawWatts, boolean invert) {
        return invert ? -rawWatts : rawWatts;
    }

    /**
     * Returns the coefficient a provider role's reading carries in the site-load identity {@code siteLoad =
     * production - battery - grid}: what the consumers of the site are drawing, given what is produced, what the
     * battery is absorbing and what crosses the grid connection.
     *
     * @param role the provider role
     */
    public static int siteLoadCoefficient(ProviderRole role) {
        return switch (role) {
            case PV, WIND, GENERATOR, PRODUCER -> 1;
            case BATTERY, GRID -> -1;
        };
    }

    /**
     * Returns the load the consumers of the site are drawing.
     *
     * @param productionWatts what is produced on site, by PV and by every other producer, positive while producing
     * @param batteryWatts the battery power, positive while charging
     * @param gridWatts the grid power, positive while exporting
     */
    public static double siteLoadWatts(double productionWatts, double batteryWatts, double gridWatts) {
        return siteLoadCoefficient(ProviderRole.PV) * productionWatts
                + siteLoadCoefficient(ProviderRole.BATTERY) * batteryWatts
                + siteLoadCoefficient(ProviderRole.GRID) * gridWatts;
    }

    /**
     * Returns how much load a provider's own power counts as - the quantity an electrical-limit floor books against the
     * site's limits.
     *
     * @param role the provider role
     * @param providerWatts the provider's power in the site convention
     */
    public static double loadWatts(ProviderRole role, double providerWatts) {
        return role == ProviderRole.BATTERY ? providerWatts : -providerWatts;
    }

    /**
     * Returns how much load a participant's own power counts as: a consumer's power is load as it stands, a provider's
     * follows {@link #loadWatts(ProviderRole, double)}.
     *
     * @param participant the participant
     * @param watts the participant's power in the site convention
     */
    public static double loadWatts(EnergyParticipant participant, double watts) {
        return participant instanceof EnergyProvider provider ? loadWatts(provider.role(), watts) : watts;
    }
}
