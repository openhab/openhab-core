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

import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.common.registry.Provider;

/**
 * A place energy participant declarations come from.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface EnergyParticipantSource extends Provider<ParticipantDeclaration> {

    /** Returns the stable id of this source, which no other source has: a second source with it is ignored. */
    String getSourceId();

    /** Returns the origin every declaration of this source carries. */
    default DeclarationOrigin getOrigin() {
        return DeclarationOrigin.CONTRIBUTED;
    }

    /**
     * Returns the participant identities this source has a declaration for that it cannot read. The registry leaves
     * such a participant out instead of promoting a less authoritative declaration.
     */
    default Set<String> getBlockedParticipants() {
        return Set.of();
    }

    /**
     * Returns the blocked participant identities, each with the name of the Item that carries the unreadable
     * declaration. Defaults to the identity itself for a source that cannot tell.
     */
    default Map<String, String> getBlockedItems() {
        return getBlockedParticipants().stream().collect(Collectors.toMap(id -> id, id -> id));
    }

    /**
     * Returns the {@code service.ranking} this source registers at, which breaks ties between two contributed
     * statements about one participant.
     */
    default int getServiceRanking() {
        return 0;
    }
}
