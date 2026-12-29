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
package org.openhab.core.energy.internal;

import java.util.Collection;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.DeclarationProblem;
import org.openhab.core.energy.EnergyParticipant;

/**
 * Everything that is declared at one moment. It never changes, so whoever reads it sees the change of one declaration
 * whole or not at all. Several declarations that change together give a snapshot each.
 *
 * @param participants the declared participants, one per id
 * @param problems what is wrong with the declarations
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public record DeclarationSnapshot(Collection<EnergyParticipant> participants, List<DeclarationProblem> problems) {

    /** The snapshot when nothing is declared. */
    public static final DeclarationSnapshot EMPTY = new DeclarationSnapshot(List.of(), List.of());

    /** Copies what it is given. */
    public DeclarationSnapshot {
        participants = List.copyOf(participants);
        problems = List.copyOf(problems);
    }
}
