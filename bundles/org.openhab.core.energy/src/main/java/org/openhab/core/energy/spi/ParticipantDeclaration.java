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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.common.registry.Identifiable;
import org.openhab.core.energy.EnergyParticipant;

/**
 * One statement, by one source, that a given {@link EnergyParticipant} exists. The source id, origin and ranking must
 * be those of the declaring source: the registry ranks the declarations about one participant by these values.
 *
 * @param sourceId the id of the {@link EnergyParticipantSource} that made this statement
 * @param participant the declared participant
 * @param origin whether the statement is a user's own or a contribution made on their behalf
 * @param serviceRanking the ranking the declaring source states ({@link EnergyParticipantSource#getServiceRanking()}),
 *            breaking ties between two contributed statements about one participant
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record ParticipantDeclaration(String sourceId, EnergyParticipant participant, DeclarationOrigin origin,
        int serviceRanking) implements Identifiable<String> {

    /** Separates the source id from the participant id in {@link #getUID()}. */
    public static final String UID_SEPARATOR = "::";

    /**
     * Validates the declaration.
     *
     * @throws IllegalArgumentException if the source id is blank or contains a colon
     */
    public ParticipantDeclaration {
        String trimmed = sourceId.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("sourceId must not be blank");
        }
        // With no colon in a source id, the first "::" of a UID always ends the source id.
        if (trimmed.indexOf(':') >= 0) {
            throw new IllegalArgumentException("sourceId must not contain ':' but was " + trimmed);
        }
        sourceId = trimmed;
    }

    /**
     * Creates a declaration by a source that states a ranking of zero.
     *
     * @param sourceId the id of the source that made this statement
     * @param participant the declared participant
     * @param origin whether the statement is a user's own or a contribution made on their behalf
     * @throws IllegalArgumentException if the source id is blank or contains a colon
     */
    public ParticipantDeclaration(String sourceId, EnergyParticipant participant, DeclarationOrigin origin) {
        this(sourceId, participant, origin, 0);
    }

    @Override
    public String getUID() {
        return sourceId + UID_SEPARATOR + participant.id();
    }

    /** Returns the id of the declared participant. */
    public String participantId() {
        return participant.id();
    }
}
