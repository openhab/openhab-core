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
package org.openhab.core.energy.spi;

import java.util.Collection;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.EnergyParticipant;

/**
 * The programmatic declaration mechanism: describe a participant in code instead of in item metadata.
 * <p>
 * When several contributors make a statement about the same participant id, the one whose contributor id sorts first
 * (natural {@link String} order) is the effective one; the others are kept and take over when it withdraws.
 * <p>
 * A contribution stays until it is withdrawn: it is not bound to the bundle of the caller. An add-on calls
 * {@link #withdrawAll(String)} when it stops.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface EnergyParticipantContributor {

    /**
     * Contributes a participant, replacing this contributor's previous contribution of the same participant id.
     *
     * @param contributorId identifies the contributing script or add-on
     * @param participant the participant to contribute
     * @return {@code true} if this contributor's statement is the effective one, {@code false} if another contributor's
     *         statement takes precedence - in which case this one is still recorded
     * @throws IllegalArgumentException if the contributor id is blank, which is programmer error rather than a runtime
     *             condition
     */
    boolean declare(String contributorId, EnergyParticipant participant);

    /**
     * Withdraws this contributor's statement about a participant.
     *
     * @param contributorId identifies the contributing script or add-on
     * @param participantId the id of the participant to withdraw
     * @return {@code true} if a statement of this contributor was withdrawn, {@code false} if it had made none
     */
    boolean withdraw(String contributorId, String participantId);

    /**
     * Withdraws every participant of a contributor.
     *
     * @param contributorId identifies the contributing script or add-on
     * @return the number of withdrawn participants
     */
    int withdrawAll(String contributorId);

    /**
     * Returns the participants currently contributed by a contributor.
     *
     * @param contributorId identifies the contributing script or add-on
     */
    Collection<EnergyParticipant> getContributions(String contributorId);
}
