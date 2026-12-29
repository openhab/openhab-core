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
 * Anything that takes part in energy management, for now an {@link EnergyProvider}. More types will follow, so a switch
 * over them needs a default.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public sealed interface EnergyParticipant permits EnergyProvider {

    /** Returns the stable identifier of this participant, unique across all participants of a site. */
    String id();

    /**
     * Returns the name of the Item this participant is attached to: the power reading for a provider. Nothing checks
     * that the Item exists.
     */
    String itemName();
}
