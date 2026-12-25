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
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.common.registry.RegistryChangeListener;
import org.openhab.core.energy.internal.AbstractEnergyParticipantSource;
import org.openhab.core.energy.internal.DeclarationStatusReporter;
import org.openhab.core.energy.internal.metadata.EnergyMetadataParser.ParsedDeclaration;
import org.openhab.core.energy.spi.DeclarationOrigin;
import org.openhab.core.energy.spi.EnergyDeclarations;
import org.openhab.core.energy.spi.EnergyParticipantSource;
import org.openhab.core.energy.spi.ProgramSelector;
import org.openhab.core.items.Metadata;
import org.openhab.core.items.MetadataKey;
import org.openhab.core.items.MetadataPredicates;
import org.openhab.core.items.MetadataRegistry;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Participants declared by the user in the {@code energy} Item metadata namespace.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = EnergyParticipantSource.class)
public class MetadataParticipantSource extends AbstractEnergyParticipantSource
        implements RegistryChangeListener<Metadata> {

    private final Logger logger = LoggerFactory.getLogger(MetadataParticipantSource.class);

    private final MetadataRegistry metadataRegistry;
    private final DeclarationStatusReporter configStatus;
    private final ProgramSelector.ProgramListener programListener = this::programHeard;

    /** How many changes each program Item was heard to make, which tells a current answer from an overtaken one. */
    private final Map<String, Long> heardByProgramItem = new ConcurrentHashMap<>();
    private volatile boolean active;
    private volatile @Nullable ProgramSelector programSelector;

    /** The program each program Item was last known to name, so that no selector is asked while changes are made. */
    private final Map<String, Optional<String>> selectedByProgramItem = new ConcurrentHashMap<>();

    /**
     * Maps an item name to the participant id its declaration produced, so that a declaration whose {@code id} key
     * changed, or which was deleted, withdraws the right participant.
     */
    private final Map<String, String> participantIdsByItemName = new ConcurrentHashMap<>();

    /**
     * Every readable declaration by the item carrying it. Two items may claim one id; the first by name declares it
     * and the other takes over when the first lets go, whatever order the changes arrive in.
     */
    private final Map<String, ParsedDeclaration> parsedByItemName = new ConcurrentHashMap<>();

    /** What was last said about each item's declaration, so an unchanged one is not said again. */
    private final Map<String, String> reportedByItemName = new ConcurrentHashMap<>();

    /**
     * Maps an item name to the identities its unreadable declaration is blocking, so that correcting the declaration -
     * or deleting it - lifts exactly those blocks and no others.
     */
    private final Map<String, Set<String>> blockedIdsByItemName = new ConcurrentHashMap<>();

    /** The declarations with named programs, by the item carrying them, so a change of the program Item finds them. */
    private final Map<String, ParsedDeclaration> programmedByItemName = new ConcurrentHashMap<>();

    /** Creates the source. */
    @Activate
    public MetadataParticipantSource(final @Reference MetadataRegistry metadataRegistry,
            final @Reference DeclarationStatusReporter configStatus) {
        super(EnergyDeclarations.METADATA_SOURCE_ID, DeclarationOrigin.EXPLICIT);
        this.metadataRegistry = metadataRegistry;
        this.configStatus = configStatus;
    }

    /**
     * Starts following changes, then reads every declaration that already exists, so one made in between is not
     * missed. Applying a declaration twice is harmless, and one that changed or went while it was read is dropped.
     */
    @Activate
    protected void activate() {
        active = true;
        metadataRegistry.addRegistryChangeListener(this);
        metadataRegistry.stream().filter(MetadataPredicates.hasNamespace(EnergyMetadataParser.NAMESPACE))
                .forEach(this::apply);
    }

    @Deactivate
    protected void deactivate() {
        metadataRegistry.removeRegistryChangeListener(this);
        atomically(() -> {
            active = false;
            withdrawAll();
            Set<String> itemNames = new TreeSet<>(participantIdsByItemName.keySet());
            itemNames.addAll(blockedIdsByItemName.keySet());
            itemNames.forEach(itemName -> afterChanges(() -> configStatus.declarationWithdrawn(itemName)));
            participantIdsByItemName.clear();
            blockedIdsByItemName.clear();
            programmedByItemName.clear();
            parsedByItemName.clear();
            reportedByItemName.clear();
            selectedByProgramItem.clear();
        });
    }

    /**
     * Takes what tells which program a program Item names. Without it every device runs as declared, without the
     * values of a program.
     */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setProgramSelector(ProgramSelector selector) {
        programSelector = selector;
        selector.addProgramListener(programListener);
        selectPrograms();
    }

    protected void unsetProgramSelector(ProgramSelector selector) {
        selector.removeProgramListener(programListener);
        if (selector.equals(programSelector)) {
            programSelector = null;
            selectPrograms();
        }
    }

    private void programHeard(String programItem, @Nullable String program) {
        atomically(() -> {
            heardByProgramItem.put(programItem, heardByProgramItem.getOrDefault(programItem, 0L) + 1);
            selectProgram(programItem, program);
        });
    }

    /** Declares every participant whose program Item changed with the values of the program it now names. */
    private void selectProgram(String programItem, @Nullable String program) {
        atomically(() -> {
            if (!active) {
                return;
            }
            selectedByProgramItem.put(programItem, Optional.ofNullable(program));
            programmedByItemName.forEach((itemName, parsed) -> {
                if (programItem.equals(parsed.programItem())
                        && itemName.equals(ownerOf(parsed.participant().id()).orElse(null))) {
                    declare(parsed.participantFor(program));
                    logger.debug("Item '{}' selects program '{}' of energy participant '{}'", programItem, program,
                            parsed.participant().id());
                }
            });
        });
    }

    /** Asks again which program every program Item names. A change heard of while asking is newer than the answer. */
    private void selectPrograms() {
        ProgramSelector selector = programSelector;
        programmedByItemName.values().stream().map(ParsedDeclaration::programItem).distinct().toList()
                .forEach(programItem -> {
                    if (programItem != null) {
                        Long heard = heardByProgramItem.get(programItem);
                        String answer = selector == null ? null : selector.selectedProgram(programItem);
                        atomically(() -> {
                            if (Objects.equals(selector, programSelector)
                                    && Objects.equals(heard, heardByProgramItem.get(programItem))) {
                                selectProgram(programItem, answer);
                            }
                        });
                    }
                });
    }

    /**
     * Asks which program an Item names, which also makes the selector follow the Item. What is remembered of an Item
     * no declaration follows can be out of date, so the answer replaces it; for an Item that is followed, or one a
     * change was heard of in the meantime, the answer only fills a gap.
     */
    private void follow(@Nullable String programItem) {
        ProgramSelector selector = programSelector;
        if (programItem != null) {
            Long heard = heardByProgramItem.get(programItem);
            Optional<String> answer = Optional
                    .ofNullable(selector == null ? null : selector.selectedProgram(programItem));
            atomically(() -> {
                if (!active || !Objects.equals(selector, programSelector)) {
                    return;
                }
                boolean followed = programmedByItemName.values().stream()
                        .anyMatch(parsed -> programItem.equals(parsed.programItem()));
                if (!followed && Objects.equals(heard, heardByProgramItem.get(programItem))) {
                    selectedByProgramItem.put(programItem, answer);
                } else {
                    selectedByProgramItem.putIfAbsent(programItem, answer);
                }
            });
        }
    }

    private @Nullable String programOf(@Nullable String programItem) {
        return programItem == null ? null
                : selectedByProgramItem.getOrDefault(programItem, Optional.empty()).orElse(null);
    }

    @Override
    public void added(Metadata element) {
        apply(element);
    }

    @Override
    public void updated(Metadata oldElement, Metadata element) {
        apply(element);
    }

    @Override
    public void removed(Metadata element) {
        if (EnergyMetadataParser.NAMESPACE.equals(element.getUID().getNamespace())) {
            withdrawItem(element.getUID());
        }
    }

    /**
     * Reads one declaration and declares or blocks what it is about, unless the registry holds another one by now.
     * Events can arrive late and out of order; the event of the newer state brings that state.
     */
    private void apply(Metadata metadata) {
        if (!EnergyMetadataParser.NAMESPACE.equals(metadata.getUID().getNamespace())) {
            return;
        }
        String itemName = metadata.getUID().getItemName();
        ParsedDeclaration parsed;
        try {
            parsed = EnergyMetadataParser.parse(itemName, metadata.getValue(), metadata.getConfiguration());
        } catch (EnergyMetadataParseException e) {
            String message = String.valueOf(e.getMessage());
            atomically(() -> {
                if (!active || !isCurrent(metadata)) {
                    return;
                }
                programmedByItemName.remove(itemName);
                parsedByItemName.remove(itemName);
                claimsOfRefused(itemName, metadata).forEach(this::settle);
                if (!message.equals(reportedByItemName.put(itemName, message))) {
                    logger.warn("Energy declaration on item '{}' skipped: {}", itemName, message);
                }
                afterChanges(() -> {
                    if (active) {
                        configStatus.declarationRejected(itemName, message + " - the device stays unmanaged");
                    }
                });
            });
            return;
        }
        ProgramSelector asked = programSelector;
        follow(parsed.programItem());
        atomically(() -> {
            if (active && isCurrent(metadata)) {
                accept(itemName, parsed);
            }
        });
        if (!Objects.equals(asked, programSelector)) {
            selectPrograms();
        }
    }

    /** Whether the registry still holds a declaration that says what this one says. */
    private boolean isCurrent(Metadata metadata) {
        Metadata current = metadataRegistry.get(metadata.getUID());
        return current != null && current.getValue().equals(metadata.getValue())
                && current.getConfiguration().equals(metadata.getConfiguration());
    }

    private void accept(String itemName, ParsedDeclaration parsed) {
        String participantId = parsed.participant().id();
        String previousId = participantIdsByItemName.put(itemName, participantId);
        parsedByItemName.put(itemName, parsed);
        if (parsed.programItem() != null && !parsed.programs().isEmpty()) {
            programmedByItemName.put(itemName, parsed);
        } else {
            programmedByItemName.remove(itemName);
        }
        Set<String> affected = new TreeSet<>();
        affected.add(participantId);
        if (previousId != null) {
            affected.add(previousId);
        }
        Set<String> refusedBefore = blockedIdsByItemName.remove(itemName);
        if (refusedBefore != null) {
            affected.addAll(refusedBefore);
        }
        affected.forEach(this::settle);
        logger.debug("Item '{}' declares energy participant '{}'", itemName, participantId);
    }

    /**
     * Brings an id in line with the Items that claim it. The first claimant by name decides: its readable declaration
     * is the one declared, its unreadable declaration blocks the id. Each claimant is told where it stands.
     */
    private void settle(String participantId) {
        Optional<String> owner = ownerOf(participantId);
        Optional<String> refused = blockedIdsByItemName.entrySet().stream()
                .filter(entry -> entry.getValue().contains(participantId)).map(Map.Entry::getKey).sorted().findFirst();
        boolean blocks = refused.isPresent() && (owner.isEmpty() || refused.get().compareTo(owner.get()) < 0);
        if (blocks && getBlockedItems().containsKey(participantId)) {
            blockedBy(participantId, refused.get());
        } else if (blocks) {
            block(participantId, refused.get());
        }
        if (owner.isEmpty()) {
            withdraw(participantId);
        } else {
            ParsedDeclaration owning = parsedByItemName.get(owner.get());
            if (owning != null) {
                declare(owning.participantFor(programOf(owning.programItem())));
            }
            String blocker = blocks ? refused.get() : null;
            participantIdsByItemName.forEach((itemName, id) -> {
                ParsedDeclaration parsed = parsedByItemName.get(itemName);
                if (id.equals(participantId) && parsed != null) {
                    report(itemName, parsed, owner.get(), blocker);
                }
            });
        }
        // Declare before lifting the block: lifting first would let a lower-ranked statement win in between.
        if (!blocks) {
            unblock(participantId);
        }
    }

    /** The first item by name among those whose readable declaration claims the id. */
    private Optional<String> ownerOf(String participantId) {
        return participantIdsByItemName.entrySet().stream().filter(entry -> entry.getValue().equals(participantId))
                .map(Map.Entry::getKey).sorted().findFirst();
    }

    private void report(String itemName, ParsedDeclaration parsed, String owner, @Nullable String blocker) {
        List<String> warnings = new ArrayList<>(parsed.warnings());
        if (blocker != null) {
            warnings.add("id '" + parsed.participant().id() + "' is claimed by item '" + blocker
                    + "' too, whose declaration cannot be read and goes first; the device stays unmanaged");
        }
        if (!owner.equals(itemName)) {
            warnings.add("id '" + parsed.participant().id() + "' is declared by item '" + owner
                    + "' too, which keeps it; this declaration is not used");
        }
        String said = String.join("\n", warnings);
        if (!said.equals(reportedByItemName.put(itemName, said))) {
            warnings.forEach(warning -> logger.warn("Energy declaration on item '{}': {}", itemName, warning));
        }
        afterChanges(() -> {
            if (active) {
                configStatus.declarationAccepted(itemName, warnings);
            }
        });
    }

    /** Notes the identities a refused declaration is about, and returns every identity this changes something for. */
    private Set<String> claimsOfRefused(String itemName, Metadata metadata) {
        Set<String> identities = new TreeSet<>();
        identities.add(EnergyMetadataParser.participantId(itemName, metadata.getConfiguration()));
        // The id the Item had while it could be read stays claimed for this one edit only, as after a restart.
        String previousId = participantIdsByItemName.remove(itemName);
        if (previousId != null) {
            identities.add(previousId);
        }
        Set<String> affected = new TreeSet<>(identities);
        Set<String> refusedBefore = blockedIdsByItemName.put(itemName, identities);
        if (refusedBefore != null) {
            affected.addAll(refusedBefore);
        }
        return affected;
    }

    private void withdrawItem(MetadataKey key) {
        String itemName = key.getItemName();
        atomically(() -> {
            if (metadataRegistry.get(key) != null) {
                return;
            }
            afterChanges(() -> configStatus.declarationWithdrawn(itemName));
            reportedByItemName.remove(itemName);
            programmedByItemName.remove(itemName);
            parsedByItemName.remove(itemName);
            Set<String> affected = new TreeSet<>();
            Set<String> refusedBefore = blockedIdsByItemName.remove(itemName);
            if (refusedBefore != null) {
                affected.addAll(refusedBefore);
            }
            String participantId = participantIdsByItemName.remove(itemName);
            if (participantId != null) {
                affected.add(participantId);
            }
            affected.forEach(this::settle);
        });
    }
}
