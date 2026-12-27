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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.common.registry.ProviderChangeListener;
import org.openhab.core.common.registry.RegistryChangeListener;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.spi.DeclarationOrigin;
import org.openhab.core.energy.spi.EnergyParticipantSource;
import org.openhab.core.energy.spi.ParticipantDeclaration;

/**
 * Tests several declaration mechanisms coexisting, which of them is authoritative, and degradation when one goes away.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EnergyParticipantRegistryImplTest {

    private static final EnergyConsumer HEATING = EnergyConsumer.of("heating", "Heating_Switch", SimpleProfile.plain(),
            1);
    private static final EnergyConsumer BOILER = EnergyConsumer.of("boiler", "Boiler_Switch", SimpleProfile.plain(), 2);
    private static final EnergyConsumer HEATING_AS_CONTRIBUTED = EnergyConsumer.of("heating", "Heating_Switch",
            SimpleProfile.plain(), 9);
    private static final EnergyProvider GRID = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);

    private @NonNullByDefault({}) EnergyParticipantRegistryImpl registry;
    private @NonNullByDefault({}) TestSource explicitSource;
    private @NonNullByDefault({}) TestSource contributedSource;

    private final List<ParticipantDeclaration> added = new ArrayList<>();
    private final List<ParticipantDeclaration> removed = new ArrayList<>();

    /** Mechanism-neutral stand-in for any source. */
    private static final class TestSource extends AbstractEnergyParticipantSource {

        TestSource(String sourceId, DeclarationOrigin origin) {
            super(sourceId, origin);
        }

        TestSource(String sourceId, DeclarationOrigin origin, int serviceRanking) {
            super(sourceId, origin, serviceRanking);
        }

        @Override
        public ParticipantDeclaration declare(EnergyParticipant participant) {
            return super.declare(participant);
        }

        @Override
        public boolean withdraw(String participantId) {
            return super.withdraw(participantId);
        }

        @Override
        public boolean block(String participantId) {
            return super.block(participantId);
        }

        @Override
        public boolean unblock(String participantId) {
            return super.unblock(participantId);
        }

        /** Declares what a corrected declaration says and lifts its block, as one change. */
        void correct(EnergyParticipant participant, Runnable beforeListenersHear) {
            atomically(() -> {
                declare(participant);
                unblock(participant.id());
                beforeListenersHear.run();
            });
        }
    }

    /** A source that hands out its id with spaces around it, which the interface does not forbid. */
    private static final class PaddedIdSource extends AbstractEnergyParticipantSource {

        PaddedIdSource(String sourceId, DeclarationOrigin origin) {
            super(sourceId, origin);
        }

        @Override
        public String getSourceId() {
            return " " + super.getSourceId() + " ";
        }
    }

    private static List<String> idsOf(Iterable<? extends EnergyParticipant> participants) {
        List<String> ids = new ArrayList<>();
        participants.forEach(participant -> ids.add(participant.id()));
        return ids;
    }

    @BeforeEach
    public void setup() {
        registry = new EnergyParticipantRegistryImpl();
        registry.addRegistryChangeListener(new RegistryChangeListener<>() {
            @Override
            public void added(ParticipantDeclaration element) {
                added.add(element);
            }

            @Override
            public void removed(ParticipantDeclaration element) {
                removed.add(element);
            }

            @Override
            public void updated(ParticipantDeclaration oldElement, ParticipantDeclaration element) {
            }
        });
        explicitSource = new TestSource("metadata", DeclarationOrigin.EXPLICIT);
        contributedSource = new TestSource("binding", DeclarationOrigin.CONTRIBUTED);
    }

    @Test
    public void participantsOfSeveralSourcesCoexist() {
        explicitSource.declare(HEATING);
        contributedSource.declare(GRID);
        registry.addProvider(explicitSource);
        registry.addProvider(contributedSource);

        assertThat(idsOf(registry.getParticipants()), containsInAnyOrder("heating", "grid"));
        assertThat(idsOf(registry.getProviders()), contains("grid"));
        assertThat(idsOf(registry.getConsumers()), contains("heating"));
    }

    @Test
    public void aDeclarationMadeAfterRegistrationIsVisibleImmediately() {
        registry.addProvider(contributedSource);
        assertThat(registry.getParticipants(), is(empty()));

        contributedSource.declare(BOILER);

        assertThat(idsOf(registry.getParticipants()), contains("boiler"));
        assertThat(added, hasSize(1));
    }

    @Test
    public void anExplicitDeclarationWinsOverAContributedOne() {
        explicitSource.declare(HEATING);
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        registry.addProvider(explicitSource);
        registry.addProvider(contributedSource);

        assertThat(registry.getAll(), hasSize(2));
        assertThat(idsOf(registry.getParticipants()), contains("heating"));
        assertThat(registry.getParticipant("heating"), is(HEATING));
        assertThat(Objects.requireNonNull(registry.getEffectiveDeclaration("heating")).sourceId(), is("metadata"));
        assertThat(registry.getDeclarations("heating").stream().map(ParticipantDeclaration::sourceId).toList(),
                contains("metadata", "binding"));
    }

    @Test
    public void aSecondDeclarationOfOneIdentityIsAFurtherStatementAndNeverAnError() {
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        registry.addProvider(contributedSource);
        assertThat(registry.getParticipant("heating"), is(HEATING_AS_CONTRIBUTED));

        explicitSource.declare(HEATING);
        registry.addProvider(explicitSource);

        assertThat("one participant, two statements", idsOf(registry.getParticipants()), contains("heating"));
        assertThat(registry.getDeclarations("heating"), hasSize(2));
        assertThat(registry.getParticipant("heating"), is(HEATING));
        assertThat("neither statement was rejected", removed, is(empty()));
    }

    @Test
    public void tiesBetweenContributedDeclarationsBreakOnServiceRanking() {
        TestSource lowRanked = new TestSource("aaa-addon", DeclarationOrigin.CONTRIBUTED, 5);
        TestSource highRanked = new TestSource("zzz-script", DeclarationOrigin.CONTRIBUTED, 50);
        lowRanked.declare(HEATING_AS_CONTRIBUTED);
        highRanked.declare(HEATING);

        registry.addProvider(lowRanked);
        registry.addProvider(highRanked);
        assertThat(Objects.requireNonNull(registry.getEffectiveDeclaration("heating")).sourceId(), is("zzz-script"));

        // the same two sources, registered the other way round on a restart
        EnergyParticipantRegistryImpl restarted = new EnergyParticipantRegistryImpl();
        restarted.addProvider(highRanked);
        restarted.addProvider(lowRanked);

        assertThat("registration order is not load-bearing",
                Objects.requireNonNull(restarted.getEffectiveDeclaration("heating")).sourceId(), is("zzz-script"));
    }

    @Test
    public void serviceRankingNeverLiftsAContributionOverExplicitMetadata() {
        TestSource loudContributor = new TestSource("binding", DeclarationOrigin.CONTRIBUTED, 1000);
        loudContributor.declare(HEATING_AS_CONTRIBUTED);
        explicitSource.declare(HEATING);
        registry.addProvider(loudContributor);
        registry.addProvider(explicitSource);

        assertThat(Objects.requireNonNull(registry.getEffectiveDeclaration("heating")).sourceId(), is("metadata"));
        assertThat(registry.getParticipant("heating"), is(HEATING));
    }

    @Test
    public void aContributorThatLeavesAndComesBackRestoresTheSameOutcome() {
        explicitSource.declare(HEATING);
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        registry.addProvider(explicitSource);
        registry.addProvider(contributedSource);
        assertThat(registry.getParticipant("heating"), is(HEATING));

        registry.removeProvider(contributedSource);
        assertThat(registry.getParticipant("heating"), is(HEATING));

        registry.addProvider(contributedSource);
        assertThat(registry.getParticipant("heating"), is(HEATING));
    }

    @Test
    public void theShadowedDeclarationTakesOverWhenItsSourceDisappears() {
        explicitSource.declare(HEATING);
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        registry.addProvider(explicitSource);
        registry.addProvider(contributedSource);

        registry.removeProvider(explicitSource);

        assertThat(registry.getParticipant("heating"), is(HEATING_AS_CONTRIBUTED));
        assertThat(Objects.requireNonNull(registry.getEffectiveDeclaration("heating")).sourceId(), is("binding"));
    }

    /** A block withdraws the source's own declaration and hides the contributed one instead of promoting it. */
    @Test
    public void aMalformedExplicitDeclarationBlocksTheParticipantInsteadOfPromotingTheContributedOne() {
        explicitSource.declare(HEATING);
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        registry.addProvider(explicitSource);
        registry.addProvider(contributedSource);

        explicitSource.block("heating");

        assertThat("the participant is left out, not taken over by somebody else", registry.getParticipant("heating"),
                is(nullValue()));
        assertThat(idsOf(registry.getParticipants()), is(empty()));
        assertThat("only the contributed statement is still on file", registry.getDeclarations("heating"),
                contains(new ParticipantDeclaration("binding", HEATING_AS_CONTRIBUTED, DeclarationOrigin.CONTRIBUTED)));
    }

    /** A source that implements the interface directly may hand out its live set of blocked identities. */
    @Test
    public void aBlockThatMovesWithinALiveSetIsSeen() {
        Set<String> liveBlocks = new HashSet<>(Set.of("heating"));
        EnergyParticipantSource liveSource = new EnergyParticipantSource() {
            @Override
            public String getSourceId() {
                return "live";
            }

            @Override
            public DeclarationOrigin getOrigin() {
                return DeclarationOrigin.EXPLICIT;
            }

            @Override
            public Set<String> getBlockedParticipants() {
                return liveBlocks;
            }

            @Override
            public Collection<ParticipantDeclaration> getAll() {
                return List.of();
            }

            @Override
            public void addProviderChangeListener(ProviderChangeListener<ParticipantDeclaration> listener) {
            }

            @Override
            public void removeProviderChangeListener(ProviderChangeListener<ParticipantDeclaration> listener) {
            }
        };
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        contributedSource.declare(GRID);
        registry.addProvider(liveSource);
        registry.addProvider(contributedSource);
        assertThat(idsOf(registry.getParticipants()), contains("grid"));

        liveBlocks.remove("heating");
        liveBlocks.add("grid");

        assertThat(idsOf(registry.getParticipants()), contains("heating"));
    }

    @Test
    public void theBlockLiftsWhenTheDeclarationIsFixed() {
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        registry.addProvider(explicitSource);
        registry.addProvider(contributedSource);
        explicitSource.block("heating");
        assertThat(registry.getParticipant("heating"), is(nullValue()));

        explicitSource.unblock("heating");
        explicitSource.declare(HEATING);

        assertThat(registry.getParticipant("heating"), is(HEATING));
        assertThat(registry.getDeclarations("heating").stream().map(ParticipantDeclaration::sourceId).toList(),
                contains("metadata", "binding"));
    }

    @Test
    public void aContributedBlockCannotDisableAnExplicitDeclaration() {
        explicitSource.declare(HEATING);
        registry.addProvider(explicitSource);
        registry.addProvider(contributedSource);

        contributedSource.block("heating");

        assertThat(registry.getParticipant("heating"), is(HEATING));
    }

    /** The source-id tie-break must not decide whether a device is steered at all. */
    @Test
    public void anEquallyAuthoritativeBlockStopsTheParticipant() {
        TestSource other = new TestSource("aaa-addon", DeclarationOrigin.CONTRIBUTED);
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        registry.addProvider(contributedSource);
        registry.addProvider(other);

        other.block("heating");

        assertThat(registry.getParticipant("heating"), is(nullValue()));
    }

    @Test
    public void aBlockDisappearsWithTheSourceThatHeldIt() {
        explicitSource.declare(HEATING);
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        registry.addProvider(explicitSource);
        registry.addProvider(contributedSource);
        explicitSource.block("heating");

        registry.removeProvider(explicitSource);

        assertThat(registry.getParticipant("heating"), is(HEATING_AS_CONTRIBUTED));
    }

    @Test
    public void unregisteringASourceRemovesItsParticipants() {
        explicitSource.declare(HEATING);
        contributedSource.declare(GRID);
        registry.addProvider(explicitSource);
        registry.addProvider(contributedSource);

        registry.removeProvider(contributedSource);

        assertThat(idsOf(registry.getParticipants()), contains("heating"));
        assertThat(removed, hasSize(1));
        assertThat(removed.getFirst().participantId(), is("grid"));
    }

    @Test
    public void withdrawingOneDeclarationLeavesTheRest() {
        explicitSource.declare(HEATING);
        explicitSource.declare(BOILER);
        registry.addProvider(explicitSource);

        explicitSource.withdraw("boiler");

        assertThat(idsOf(registry.getParticipants()), contains("heating"));
    }

    @Test
    public void consumersComeBackInPriorityOrder() {
        explicitSource.declare(BOILER);
        explicitSource.declare(HEATING);
        contributedSource.declare(GRID);
        registry.addProvider(explicitSource);
        registry.addProvider(contributedSource);

        assertThat(idsOf(registry.getConsumers()), contains("heating", "boiler"));
    }

    @Test
    public void anUndeclaredParticipantIsSimplyAbsent() {
        registry.addProvider(explicitSource);

        assertThat(registry.getParticipant("nothing"), is(nullValue()));
        assertThat(registry.getEffectiveDeclaration("nothing"), is(nullValue()));
        assertThat(registry.getDeclarations("nothing"), is(empty()));
    }

    @Test
    public void theRegistryIsNotWritable() {
        assertThrows(IllegalStateException.class,
                () -> registry.add(new ParticipantDeclaration("manual", HEATING, DeclarationOrigin.EXPLICIT)));
        assertThrows(IllegalStateException.class, () -> registry.remove("manual::heating"));
    }

    @Test
    public void aBlockTakesEffectOnTheNextReadEvenThoughNoDeclarationChanged() {
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        registry.addProvider(contributedSource);
        registry.addProvider(explicitSource);
        assertThat(registry.getParticipant("heating"), is(HEATING_AS_CONTRIBUTED));

        explicitSource.block("heating");
        assertThat(registry.getParticipant("heating"), is(nullValue()));

        explicitSource.unblock("heating");
        assertThat(registry.getParticipant("heating"), is(HEATING_AS_CONTRIBUTED));
    }

    @Test
    public void participantsComeBackInIdOrder() {
        explicitSource.declare(HEATING);
        explicitSource.declare(BOILER);
        contributedSource.declare(GRID);
        registry.addProvider(contributedSource);
        registry.addProvider(explicitSource);

        assertThat(idsOf(registry.getParticipants()), contains("boiler", "grid", "heating"));
    }

    @Test
    public void aChangeMadeByAListenerIsHeardAfterTheChangeThatCausedIt() {
        registry.addProvider(explicitSource);
        List<String> heard = new ArrayList<>();
        registry.addRegistryChangeListener(new RegistryChangeListener<>() {
            @Override
            public void added(ParticipantDeclaration element) {
                heard.add("added " + element.participantId());
                if ("heating".equals(element.participantId())) {
                    explicitSource.declare(BOILER);
                    heard.add("declared boiler");
                }
            }

            @Override
            public void removed(ParticipantDeclaration element) {
                heard.add("removed " + element.participantId());
            }

            @Override
            public void updated(ParticipantDeclaration oldElement, ParticipantDeclaration element) {
                heard.add("updated " + element.participantId());
            }
        });

        explicitSource.declare(HEATING);

        assertThat(heard, contains("added heating", "declared boiler", "added boiler"));
        assertThat(idsOf(registry.getParticipants()), contains("boiler", "heating"));
    }

    @Test
    public void aLiftedBlockHoldsUntilListenersHeardOfTheDeclarationThatReplacesIt() {
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        registry.addProvider(contributedSource);
        registry.addProvider(explicitSource);
        explicitSource.block("heating");
        List<String> seen = new ArrayList<>();

        explicitSource.correct(HEATING, () -> seen.add(String.valueOf(registry.getParticipant("heating"))));

        assertThat("no lower-ranked statement is taken in between", seen, contains("null"));
        assertThat(registry.getParticipant("heating"), is(HEATING));
    }

    @Test
    public void changesFromSeveralThreadsLeaveTheRegistryWithWhatTheSourceDeclares() throws InterruptedException {
        registry.addProvider(explicitSource);
        int threads = 4;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            for (int thread = 0; thread < threads; thread++) {
                String id = "device" + thread % 2;
                executor.execute(() -> {
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    for (int round = 0; round < 500; round++) {
                        explicitSource.declare(EnergyConsumer.of(id, id + "_Switch", SimpleProfile.plain(), round));
                        explicitSource.withdraw(id);
                    }
                    explicitSource.declare(EnergyConsumer.of(id, id + "_Switch", SimpleProfile.plain(), 1));
                });
            }
            start.countDown();
        } finally {
            executor.shutdown();
        }
        assertThat(executor.awaitTermination(30, TimeUnit.SECONDS), is(true));

        assertThat(registry.getAll(), hasSize(2));
        assertThat(List.copyOf(registry.getAll()), is(explicitSource.getAll().stream()
                .sorted(Comparator.comparing(ParticipantDeclaration::getUID)).toList()));
    }

    @Test
    public void aSecondSourceWithASourceIdInUseIsIgnored() {
        TestSource second = new TestSource("metadata", DeclarationOrigin.CONTRIBUTED);
        second.declare(HEATING_AS_CONTRIBUTED);
        registry.addProvider(explicitSource);

        registry.addProvider(second);

        assertThat(registry.getAll(), is(empty()));

        registry.removeProvider(second);
        explicitSource.declare(HEATING);

        assertThat(registry.getParticipant("heating"), is(HEATING));
    }

    @Test
    public void aSecondSourceWhoseIdDiffersOnlyInSurroundingSpacesIsIgnored() {
        PaddedIdSource second = new PaddedIdSource("metadata", DeclarationOrigin.CONTRIBUTED);
        second.declare(HEATING_AS_CONTRIBUTED);
        registry.addProvider(explicitSource);

        registry.addProvider(second);

        assertThat(registry.getAll(), is(empty()));
    }

    @Test
    public void theBlockOfASourceCountsWhenTheSourceHandsOutItsIdWithSpaces() {
        PaddedIdSource padded = new PaddedIdSource("metadata", DeclarationOrigin.EXPLICIT);
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        registry.addProvider(padded);
        registry.addProvider(contributedSource);

        padded.block("heating");

        assertThat(registry.getParticipant("heating"), is(nullValue()));
    }

    @Test
    public void aListenerThatFailsDoesNotKeepLaterChangesFromBeingHeard() {
        registry.addProvider(explicitSource);
        registry.addRegistryChangeListener(new RegistryChangeListener<>() {
            @Override
            public void added(ParticipantDeclaration element) {
                throw new IllegalStateException("a listener that fails");
            }

            @Override
            public void removed(ParticipantDeclaration element) {
            }

            @Override
            public void updated(ParticipantDeclaration oldElement, ParticipantDeclaration element) {
            }
        });

        explicitSource.declare(HEATING);
        explicitSource.declare(BOILER);

        assertThat(registry.getParticipant("heating"), is(HEATING));
        assertThat(registry.getParticipant("boiler"), is(BOILER));
    }

    @Test
    public void aSourceIdCannotHoldAColonSoThatNoTwoPairsOfIdsShareAUid() {
        assertThrows(IllegalArgumentException.class, () -> new TestSource("a::b", DeclarationOrigin.CONTRIBUTED));
        assertThrows(IllegalArgumentException.class, () -> new TestSource("a:", DeclarationOrigin.CONTRIBUTED));
        assertThrows(IllegalArgumentException.class, () -> new ParticipantDeclaration("a:",
                EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID), DeclarationOrigin.CONTRIBUTED));
    }
}
