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
import org.openhab.core.items.Metadata;
import org.openhab.core.items.MetadataKey;
import org.openhab.core.items.MetadataPredicates;
import org.openhab.core.items.MetadataRegistry;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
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

    private volatile boolean active;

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
            parsedByItemName.clear();
            reportedByItemName.clear();
        });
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
            refuse(itemName, metadata, String.valueOf(e.getMessage()));
            return;
        } catch (RuntimeException e) {
            // Anything else the parser throws is a defect, but it refuses this one declaration only.
            logger.debug("Reading the energy declaration on item '{}' failed", itemName, e);
            refuse(itemName, metadata, "an unexpected error occurred, the debug log has the details");
            return;
        }
        atomically(() -> {
            if (active && isCurrent(metadata)) {
                accept(itemName, parsed);
            }
        });
    }

    private void refuse(String itemName, Metadata metadata, String message) {
        atomically(() -> {
            if (!active || !isCurrent(metadata)) {
                return;
            }
            parsedByItemName.remove(itemName);
            claimsOfRefused(itemName, metadata).forEach(this::settle);
            if (!message.equals(reportedByItemName.put(itemName, message))) {
                logger.warn("Energy declaration on item '{}' skipped: {}", itemName, message);
            }
            afterChanges(() -> {
                if (active) {
                    configStatus.declarationRejected(itemName, message);
                }
            });
        });
    }

    /**
     * Whether the registry still holds a declaration that says what this one says. Called while this source's lock is
     * held, it takes the registry's read lock; the registry calls its listeners only after releasing its own lock, so
     * the two are never taken in the other order.
     */
    private boolean isCurrent(Metadata metadata) {
        Metadata current = metadataRegistry.get(metadata.getUID());
        return current != null && current.getValue().equals(metadata.getValue())
                && current.getConfiguration().equals(metadata.getConfiguration());
    }

    private void accept(String itemName, ParsedDeclaration parsed) {
        String participantId = parsed.participant().id();
        String previousId = participantIdsByItemName.put(itemName, participantId);
        parsedByItemName.put(itemName, parsed);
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
                declare(owning.participant());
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
                    + "' too, whose declaration cannot be read and goes first; this declaration is not used");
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
        identities.add(claimedId(itemName, metadata));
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

    /** The id a refused declaration claims, or the Item name when even the id cannot be read. */
    private static String claimedId(String itemName, Metadata metadata) {
        try {
            return EnergyMetadataParser.participantId(itemName, metadata.getConfiguration());
        } catch (RuntimeException e) {
            return itemName;
        }
    }

    private void withdrawItem(MetadataKey key) {
        String itemName = key.getItemName();
        atomically(() -> {
            if (metadataRegistry.get(key) != null) {
                return;
            }
            afterChanges(() -> configStatus.declarationWithdrawn(itemName));
            reportedByItemName.remove(itemName);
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
