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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.config.core.status.ConfigStatusCallback;
import org.openhab.core.config.core.status.ConfigStatusMessage;
import org.openhab.core.config.core.status.ConfigStatusProvider;
import org.openhab.core.config.core.status.ConfigStatusSource;
import org.openhab.core.energy.spi.EnergyDeclarations;
import org.osgi.service.component.annotations.Component;

/**
 * The machine-readable report of the declaration plane: which {@code energy:} declarations could not be used, and which
 * were accepted with something redundant in them.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = { ConfigStatusProvider.class, DeclarationStatusReporter.class })
public class ParticipantDeclarationStatus implements ConfigStatusProvider, DeclarationStatusReporter {

    public static final String KEY_MALFORMED_DECLARATION = "malformed-declaration";

    public static final String KEY_DECLARATION_WARNING = "declaration-warning";

    private static final String ERRORS = "1:";
    private static final String DECLARATION_WARNINGS = "2:";

    private final Map<String, ConfigStatusMessage> messages = new ConcurrentSkipListMap<>();

    /** The reason last reported per item, because a message does not expose its arguments to compare. */
    private final Map<String, String> rejectionReasons = new ConcurrentHashMap<>();

    private volatile @Nullable ConfigStatusCallback callback;

    @Override
    public Collection<ConfigStatusMessage> getConfigStatus() {
        return List.copyOf(messages.values());
    }

    @Override
    public boolean supportsEntity(String entityId) {
        return EnergyDeclarations.STATUS_ENTITY_ID.equals(entityId);
    }

    @Override
    public void setConfigStatusCallback(@Nullable ConfigStatusCallback configStatusCallback) {
        callback = configStatusCallback;
    }

    /**
     * Records that a declaration was refused whole, replacing anything previously reported about that item. Nothing is
     * announced when the same reason is reported again.
     */
    @Override
    public void declarationRejected(String itemName, String reason) {
        boolean changed;
        synchronized (this) {
            changed = messages.keySet().removeIf(key -> key.startsWith(DECLARATION_WARNINGS + itemName + ":"));
            changed |= !reason.equals(rejectionReasons.put(itemName, reason));
            messages.put(ERRORS + itemName, ConfigStatusMessage.Builder.error(itemName)
                    .withMessageKeySuffix(KEY_MALFORMED_DECLARATION).withArguments(itemName, reason).build());
        }
        announce(changed);
    }

    @Override
    public void declarationAccepted(String itemName, List<String> warnings) {
        boolean changed;
        synchronized (this) {
            changed = rejectionReasons.remove(itemName) != null;
            changed |= messages.remove(ERRORS + itemName) != null;
            Set<String> current = new HashSet<>();
            for (String warning : warnings) {
                String key = DECLARATION_WARNINGS + itemName + ":" + warning;
                current.add(key);
                changed |= messages.put(key,
                        ConfigStatusMessage.Builder.warning(itemName).withMessageKeySuffix(KEY_DECLARATION_WARNING)
                                .withArguments(itemName, warning).build()) == null;
            }
            changed |= messages.keySet()
                    .removeIf(key -> key.startsWith(DECLARATION_WARNINGS + itemName + ":") && !current.contains(key));
        }
        announce(changed);
    }

    @Override
    public void declarationWithdrawn(String itemName) {
        boolean changed;
        synchronized (this) {
            changed = forget(itemName);
        }
        announce(changed);
    }

    @Override
    public Map<String, String> getRejections() {
        return new TreeMap<>(rejectionReasons);
    }

    private boolean forget(String itemName) {
        rejectionReasons.remove(itemName);
        return messages.keySet().removeIf(
                key -> key.equals(ERRORS + itemName) || key.startsWith(DECLARATION_WARNINGS + itemName + ":"));
    }

    private void announce(boolean changed) {
        ConfigStatusCallback listener = callback;
        if (changed && listener != null) {
            listener.configUpdated(new ParticipantDeclarationStatusSource());
        }
    }

    /**
     * Names the declaration plane as the entity whose configuration status changed.
     *
     * @author Stamate Viorel - Initial contribution
     */
    private static final class ParticipantDeclarationStatusSource extends ConfigStatusSource {

        private ParticipantDeclarationStatusSource() {
            super(EnergyDeclarations.STATUS_ENTITY_ID);
        }

        @Override
        public String getTopic() {
            return "openhab/energy/" + entityId + "/config/status";
        }
    }
}
