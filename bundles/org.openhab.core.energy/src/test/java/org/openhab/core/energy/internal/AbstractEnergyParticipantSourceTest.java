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

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.common.registry.RegistryChangeListener;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.spi.DeclarationOrigin;
import org.openhab.core.energy.spi.ParticipantDeclaration;

/**
 * Tests what a reader sees of the blocks of a source while the source changes.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class AbstractEnergyParticipantSourceTest {

    private static final EnergyConsumer HEATING = EnergyConsumer.of("heating", "Heating_Switch", SimpleProfile.plain(),
            1);

    private final EnergyParticipantRegistryImpl registry = new EnergyParticipantRegistryImpl();
    private final ExecutorService executor = Executors.newFixedThreadPool(2);

    private static final class TestSource extends AbstractEnergyParticipantSource {

        TestSource(String sourceId) {
            super(sourceId, DeclarationOrigin.EXPLICIT);
        }
    }

    private static boolean await(CountDownLatch latch) {
        try {
            return latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static List<String> idsOf(Iterable<? extends EnergyParticipant> participants) {
        List<String> ids = new ArrayList<>();
        participants.forEach(participant -> ids.add(participant.id()));
        return ids;
    }

    @AfterEach
    public void stopThreads() {
        executor.shutdownNow();
    }

    @Test
    public void anIdentityBlockedAgainInTheChangeThatLiftedItsBlockNeverReadsAsFree() throws Exception {
        TestSource source = new TestSource("metadata");
        for (int other = 0; other < 50; other++) {
            source.block("device" + other);
        }
        source.block("heating");
        AtomicBoolean changing = new AtomicBoolean(true);
        CountDownLatch reading = new CountDownLatch(1);
        Future<Boolean> alwaysBlocked = executor.submit(() -> {
            reading.countDown();
            while (changing.get()) {
                if (!source.getBlockedParticipants().contains("heating")) {
                    return false;
                }
            }
            return true;
        });
        assertThat(await(reading), is(true));

        try {
            for (int round = 0; round < 50_000 && !alwaysBlocked.isDone(); round++) {
                source.atomically(() -> {
                    source.unblock("heating");
                    source.block("heating");
                });
            }
        } finally {
            changing.set(false);
        }

        assertThat(alwaysBlocked.get(10, TimeUnit.SECONDS), is(true));
    }

    @Test
    public void aListenerReadsTheBlocksWhileAnotherThreadIsInTheMiddleOfAChange() throws Exception {
        TestSource source = new TestSource("metadata");
        registry.addProvider(source);
        source.block("boiler");
        CountDownLatch changing = new CountDownLatch(1);
        CountDownLatch read = new CountDownLatch(1);
        List<Future<Boolean>> changes = new CopyOnWriteArrayList<>();
        List<Object> seen = new CopyOnWriteArrayList<>();
        registry.addRegistryChangeListener(new RegistryChangeListener<>() {
            @Override
            public void added(ParticipantDeclaration element) {
                changes.add(executor.submit(() -> source.atomicallyCompute(() -> {
                    changing.countDown();
                    return await(read);
                })));
                if (await(changing)) {
                    seen.add(source.getBlockedParticipants());
                    seen.add(idsOf(registry.getParticipants()));
                }
                read.countDown();
            }

            @Override
            public void removed(ParticipantDeclaration element) {
            }

            @Override
            public void updated(ParticipantDeclaration oldElement, ParticipantDeclaration element) {
            }
        });

        source.declare(HEATING);

        assertThat(seen, contains(Set.of("boiler"), List.of("heating")));
        assertThat(changes, hasSize(1));
        assertThat("the read did not wait for the change to end", changes.getFirst().get(10, TimeUnit.SECONDS),
                is(true));
    }

    @Test
    public void registryReadsFromWithinChangesOfTwoSourcesDoNotWaitForEachOther() throws Exception {
        List<TestSource> sources = List.of(new TestSource("metadata"), new TestSource("binding"));
        sources.forEach(registry::addProvider);
        sources.forEach(source -> source.block("boiler"));
        CountDownLatch bothChanging = new CountDownLatch(sources.size());
        CountDownLatch bothRead = new CountDownLatch(sources.size());
        List<Future<List<String>>> reads = new ArrayList<>();
        for (TestSource source : sources) {
            reads.add(executor.submit(() -> source.atomicallyCompute(() -> {
                source.declare(HEATING);
                bothChanging.countDown();
                await(bothChanging);
                List<String> ids = idsOf(registry.getParticipants());
                // neither change may end, and announce its declaration, before the other has read
                bothRead.countDown();
                await(bothRead);
                return ids;
            })));
        }

        for (Future<List<String>> read : reads) {
            assertThat(read.get(10, TimeUnit.SECONDS), is(empty()));
        }
        assertThat(idsOf(registry.getParticipants()), contains("heating"));
    }
}
