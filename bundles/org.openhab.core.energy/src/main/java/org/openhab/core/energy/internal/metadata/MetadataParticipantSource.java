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
package org.openhab.core.energy.internal.metadata;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.common.registry.RegistryChangeListener;
import org.openhab.core.energy.DeclarationProblem;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.internal.DeclarationSnapshot;
import org.openhab.core.items.Metadata;
import org.openhab.core.items.MetadataKey;
import org.openhab.core.items.MetadataRegistry;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Follows the participants the user declares in the {@code energy} item-metadata namespace.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = MetadataParticipantSource.class)
public class MetadataParticipantSource implements RegistryChangeListener<Metadata> {

    private final Logger logger = LoggerFactory.getLogger(MetadataParticipantSource.class);

    private final MetadataRegistry metadataRegistry;

    /** What each Item declares, in the order of the Item names. Guarded by this. */
    private final Map<String, Declaration> declarations = new TreeMap<>();

    private volatile DeclarationSnapshot snapshot = DeclarationSnapshot.EMPTY;

    /** What the declaration on one Item comes to. */
    private sealed interface Declaration {
        List<String> warnings();
    }

    /** A declaration that can be read. */
    private record Accepted(EnergyParticipant participant, List<String> warnings) implements Declaration {
    }

    /** A declaration that cannot be read. */
    private record Refused(String reason, List<String> warnings) implements Declaration {
    }

    /** Creates the source. */
    @Activate
    public MetadataParticipantSource(final @Reference MetadataRegistry metadataRegistry) {
        this.metadataRegistry = metadataRegistry;
    }

    /**
     * Starts following changes, then reads every declaration that already exists, so one made in between is not
     * missed. Reading a declaration twice is harmless.
     */
    @Activate
    protected void activate() {
        metadataRegistry.addRegistryChangeListener(this);
        metadataRegistry.stream().map(Metadata::getUID).forEach(this::read);
    }

    /** Stops following changes. */
    @Deactivate
    protected void deactivate() {
        metadataRegistry.removeRegistryChangeListener(this);
    }

    /** Returns what is declared now, without waiting for a change that is under way. */
    public DeclarationSnapshot getSnapshot() {
        return snapshot;
    }

    @Override
    public void added(Metadata element) {
        read(element.getUID());
    }

    @Override
    public void updated(Metadata oldElement, Metadata element) {
        read(element.getUID());
    }

    @Override
    public void removed(Metadata element) {
        read(element.getUID());
    }

    /**
     * Reads what the registry holds for a key now, whatever the event said: events can arrive late and out of order.
     * The registry calls its listeners only after releasing its own lock, so asking it with this lock held is safe.
     */
    private void read(MetadataKey key) {
        if (!EnergyMetadataParser.NAMESPACE.equals(key.getNamespace())) {
            return;
        }
        synchronized (this) {
            Metadata metadata = metadataRegistry.get(key);
            if (metadata == null) {
                declarations.remove(key.getItemName());
            } else {
                declarations.put(key.getItemName(), parse(key.getItemName(), metadata));
            }
            publish();
        }
    }

    private static Declaration parse(String itemName, Metadata metadata) {
        List<String> warnings = new ArrayList<>();
        try {
            return new Accepted(
                    EnergyMetadataParser.parse(itemName, metadata.getValue(), metadata.getConfiguration(), warnings),
                    warnings);
        } catch (EnergyMetadataParseException e) {
            return new Refused(String.valueOf(e.getMessage()), warnings);
        }
    }

    /**
     * Makes the snapshot of the declarations. When several Items claim one id, the first by name that can be read has
     * it.
     */
    private void publish() {
        Map<String, EnergyParticipant> participants = new TreeMap<>();
        List<DeclarationProblem> problems = new ArrayList<>();
        declarations.forEach((itemName, declaration) -> {
            declaration.warnings().forEach(warning -> problems.add(new DeclarationProblem(itemName, false, warning)));
            if (declaration instanceof Refused refused) {
                problems.add(new DeclarationProblem(itemName, true, refused.reason()));
            } else if (declaration instanceof Accepted accepted) {
                String id = accepted.participant().id();
                EnergyParticipant owner = participants.putIfAbsent(id, accepted.participant());
                if (owner != null) {
                    problems.add(new DeclarationProblem(itemName, true,
                            "id '" + id + "' is declared by item '" + owner.itemName() + "' too, which keeps it"));
                }
            }
        });
        List<DeclarationProblem> before = snapshot.problems();
        snapshot = new DeclarationSnapshot(participants.values(), problems);
        log(before, problems);
    }

    /** Logs the problems of every Item that has others than before. */
    private void log(List<DeclarationProblem> before, List<DeclarationProblem> now) {
        Map<String, List<DeclarationProblem>> known = before.stream()
                .collect(Collectors.groupingBy(DeclarationProblem::itemName));
        now.stream().collect(Collectors.groupingBy(DeclarationProblem::itemName, TreeMap::new, Collectors.toList()))
                .forEach((itemName, problems) -> {
                    if (!problems.equals(known.get(itemName))) {
                        problems.forEach(problem -> logger.warn("Energy declaration on item '{}'{}: {}", itemName,
                                problem.refused() ? " skipped" : "", problem.message()));
                    }
                });
    }
}
