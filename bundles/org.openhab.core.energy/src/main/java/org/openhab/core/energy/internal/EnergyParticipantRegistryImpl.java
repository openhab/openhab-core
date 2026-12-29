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
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.DeclarationProblem;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyParticipantRegistry;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.internal.metadata.MetadataParticipantSource;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * Answers from what the user declared in Item metadata at the moment of the call.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = EnergyParticipantRegistry.class)
public class EnergyParticipantRegistryImpl implements EnergyParticipantRegistry {

    private final MetadataParticipantSource source;

    @Activate
    public EnergyParticipantRegistryImpl(final @Reference MetadataParticipantSource source) {
        this.source = source;
    }

    @Override
    public Collection<EnergyParticipant> getParticipants() {
        return source.getSnapshot().participants();
    }

    @Override
    public @Nullable EnergyParticipant getParticipant(String participantId) {
        return getParticipants().stream().filter(participant -> participant.id().equals(participantId)).findFirst()
                .orElse(null);
    }

    @Override
    public Collection<EnergyProvider> getProviders() {
        return getParticipants().stream().filter(EnergyProvider.class::isInstance).map(EnergyProvider.class::cast)
                .toList();
    }

    @Override
    public List<DeclarationProblem> getProblems() {
        return source.getSnapshot().problems();
    }
}
