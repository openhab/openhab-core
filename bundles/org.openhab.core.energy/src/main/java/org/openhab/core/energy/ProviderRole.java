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

import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * The role an {@link EnergyProvider} plays on the site.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public enum ProviderRole {

    /** The grid connection. */
    GRID("grid"),

    /** Photovoltaic production. */
    PV("pv", "solar"),

    /** An electrical storage system. */
    BATTERY("battery", "storage"),

    /** A wind turbine. */
    WIND("wind"),

    /** A generator that runs on fuel, such as a genset or a combined heat and power unit. */
    GENERATOR("generator", "genset", "chp"),

    /** Any other production on site, such as a water turbine or a fuel cell. */
    PRODUCER("producer", "other");

    private final List<String> names;

    ProviderRole(String... names) {
        this.names = List.of(names);
    }

    /** Returns the canonical lower-case name of this role, plus any accepted aliases, first entry first. */
    public List<String> names() {
        return names;
    }

    /** Tests whether a provider of this role produces energy on site: every role but the grid and a battery. */
    public boolean isProduction() {
        return this != GRID && this != BATTERY;
    }

    /**
     * Resolves a user-supplied role name (canonical name or alias, case-insensitive) to a role.
     *
     * @param name the role name to resolve
     * @return the matching role, or {@link Optional#empty()} if the name is unknown
     */
    public static Optional<ProviderRole> parse(String name) {
        String normalized = name.trim().toLowerCase(Locale.ROOT);
        for (ProviderRole role : values()) {
            if (role.names.contains(normalized)) {
                return Optional.of(role);
            }
        }
        return Optional.empty();
    }
}
