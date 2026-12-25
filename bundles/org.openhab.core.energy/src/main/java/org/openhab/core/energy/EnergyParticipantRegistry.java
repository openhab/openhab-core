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
import org.openhab.core.common.registry.Registry;
import org.openhab.core.energy.spi.ParticipantDeclaration;

/**
 * The single place to ask which energy participants exist. The inherited {@link Registry} methods expose every
 * declaration; the {@code getParticipants()} family exposes the effective participants, one per id, resolved by origin
 * rank, then the ranking the source states
 * ({@link org.openhab.core.energy.spi.EnergyParticipantSource#getServiceRanking()}), then source id; the OSGi
 * {@code service.ranking} property is not read. The registry has no managed provider, so {@link Registry#add},
 * {@link Registry#update} and {@link Registry#remove} throw {@link IllegalStateException}.
 * <p>
 * Listeners hear of declarations. A source can also block an identity whose declaration it cannot read, which changes
 * the effective participants without a declaration changing, so read the effective participants when they are needed
 * instead of deriving them from the events.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface EnergyParticipantRegistry extends Registry<ParticipantDeclaration, String> {

    /** Returns the effective participants, one per participant id. */
    Collection<EnergyParticipant> getParticipants();

    /**
     * Returns the effective participant with the given id.
     *
     * @param participantId the participant id
     */
    @Nullable
    EnergyParticipant getParticipant(String participantId);

    /** Returns the effective providers. */
    Collection<EnergyProvider> getProviders();

    /** Returns the effective consumers in {@link EnergyConsumer#PRIORITY_ORDER}. */
    List<EnergyConsumer> getConsumers();

    /**
     * Returns the declaration a participant is currently taken from.
     *
     * @param participantId the participant id
     */
    @Nullable
    ParticipantDeclaration getEffectiveDeclaration(String participantId);

    /**
     * Returns every declaration of a participant, from the most to the least authoritative.
     *
     * @param participantId the participant id
     */
    List<ParticipantDeclaration> getDeclarations(String participantId);
}
