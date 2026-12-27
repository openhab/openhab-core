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
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.common.registry.AbstractRegistry;
import org.openhab.core.common.registry.Provider;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyParticipantRegistry;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.spi.EnergyParticipantSource;
import org.openhab.core.energy.spi.ParticipantDeclaration;
import org.osgi.service.component.ComponentContext;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Aggregates every {@link EnergyParticipantSource} into one view of the site's participants.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = EnergyParticipantRegistry.class)
public class EnergyParticipantRegistryImpl extends
        AbstractRegistry<ParticipantDeclaration, String, EnergyParticipantSource> implements EnergyParticipantRegistry {

    private final Logger logger = LoggerFactory.getLogger(EnergyParticipantRegistryImpl.class);

    /**
     * The fixed precedence chain: the more authoritative origin first, then the higher ranking the source states
     * ({@link EnergyParticipantSource#getServiceRanking()}), then the source id so that the order is total and
     * stateless. The OSGi {@code service.ranking} property is not read.
     */
    private static final Comparator<ParticipantDeclaration> BY_AUTHORITY = Comparator
            .comparingInt((ParticipantDeclaration declaration) -> declaration.origin().rank()).reversed()
            .thenComparing(Comparator.comparingInt(ParticipantDeclaration::serviceRanking).reversed())
            .thenComparing(ParticipantDeclaration::sourceId);

    /**
     * The sources themselves, kept because a block is a statement a source makes without a declaration to carry it, and
     * {@link AbstractRegistry} hands a registry only the elements.
     */
    private final Set<EnergyParticipantSource> sources = ConcurrentHashMap.newKeySet();

    /** Bumped on every change to the declarations, which is what invalidates the resolution. */
    private final AtomicLong generation = new AtomicLong();

    private volatile @Nullable Resolution resolution;

    /**
     * The effective declaration per participant id in id order, valid for one generation of the declarations and one
     * state of the blocks, which sources change without a declaration change.
     */
    private record Resolution(long generation, Map<String, Set<String>> blocks,
            Map<String, ParticipantDeclaration> effective) {
    }

    public EnergyParticipantRegistryImpl() {
        super(EnergyParticipantSource.class);
    }

    @Activate
    protected void activate(ComponentContext componentContext) {
        super.activate(componentContext.getBundleContext());
    }

    @Override
    @Deactivate
    protected void deactivate() {
        super.deactivate();
    }

    /** Returns the declarations of every source, by their id. */
    @Override
    public Collection<ParticipantDeclaration> getAll() {
        return super.getAll().stream().sorted(Comparator.comparing(ParticipantDeclaration::getUID)).toList();
    }

    @Override
    public Stream<ParticipantDeclaration> stream() {
        return getAll().stream();
    }

    @Override
    protected void notifyListenersAboutAddedElement(ParticipantDeclaration element) {
        generation.incrementAndGet();
        super.notifyListenersAboutAddedElement(element);
    }

    @Override
    protected void notifyListenersAboutRemovedElement(ParticipantDeclaration element) {
        generation.incrementAndGet();
        super.notifyListenersAboutRemovedElement(element);
    }

    @Override
    protected void notifyListenersAboutUpdatedElement(ParticipantDeclaration oldElement,
            ParticipantDeclaration element) {
        generation.incrementAndGet();
        super.notifyListenersAboutUpdatedElement(oldElement, element);
    }

    @Override
    public Collection<EnergyParticipant> getParticipants() {
        return resolve().values().stream().map(ParticipantDeclaration::participant).toList();
    }

    @Override
    public @Nullable EnergyParticipant getParticipant(String participantId) {
        ParticipantDeclaration declaration = resolve().get(participantId);
        return declaration == null ? null : declaration.participant();
    }

    @Override
    public Collection<EnergyProvider> getProviders() {
        return getParticipants().stream().filter(EnergyProvider.class::isInstance).map(EnergyProvider.class::cast)
                .toList();
    }

    @Override
    public List<EnergyConsumer> getConsumers() {
        return getParticipants().stream().filter(EnergyConsumer.class::isInstance).map(EnergyConsumer.class::cast)
                .sorted(EnergyConsumer.PRIORITY_ORDER).toList();
    }

    @Override
    public @Nullable ParticipantDeclaration getEffectiveDeclaration(String participantId) {
        return resolve().get(participantId);
    }

    @Override
    public List<ParticipantDeclaration> getDeclarations(String participantId) {
        return getAll().stream().filter(declaration -> declaration.participantId().equals(participantId))
                .sorted(BY_AUTHORITY).toList();
    }

    @Override
    protected void addProvider(Provider<ParticipantDeclaration> provider) {
        if (provider instanceof EnergyParticipantSource source) {
            String sourceId = idOf(source);
            synchronized (sources) {
                if (sources.stream().anyMatch(known -> idOf(known).equals(sourceId))) {
                    logger.warn(
                            "Energy participant source id '{}' is in use already, {} is ignored until it registers again",
                            sourceId, source.getClass().getName());
                    return;
                }
                sources.add(source);
            }
            generation.incrementAndGet();
        }
        super.addProvider(provider);
    }

    @Override
    protected void removeProvider(Provider<ParticipantDeclaration> provider) {
        if (provider instanceof EnergyParticipantSource source) {
            if (!sources.remove(source)) {
                return;
            }
            generation.incrementAndGet();
        }
        super.removeProvider(provider);
    }

    private Map<String, ParticipantDeclaration> resolve() {
        long current = generation.get();
        Map<String, Set<String>> blocks = currentBlocks();
        Resolution cached = resolution;
        if (cached != null && cached.generation() == current && cached.blocks().equals(blocks)) {
            return cached.effective();
        }
        Resolution fresh = new Resolution(current, blocks, resolveNow(blocks));
        resolution = fresh;
        return fresh.effective();
    }

    private Map<String, Set<String>> currentBlocks() {
        Map<String, Set<String>> blocks = new TreeMap<>();
        for (EnergyParticipantSource source : sources) {
            Set<String> blocked = source.getBlockedParticipants();
            String sourceId = idOf(source);
            if (!blocked.isEmpty()) {
                // Copied: a source that hands out its live set would otherwise never differ from the cached blocks.
                blocks.put(sourceId, Set.copyOf(blocked));
            }
        }
        return blocks;
    }

    private Map<String, ParticipantDeclaration> resolveNow(Map<String, Set<String>> blocks) {
        Map<String, ParticipantDeclaration> effective = new TreeMap<>();
        for (ParticipantDeclaration declaration : getAll()) {
            ParticipantDeclaration incumbent = effective.get(declaration.participantId());
            if (incumbent == null) {
                effective.put(declaration.participantId(), declaration);
            } else if (BY_AUTHORITY.compare(declaration, incumbent) < 0) {
                effective.put(declaration.participantId(), declaration);
                logger.debug("Participant '{}' is taken from source '{}', shadowing source '{}'",
                        declaration.participantId(), declaration.sourceId(), incumbent.sourceId());
            } else {
                logger.debug("Participant '{}' stays with source '{}', shadowing source '{}'",
                        declaration.participantId(), incumbent.sourceId(), declaration.sourceId());
            }
        }
        applyBlocks(effective, blocks);
        return Collections.unmodifiableMap(effective);
    }

    /**
     * Removes every identity a source has a declaration for and cannot read, unless the statement that survived
     * precedence is strictly more authoritative than the block.
     */
    private void applyBlocks(Map<String, ParticipantDeclaration> effective, Map<String, Set<String>> blocks) {
        for (EnergyParticipantSource source : sources) {
            String sourceId = idOf(source);
            for (String participantId : blocks.getOrDefault(sourceId, Set.of())) {
                ParticipantDeclaration incumbent = effective.get(participantId);
                if (incumbent == null || outranks(incumbent, source)) {
                    continue;
                }
                effective.remove(participantId);
                logger.debug(
                        "Participant '{}' is blocked: source '{}' has a declaration for it that it cannot read, and "
                                + "no lower-ranked statement takes its place",
                        participantId, sourceId);
            }
        }
    }

    private static boolean outranks(ParticipantDeclaration declaration, EnergyParticipantSource source) {
        int byOrigin = Integer.compare(declaration.origin().rank(), source.getOrigin().rank());
        return byOrigin != 0 ? byOrigin > 0 : declaration.serviceRanking() > source.getServiceRanking();
    }

    /** The id of a source as its declarations carry it, which is without surrounding whitespace. */
    private static String idOf(EnergyParticipantSource source) {
        return source.getSourceId().trim();
    }
}
