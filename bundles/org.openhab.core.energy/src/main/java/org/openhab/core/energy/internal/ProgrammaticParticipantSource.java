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

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.spi.DeclarationOrigin;
import org.openhab.core.energy.spi.EnergyParticipantContributor;
import org.openhab.core.energy.spi.EnergyParticipantSource;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Participants described programmatically, by an add-on or a user script.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = { EnergyParticipantSource.class, EnergyParticipantContributor.class })
public class ProgrammaticParticipantSource extends AbstractEnergyParticipantSource
        implements EnergyParticipantContributor {

    public static final String SOURCE_ID = "programmatic";

    private final Logger logger = LoggerFactory.getLogger(ProgrammaticParticipantSource.class);

    /**
     * Every statement made about a participant, by participant id and then by contributor id ascending, so that the
     * first entry of the inner map is the effective one.
     */
    private final Map<String, NavigableMap<String, EnergyParticipant>> statementsByParticipantId = new ConcurrentHashMap<>();

    public ProgrammaticParticipantSource() {
        super(SOURCE_ID, DeclarationOrigin.CONTRIBUTED);
    }

    /** Withdraws every contribution, so that stopping the framework does not leave participants behind. */
    @Deactivate
    protected void deactivate() {
        atomically(() -> {
            withdrawAll();
            statementsByParticipantId.clear();
        });
    }

    @Override
    public boolean declare(String contributorId, EnergyParticipant participant) {
        String contributor = requireContributorId(contributorId);
        return atomicallyCompute(() -> {
            NavigableMap<String, EnergyParticipant> statements = statementsByParticipantId
                    .computeIfAbsent(participant.id(), id -> new ConcurrentSkipListMap<>());
            if (statements != null) {
                statements.put(contributor, participant);
            }
            logger.debug("Contributor '{}' declares energy participant '{}'", contributor, participant.id());
            return publishEffective(participant.id()).filter(contributor::equals).isPresent();
        });
    }

    @Override
    public boolean withdraw(String contributorId, String participantId) {
        String contributor = requireContributorId(contributorId);
        return atomicallyCompute(() -> {
            NavigableMap<String, EnergyParticipant> statements = statementsByParticipantId.get(participantId);
            if (statements == null || statements.remove(contributor) == null) {
                return false;
            }
            if (statements.isEmpty()) {
                statementsByParticipantId.remove(participantId);
                withdraw(participantId);
            } else {
                publishEffective(participantId);
            }
            return true;
        });
    }

    @Override
    public int withdrawAll(String contributorId) {
        String contributor = requireContributorId(contributorId);
        int count = 0;
        for (String participantId : List.copyOf(statementsByParticipantId.keySet())) {
            if (withdraw(contributor, participantId)) {
                count++;
            }
        }
        logger.debug("Contributor '{}' withdrew {} energy participants", contributor, count);
        return count;
    }

    @Override
    public Collection<EnergyParticipant> getContributions(String contributorId) {
        String contributor = requireContributorId(contributorId);
        Collection<EnergyParticipant> contributions = new ArrayList<>();
        for (NavigableMap<String, EnergyParticipant> statements : statementsByParticipantId.values()) {
            EnergyParticipant contributed = statements.get(contributor);
            if (contributed != null) {
                contributions.add(contributed);
            }
        }
        return contributions;
    }

    /** Returns the contributor whose statement about a participant is the effective one. */
    @Nullable
    String getContributor(String participantId) {
        NavigableMap<String, EnergyParticipant> statements = statementsByParticipantId.get(participantId);
        Map.Entry<String, EnergyParticipant> first = statements == null ? null : statements.firstEntry();
        return first == null ? null : first.getKey();
    }

    /** Returns every contributor that has made a statement about a participant, effective one first. */
    List<String> getContributors(String participantId) {
        NavigableMap<String, EnergyParticipant> statements = statementsByParticipantId.get(participantId);
        return statements == null ? List.of() : List.copyOf(statements.keySet());
    }

    private Optional<String> publishEffective(String participantId) {
        NavigableMap<String, EnergyParticipant> statements = statementsByParticipantId.get(participantId);
        if (statements == null || statements.isEmpty()) {
            return Optional.empty();
        }
        Map.Entry<String, EnergyParticipant> effective = statements.firstEntry();
        declare(effective.getValue());
        return Optional.of(effective.getKey());
    }

    private static String requireContributorId(String contributorId) {
        String trimmed = contributorId.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("contributorId must not be blank");
        }
        return trimmed;
    }
}
