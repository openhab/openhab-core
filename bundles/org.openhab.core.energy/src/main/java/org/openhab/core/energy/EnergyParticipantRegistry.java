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

import java.util.Collection;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * The single place to ask which energy participants exist. The answer changes when a declaration does and nobody is
 * told, so ask again instead of keeping it. While an {@code .items} file is loaded again, the declarations in it
 * go away and come back one by one, so a participant can be missing for a moment.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface EnergyParticipantRegistry {

    /** Returns the participants in the order of their ids, one per id. */
    Collection<EnergyParticipant> getParticipants();

    /**
     * Returns the participant with the given id.
     *
     * @param participantId the participant id
     */
    @Nullable
    EnergyParticipant getParticipant(String participantId);

    /** Returns the providers in the order of their ids. */
    Collection<EnergyProvider> getProviders();

    /** Returns what is wrong with the declarations, in the order of the Item names. */
    List<DeclarationProblem> getProblems();
}
