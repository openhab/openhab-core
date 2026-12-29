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
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;

/**
 * Turns one {@code energy} item-metadata entry into an {@link EnergyParticipant}.
 * <p>
 * The metadata value is {@code provider}, in any case.
 * <p>
 * Keys are case-sensitive. A key that is not in the table is ignored with a warning. A value that cannot be read
 * refuses the whole declaration.
 *
 * <table>
 * <caption>Keys of an {@code energy} declaration</caption>
 * <tr>
 * <th>Key</th>
 * <th>Value</th>
 * <th>Default</th>
 * <th>Rules</th>
 * </tr>
 * <tr>
 * <td>{@code id}</td>
 * <td>text</td>
 * <td>the Item name</td>
 * <td>The stable participant id. When several Items claim one id, the first by name that can be read has it.</td>
 * </tr>
 * <tr>
 * <td>{@code role}</td>
 * <td>{@code grid}, {@code pv} ({@code solar}), {@code battery} ({@code storage}), {@code wind},
 * {@code generator} ({@code genset}, {@code chp}), {@code producer} ({@code other})</td>
 * <td>required</td>
 * <td>Any case.</td>
 * </tr>
 * <tr>
 * <td>{@code soc}</td>
 * <td>Item name</td>
 * <td>none</td>
 * <td>The Item holding the state of charge.</td>
 * </tr>
 * <tr>
 * <td>{@code invert}</td>
 * <td>{@code true} or {@code false}, in any case</td>
 * <td>{@code false}</td>
 * <td>The device counts the other way round to grid positive = export, production positive = producing, battery
 * positive = charging, as a battery that reports charging as negative.</td>
 * </tr>
 * </table>
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public final class EnergyMetadataParser {

    /** The item-metadata namespace this parser reads. */
    public static final String NAMESPACE = "energy";

    /** The metadata value declaring a provider. */
    public static final String VALUE_PROVIDER = "provider";

    private static final String KEY_ID = "id";
    private static final String KEY_ROLE = "role";
    private static final String KEY_SOC = "soc";
    private static final String KEY_INVERT = "invert";

    private static final Set<String> PROVIDER_KEYS = Set.of(KEY_ID, KEY_ROLE, KEY_SOC, KEY_INVERT);

    private EnergyMetadataParser() {
    }

    /**
     * A successfully parsed declaration, together with everything about it that deserved the user's attention but was
     * not bad enough to drop it.
     */
    public record ParsedDeclaration(EnergyParticipant participant, List<String> warnings) {

        /** Copies the warnings so the record stays immutable. */
        public ParsedDeclaration {
            warnings = List.copyOf(warnings);
        }
    }

    /** Parses one metadata entry. */
    public static ParsedDeclaration parse(String itemName, String value, Map<String, Object> configuration)
            throws EnergyMetadataParseException {
        if (!VALUE_PROVIDER.equalsIgnoreCase(value.trim())) {
            throw new EnergyMetadataParseException("the value must be '" + VALUE_PROVIDER + "', not '" + value + "'");
        }
        List<String> warnings = new ArrayList<>();
        return new ParsedDeclaration(parseProvider(itemName, configuration, warnings), warnings);
    }

    private static EnergyProvider parseProvider(String itemName, Map<String, Object> configuration,
            List<String> warnings) throws EnergyMetadataParseException {
        reportUnknownKeys(configuration, PROVIDER_KEYS, warnings);
        String declaredId = text(configuration, KEY_ID);
        return new EnergyProvider(declaredId != null ? declaredId : itemName, itemName, role(configuration),
                text(configuration, KEY_SOC), flag(configuration, KEY_INVERT));
    }

    private static ProviderRole role(Map<String, Object> configuration) throws EnergyMetadataParseException {
        String declared = text(configuration, KEY_ROLE);
        if (declared == null) {
            throw new EnergyMetadataParseException("provider needs a " + KEY_ROLE + ": " + knownRoles());
        }
        Optional<ProviderRole> role = ProviderRole.parse(declared);
        if (role.isEmpty()) {
            throw new EnergyMetadataParseException("unknown " + KEY_ROLE + " '" + declared + "', use " + knownRoles());
        }
        return role.get();
    }

    /** Returns the roles a declaration may name as "a, b or c", for a message that tells a user what to write. */
    private static String knownRoles() {
        List<String> names = Arrays.stream(ProviderRole.values()).map(role -> role.names().getFirst()).toList();
        return String.join(", ", names.subList(0, names.size() - 1)) + " or " + names.getLast();
    }

    private static void reportUnknownKeys(Map<String, Object> configuration, Set<String> known, List<String> warnings) {
        for (String key : configuration.keySet()) {
            if (!known.contains(key)) {
                warnings.add("unknown key '" + key + "' is ignored");
            }
        }
    }

    private static @Nullable String text(Map<String, Object> configuration, String key) {
        Object raw = configuration.get(key);
        if (raw == null) {
            return null;
        }
        String trimmed = raw.toString().trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** Reads a flag; only {@code true} and {@code false} (any case) are accepted, so a typo is not read as false. */
    private static boolean flag(Map<String, Object> configuration, String key) throws EnergyMetadataParseException {
        String text = text(configuration, key);
        if (text == null || "false".equalsIgnoreCase(text)) {
            return false;
        }
        if ("true".equalsIgnoreCase(text)) {
            return true;
        }
        throw new EnergyMetadataParseException(key + " must be true or false, not '" + text + "'");
    }
}
