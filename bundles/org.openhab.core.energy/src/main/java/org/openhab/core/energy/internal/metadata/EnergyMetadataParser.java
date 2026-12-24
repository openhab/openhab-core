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

import java.time.DateTimeException;
import java.time.Duration;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import javax.measure.quantity.Energy;
import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.BatchProfile;
import org.openhab.core.energy.ChargeMode;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.ControllableProfile.BelowMinimum;
import org.openhab.core.energy.Deadline;
import org.openhab.core.energy.Demand;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.LevelGate;
import org.openhab.core.energy.LoadCurve;
import org.openhab.core.energy.ModeControllableProfile;
import org.openhab.core.energy.PowerProfile;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.util.DurationUtils;

/**
 * Turns one {@code energy} item-metadata entry into an {@link EnergyParticipant}.
 * <p>
 * A setpoint consumer ({@code profile="controllable"}) declares {@code min} and {@code max}, both watts or both a
 * current such as {@code "6 A"}, and may declare {@code belowMinimum}: {@code stop}, the default, stops the device
 * once the surplus offered to it has stayed below {@code min} for the engine's stop delay (solar only); {@code hold}
 * keeps it at {@code min} and draws the difference from the grid (minimum plus solar).
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public final class EnergyMetadataParser {

    public static final String NAMESPACE = "energy";

    public static final String VALUE_PROVIDER = "provider";

    public static final String VALUE_CONSUMER = "consumer";

    private static final String KEY_ID = "id";
    private static final String KEY_PRIORITY = "priority";
    private static final String KEY_SINK = "sink";
    private static final String KEY_ACK_WINDOW = "ackWindow";
    private static final String KEY_ACK_TOLERANCE = "ackTolerance";
    private static final String KEY_MAX_AGE = "maxAge";
    private static final String KEY_METER = "meter";
    private static final String KEY_RETURN_METER = "returnMeter";

    private static final String KEY_ROLE = "role";
    private static final String KEY_CONTROL = "control";
    private static final String KEY_SOC = "soc";
    private static final String KEY_INVERT = "invert";
    private static final String KEY_PROGRAMS = "programs";
    private static final String KEY_PROGRAM_ITEM = "programItem";
    private static final char PROGRAM_SEPARATOR = '_';
    private static final Pattern PROGRAM_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9]*");

    private static final String KEY_PROFILE = "profile";
    private static final String KEY_MEASURE = "measure";
    private static final String KEY_READY = "ready";
    private static final String KEY_HANDS_OFF = "handsOff";
    private static final String KEY_PHASES = "phases";
    private static final String KEY_LEVEL = "level";
    private static final String KEY_DEMAND = "demand";
    private static final String KEY_DEADLINE = "deadline";
    private static final String KEY_CONSECUTIVE = "consecutive";
    private static final String KEY_CHARGE_MODE = "chargeMode";
    private static final String KEY_MODE_ITEM = "modeItem";

    private static final String KEY_MIN = "min";
    private static final String KEY_MAX = "max";
    private static final String KEY_BELOW_MINIMUM = "belowMinimum";

    private static final String KEY_ON_THRESHOLD = "onThreshold";
    private static final String KEY_RATED_POWER = "ratedPower";
    private static final String KEY_MIN_ON = "minOn";
    private static final String KEY_MAX_ON = "maxOn";
    private static final String KEY_MIN_OFF = "minOff";
    private static final String KEY_MAX_OFF = "maxOff";

    private static final String KEY_MODES = "modes";
    private static final String KEY_MODE_DRAWS = "modeDraws";

    private static final String KEY_RUNTIME = "runtime";
    private static final String KEY_SHAPE = "shape";

    private static final Map<Integer, String> PHASE_ITEM_KEYS = Map.of(1, "phase1", 2, "phase2", 3, "phase3");

    private static final Set<String> PROVIDER_KEYS = union(
            Set.of(KEY_ID, KEY_PRIORITY, KEY_SINK, KEY_ACK_WINDOW, KEY_ACK_TOLERANCE, KEY_MAX_AGE, KEY_METER,
                    KEY_RETURN_METER, KEY_ROLE, KEY_CONTROL, KEY_MIN, KEY_MAX, KEY_SOC, KEY_INVERT),
            new LinkedHashSet<>(PHASE_ITEM_KEYS.values()));
    private static final Set<String> CONSUMER_KEYS = Set.of(KEY_ID, KEY_PRIORITY, KEY_SINK, KEY_ACK_WINDOW,
            KEY_ACK_TOLERANCE, KEY_MAX_AGE, KEY_METER, KEY_PROFILE, KEY_MEASURE, KEY_READY, KEY_HANDS_OFF, KEY_PHASES,
            KEY_DEMAND, KEY_DEADLINE, KEY_CONSECUTIVE, KEY_LEVEL, KEY_CHARGE_MODE, KEY_MODE_ITEM);
    private static final Set<String> SIMPLE_KEYS = Set.of(KEY_LEVEL, KEY_ON_THRESHOLD, KEY_RATED_POWER, KEY_MIN_ON,
            KEY_MAX_ON, KEY_MIN_OFF, KEY_MAX_OFF);
    private static final Set<String> CONTROLLABLE_KEYS = Set.of(KEY_MIN, KEY_MAX, KEY_BELOW_MINIMUM);
    private static final Set<String> MODE_KEYS = Set.of(KEY_MODES, KEY_MODE_DRAWS);
    private static final Set<String> BATCH_KEYS = Set.of(KEY_RATED_POWER, KEY_RUNTIME, KEY_SHAPE);

    private EnergyMetadataParser() {
    }

    /**
     * A successfully parsed declaration, together with everything about it that deserved the user's attention but was
     * not bad enough to drop it.
     */
    public record ParsedDeclaration(EnergyParticipant participant, List<String> warnings, @Nullable String programItem,
            Map<String, EnergyParticipant> programs) {

        /** Copies the warnings and the programs so the record stays immutable. */
        public ParsedDeclaration {
            warnings = List.copyOf(warnings);
            programs = Collections.unmodifiableMap(new LinkedHashMap<>(programs));
        }

        /** Creates a declaration without named programs. */
        public ParsedDeclaration(EnergyParticipant participant, List<String> warnings) {
            this(participant, warnings, null, Map.of());
        }

        /**
         * Returns the participant as it is while a program is selected: with the program's own parameters, or as
         * declared when the name is {@code null} or none of the programs, compared without case.
         *
         * @param program the name the program Item carries, or {@code null} when it carries none
         */
        public EnergyParticipant participantFor(@Nullable String program) {
            if (program != null) {
                for (Map.Entry<String, EnergyParticipant> entry : programs.entrySet()) {
                    if (entry.getKey().equalsIgnoreCase(program.trim())) {
                        return entry.getValue();
                    }
                }
            }
            return participant;
        }
    }

    public static ParsedDeclaration parse(String itemName, String value, Map<String, Object> configuration)
            throws EnergyMetadataParseException {
        List<String> warnings = new ArrayList<>();
        Map<String, Object> base = new LinkedHashMap<>();
        Map<String, Map<String, Object>> overrides = programOverrides(configuration, base);
        String programItem = text(configuration, KEY_PROGRAM_ITEM);
        if (programItem != null && overrides.isEmpty()) {
            warnings.add("'" + KEY_PROGRAM_ITEM + "' does nothing without '" + KEY_PROGRAMS + "'");
        } else if (programItem == null && !overrides.isEmpty()) {
            warnings.add("'" + KEY_PROGRAMS + "' does nothing without a '" + KEY_PROGRAM_ITEM + "'");
        }
        EnergyParticipant participant = parseOne(itemName, value, base, warnings);
        Map<String, EnergyParticipant> programs = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Object>> program : overrides.entrySet()) {
            Map<String, Object> merged = new LinkedHashMap<>(base);
            merged.putAll(program.getValue());
            List<String> found = new ArrayList<>();
            try {
                programs.put(program.getKey(), parseOne(itemName, value, merged, found));
            } catch (EnergyMetadataParseException e) {
                throw new EnergyMetadataParseException("program '" + program.getKey() + "': " + e.getMessage(), e);
            }
            found.stream().filter(warning -> !warnings.contains(warning))
                    .forEach(warning -> warnings.add("program '" + program.getKey() + "': " + warning));
        }
        return new ParsedDeclaration(participant, warnings, programItem, programs);
    }

    private static EnergyParticipant parseOne(String itemName, String value, Map<String, Object> configuration,
            List<String> warnings) throws EnergyMetadataParseException {
        try {
            return switch (value.trim().toLowerCase(Locale.ROOT)) {
                case VALUE_PROVIDER -> parseProvider(itemName, configuration, warnings);
                case VALUE_CONSUMER -> parseConsumer(itemName, configuration, warnings);
                default -> throw new EnergyMetadataParseException(
                        "the value must be '" + VALUE_PROVIDER + "' or '" + VALUE_CONSUMER + "', not '" + value + "'");
            };
        } catch (IllegalArgumentException | ArithmeticException | DateTimeException e) {
            throw new EnergyMetadataParseException(e.getMessage(), e);
        }
    }

    /**
     * Splits a configuration into what holds for every program and what each named program sets differently: a key
     * written as the program name, an underscore and a key of the declaration.
     *
     * @param configuration the configuration as declared
     * @param base receives every key that is not about programs
     * @return the keys each program overrides, by program name in the declared order
     */
    private static Map<String, Map<String, Object>> programOverrides(Map<String, Object> configuration,
            Map<String, Object> base) throws EnergyMetadataParseException {
        Map<String, Map<String, Object>> overrides = new LinkedHashMap<>();
        String names = text(configuration, KEY_PROGRAMS);
        if (names != null) {
            for (String name : names.split(",")) {
                String program = name.trim();
                if (!PROGRAM_NAME.matcher(program).matches()) {
                    throw new EnergyMetadataParseException("a program name is letters and digits and starts with a "
                            + "letter, which '" + program + "' is not");
                }
                if (overrides.keySet().stream().anyMatch(program::equalsIgnoreCase)) {
                    throw new EnergyMetadataParseException(
                            "program '" + program + "' is named twice, names are compared without case");
                }
                overrides.put(program, new LinkedHashMap<>());
            }
        }
        for (Map.Entry<String, Object> entry : configuration.entrySet()) {
            String key = entry.getKey();
            if (KEY_PROGRAMS.equals(key) || KEY_PROGRAM_ITEM.equals(key)) {
                continue;
            }
            int separator = key.indexOf(PROGRAM_SEPARATOR);
            Map<String, Object> program = null;
            for (Map.Entry<String, Map<String, Object>> named : overrides.entrySet()) {
                if (separator > 0 && separator < key.length() - 1
                        && named.getKey().equalsIgnoreCase(key.substring(0, separator))) {
                    program = named.getValue();
                }
            }
            if (program == null) {
                base.put(key, entry.getValue());
                continue;
            }
            String overridden = key.substring(separator + 1);
            if (KEY_ID.equals(overridden)) {
                throw new EnergyMetadataParseException(
                        "a program cannot change the " + KEY_ID + ", as '" + key + "' tries to");
            }
            program.put(overridden, entry.getValue());
        }
        return overrides;
    }

    private static EnergyProvider parseProvider(String itemName, Map<String, Object> configuration,
            List<String> warnings) throws EnergyMetadataParseException {
        reportUnknownKeys(configuration, PROVIDER_KEYS, warnings);
        String roleText = text(configuration, KEY_ROLE);
        if (roleText == null) {
            throw new EnergyMetadataParseException("provider needs a " + KEY_ROLE + ": " + humanList(
                    Arrays.stream(ProviderRole.values()).map(v -> v.name().toLowerCase(Locale.ROOT)).toList()));
        }
        Optional<ProviderRole> parsedRole = ProviderRole.parse(roleText);
        if (parsedRole.isEmpty()) {
            throw new EnergyMetadataParseException("unknown " + KEY_ROLE + " '" + roleText + "'");
        }
        ProviderRole role = parsedRole.get();

        String controlItemName = text(configuration, KEY_CONTROL);
        QuantityType<?> minPower = bound(configuration, KEY_MIN);
        QuantityType<?> maxPower = bound(configuration, KEY_MAX);
        String socItemName = text(configuration, KEY_SOC);

        if (controlItemName != null && (minPower == null || maxPower == null)) {
            throw new EnergyMetadataParseException(
                    "a provider with a control item needs " + KEY_MIN + " and " + KEY_MAX);
        }
        if (controlItemName == null && (minPower != null || maxPower != null)) {
            warnings.add(KEY_MIN + " and " + KEY_MAX + " do nothing without a " + KEY_CONTROL + " item");
        }
        String returnMeterItemName = text(configuration, KEY_RETURN_METER);
        if (returnMeterItemName != null && role.isProduction()) {
            warnings.add("'" + KEY_RETURN_METER + "' does nothing for a " + role.names().getFirst()
                    + " provider and is ignored");
            returnMeterItemName = null;
        }
        return new EnergyProvider(id(itemName, configuration), itemName, role, controlItemName, minPower, maxPower,
                socItemName, priority(configuration), flag(configuration, KEY_INVERT), phaseItems(configuration),
                text(configuration, KEY_SINK), duration(configuration, KEY_ACK_WINDOW),
                bound(configuration, KEY_ACK_TOLERANCE), duration(configuration, KEY_MAX_AGE),
                text(configuration, KEY_METER), returnMeterItemName);
    }

    private static Map<Integer, String> phaseItems(Map<String, Object> configuration) {
        Map<Integer, String> readings = new LinkedHashMap<>();
        PHASE_ITEM_KEYS.forEach((phase, key) -> {
            String declared = text(configuration, key);
            if (declared != null) {
                readings.put(phase, declared);
            }
        });
        return readings;
    }

    private static EnergyConsumer parseConsumer(String itemName, Map<String, Object> configuration,
            List<String> warnings) throws EnergyMetadataParseException {
        PowerProfile.Kind kind = profileKind(configuration, warnings);
        reportUnknownKeys(configuration, union(CONSUMER_KEYS, keysOf(kind)), warnings);

        boolean handsOff = flag(configuration, KEY_HANDS_OFF);
        PowerProfile profile = switch (kind) {
            case SIMPLE -> parseSimpleProfile(configuration);
            case CONTROLLABLE -> parseControllableProfile(configuration);
            case MODE_CONTROLLABLE -> parseModeProfile(configuration);
            case BATCH -> parseBatchProfile(configuration);
        };
        if (kind != PowerProfile.Kind.SIMPLE && configuration.containsKey(KEY_LEVEL)) {
            warnings.add("'" + KEY_LEVEL + "' only applies to simple consumers and is ignored");
        }

        ChargeMode chargeMode = chargeMode(kind, configuration, warnings);
        String modeItem = text(configuration, KEY_MODE_ITEM);
        if (modeItem != null && kind != PowerProfile.Kind.CONTROLLABLE && kind != PowerProfile.Kind.SIMPLE) {
            warnings.add("'" + KEY_MODE_ITEM + "' only applies to controllable and simple consumers and is ignored");
            modeItem = null;
        }

        return new EnergyConsumer(id(itemName, configuration), itemName, profile, parseDemand(configuration),
                priority(configuration), text(configuration, KEY_MEASURE), text(configuration, KEY_READY), handsOff,
                phases(configuration), text(configuration, KEY_SINK), duration(configuration, KEY_ACK_WINDOW),
                bound(configuration, KEY_ACK_TOLERANCE), duration(configuration, KEY_MAX_AGE),
                text(configuration, KEY_METER), chargeMode, modeItem);
    }

    private static ChargeMode chargeMode(PowerProfile.Kind kind, Map<String, Object> configuration,
            List<String> warnings) throws EnergyMetadataParseException {
        String declared = text(configuration, KEY_CHARGE_MODE);
        if (declared == null) {
            return ChargeMode.AUTO;
        }
        Optional<ChargeMode> mode = ChargeMode.parse(declared);
        if (mode.isEmpty()) {
            throw new EnergyMetadataParseException(KEY_CHARGE_MODE + " must be "
                    + humanList(Arrays.stream(ChargeMode.values()).map(ChargeMode::key).toList()) + ", not '" + declared
                    + "'");
        }
        boolean applies = kind == PowerProfile.Kind.CONTROLLABLE
                || kind == PowerProfile.Kind.SIMPLE && mode.get() != ChargeMode.MINSURPLUS;
        if (mode.get() != ChargeMode.AUTO && !applies) {
            warnings.add("'" + KEY_CHARGE_MODE + "=" + mode.get().key() + "' does not apply to a "
                    + kind.names().getFirst() + " consumer and is read as " + ChargeMode.AUTO.key());
            return ChargeMode.AUTO;
        }
        return mode.get();
    }

    private static Set<Integer> phases(Map<String, Object> configuration) throws EnergyMetadataParseException {
        String declared = text(configuration, KEY_PHASES);
        if (declared == null) {
            return Set.of();
        }
        Set<Integer> indices = new TreeSet<>();
        for (String phase : declared.split(",")) {
            String trimmed = phase.trim();
            if (!trimmed.isEmpty()) {
                double value = toDouble(trimmed, KEY_PHASES);
                if (value != Math.rint(value)) {
                    throw new EnergyMetadataParseException(
                            KEY_PHASES + " must be whole numbers, not '" + trimmed + "'");
                }
                if (Math.abs(value) > Integer.MAX_VALUE) {
                    throw new EnergyMetadataParseException(KEY_PHASES + " is out of range: '" + trimmed + "'");
                }
                indices.add((int) Math.rint(value));
            }
        }
        return indices;
    }

    private static int priority(Map<String, Object> configuration) throws EnergyMetadataParseException {
        Integer declared = integer(configuration, KEY_PRIORITY);
        return declared != null ? declared : EnergyParticipant.DEFAULT_PRIORITY;
    }

    private static PowerProfile.Kind profileKind(Map<String, Object> configuration, List<String> warnings)
            throws EnergyMetadataParseException {
        String declared = text(configuration, KEY_PROFILE);
        if (declared == null) {
            throw new EnergyMetadataParseException("consumer needs a " + KEY_PROFILE + ": " + knownProfileKinds());
        }
        Optional<PowerProfile.Kind> kind = PowerProfile.Kind.parse(declared);
        if (kind.isPresent()) {
            return kind.get();
        }
        throw new EnergyMetadataParseException(
                "unknown " + KEY_PROFILE + " '" + declared + "', use " + knownProfileKinds());
    }

    private static String knownProfileKinds() {
        List<String> keys = new ArrayList<>();
        for (PowerProfile.Kind kind : PowerProfile.Kind.values()) {
            keys.add(kind.names().getFirst());
        }
        return humanList(keys);
    }

    private static String humanList(List<String> words) {
        if (words.size() < 2) {
            return String.join("", words);
        }
        return String.join(", ", words.subList(0, words.size() - 1)) + " or " + words.getLast();
    }

    private static SimpleProfile parseSimpleProfile(Map<String, Object> configuration)
            throws EnergyMetadataParseException {
        return new SimpleProfile(power(configuration, KEY_ON_THRESHOLD), power(configuration, KEY_RATED_POWER),
                duration(configuration, KEY_MIN_ON), duration(configuration, KEY_MAX_ON),
                duration(configuration, KEY_MIN_OFF), duration(configuration, KEY_MAX_OFF), levelGate(configuration));
    }

    private static ControllableProfile parseControllableProfile(Map<String, Object> configuration)
            throws EnergyMetadataParseException {
        QuantityType<?> min = bound(configuration, KEY_MIN);
        QuantityType<?> max = bound(configuration, KEY_MAX);
        if (min == null || max == null) {
            throw new EnergyMetadataParseException("controllable consumer needs " + KEY_MIN + " and " + KEY_MAX);
        }
        return new ControllableProfile(min, max, belowMinimum(configuration));
    }

    private static BelowMinimum belowMinimum(Map<String, Object> configuration) throws EnergyMetadataParseException {
        String declared = text(configuration, KEY_BELOW_MINIMUM);
        if (declared == null) {
            return BelowMinimum.STOP;
        }
        Optional<BelowMinimum> choice = BelowMinimum.parse(declared);
        if (choice.isEmpty()) {
            throw new EnergyMetadataParseException(KEY_BELOW_MINIMUM + " must be "
                    + humanList(Arrays.stream(BelowMinimum.values()).map(BelowMinimum::key).toList()) + ", not '"
                    + declared + "'");
        }
        return choice.get();
    }

    private static ModeControllableProfile parseModeProfile(Map<String, Object> configuration)
            throws EnergyMetadataParseException {
        String modes = text(configuration, KEY_MODES);
        if (modes == null) {
            throw new EnergyMetadataParseException(
                    "mode consumer needs " + KEY_MODES + ", a comma-separated list, most restricted first");
        }
        return new ModeControllableProfile(
                Arrays.stream(modes.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList(),
                modeDraws(configuration));
    }

    private static Map<String, QuantityType<Power>> modeDraws(Map<String, Object> configuration)
            throws EnergyMetadataParseException {
        String declared = text(configuration, KEY_MODE_DRAWS);
        if (declared == null) {
            return Map.of();
        }
        Map<String, QuantityType<Power>> draws = new LinkedHashMap<>();
        for (String entry : declared.split(",")) {
            String trimmed = entry.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            int equals = trimmed.indexOf('=');
            if (equals <= 0 || equals == trimmed.length() - 1) {
                throw new EnergyMetadataParseException(
                        KEY_MODE_DRAWS + " entries look like 'forced=2400', not '" + trimmed + "'");
            }
            draws.put(trimmed.substring(0, equals).trim(),
                    toPower(trimmed.substring(equals + 1).trim(), KEY_MODE_DRAWS));
        }
        return draws;
    }

    private static BatchProfile parseBatchProfile(Map<String, Object> configuration)
            throws EnergyMetadataParseException {
        QuantityType<Power> rated = power(configuration, KEY_RATED_POWER);
        Duration runtime = duration(configuration, KEY_RUNTIME);
        if (rated == null || runtime == null) {
            throw new EnergyMetadataParseException("batch consumer needs " + KEY_RATED_POWER + " and " + KEY_RUNTIME);
        }
        return new BatchProfile(rated, runtime, loadCurve(configuration));
    }

    private static @Nullable LoadCurve loadCurve(Map<String, Object> configuration)
            throws EnergyMetadataParseException {
        String shape = text(configuration, KEY_SHAPE);
        if (shape == null) {
            return null;
        }
        List<Double> samples = new ArrayList<>();
        for (String sample : shape.split(",")) {
            String trimmed = sample.trim();
            if (!trimmed.isEmpty()) {
                samples.add(toDouble(trimmed, KEY_SHAPE));
            }
        }
        return new LoadCurve(samples);
    }

    private static @Nullable Demand parseDemand(Map<String, Object> configuration) throws EnergyMetadataParseException {
        QuantityType<Energy> energy = energy(configuration, KEY_DEMAND);
        String deadline = text(configuration, KEY_DEADLINE);
        if (energy == null && deadline == null) {
            return null;
        }
        if (energy == null || deadline == null) {
            throw new EnergyMetadataParseException(KEY_DEMAND + " and " + KEY_DEADLINE + " go together");
        }
        try {
            return new Demand(energy, Deadline.daily(LocalTime.parse(deadline)), flag(configuration, KEY_CONSECUTIVE));
        } catch (DateTimeParseException e) {
            throw new EnergyMetadataParseException(
                    KEY_DEADLINE + " must be a time of day like '07:00', not '" + deadline + "'", e);
        }
    }

    /**
     * Reads the "run at level &ge; N" gate of a Simple consumer: one of the level names {@code blocked},
     * {@code normal}, {@code encouraged} and {@code overcapacity}, in any case.
     */
    private static LevelGate levelGate(Map<String, Object> configuration) throws EnergyMetadataParseException {
        String declared = text(configuration, KEY_LEVEL);
        if (declared == null) {
            return LevelGate.always();
        }
        try {
            return LevelGate.atLeast(EnergyLevel.valueOf(declared.toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException e) {
            throw new EnergyMetadataParseException(
                    "unknown energy level '" + declared + "', use " + humanList(
                            Arrays.stream(EnergyLevel.values()).map(v -> v.name().toLowerCase(Locale.ROOT)).toList()),
                    e);
        }
    }

    private static String id(String itemName, Map<String, Object> configuration) {
        return participantId(itemName, configuration);
    }

    public static String participantId(String itemName, Map<String, Object> configuration) {
        String declared = text(configuration, KEY_ID);
        return declared != null ? declared : itemName;
    }

    private static Set<String> keysOf(PowerProfile.Kind kind) {
        return switch (kind) {
            case SIMPLE -> SIMPLE_KEYS;
            case CONTROLLABLE -> CONTROLLABLE_KEYS;
            case MODE_CONTROLLABLE -> MODE_KEYS;
            case BATCH -> BATCH_KEYS;
        };
    }

    private static Set<String> union(Set<String> first, Set<String> second) {
        Set<String> union = new LinkedHashSet<>(first);
        union.addAll(second);
        return union;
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

    private static @Nullable Double number(Map<String, Object> configuration, String key)
            throws EnergyMetadataParseException {
        Object raw = configuration.get(key);
        if (raw instanceof Number number) {
            return finite(number.doubleValue(), key);
        }
        String text = text(configuration, key);
        return text == null ? null : toDouble(text, key);
    }

    private static @Nullable Integer integer(Map<String, Object> configuration, String key)
            throws EnergyMetadataParseException {
        Double value = number(configuration, key);
        if (value == null) {
            return null;
        }
        if (value != Math.rint(value)) {
            throw new EnergyMetadataParseException(key + " must be a whole number, not " + value);
        }
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new EnergyMetadataParseException(key + " is out of range: " + value);
        }
        return (int) Math.rint(value);
    }

    /** Reads a flag; only {@code true} and {@code false} (any case) are accepted, so a typo is not read as false. */
    private static boolean flag(Map<String, Object> configuration, String key) throws EnergyMetadataParseException {
        Object raw = configuration.get(key);
        if (raw instanceof Boolean value) {
            return value;
        }
        String text = text(configuration, key);
        if (text == null) {
            return false;
        }
        if ("true".equalsIgnoreCase(text)) {
            return true;
        }
        if ("false".equalsIgnoreCase(text)) {
            return false;
        }
        throw new EnergyMetadataParseException(key + " must be true or false, not '" + text + "'");
    }

    /** Plain decimal notation with an optional exponent: no NaN, Infinity, hex floats or type suffixes. */
    private static final Pattern PLAIN_NUMBER = Pattern.compile("[+-]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][+-]?\\d+)?");

    private static double toDouble(String text, String key) throws EnergyMetadataParseException {
        if (text.indexOf(',') >= 0) {
            throw new EnergyMetadataParseException(
                    key + " must be a number with a dot as decimal separator, not '" + text + "'");
        }
        if (PLAIN_NUMBER.matcher(text).matches()) {
            double value = Double.parseDouble(text);
            if (Double.isFinite(value)) {
                return value;
            }
        }
        throw new EnergyMetadataParseException(key + " must be a number, not '" + text + "'");
    }

    private static double finite(double value, String key) throws EnergyMetadataParseException {
        if (!Double.isFinite(value)) {
            throw new EnergyMetadataParseException(key + " must be a finite number");
        }
        return value;
    }

    private static @Nullable QuantityType<Power> power(Map<String, Object> configuration, String key)
            throws EnergyMetadataParseException {
        QuantityType<?> quantity = quantity(configuration, key);
        return quantity == null ? null : asPower(quantity, key);
    }

    private static @Nullable QuantityType<Energy> energy(Map<String, Object> configuration, String key)
            throws EnergyMetadataParseException {
        String text = text(configuration, key);
        if (text == null) {
            return null;
        }
        if (PLAIN_NUMBER.matcher(text).matches()) {
            throw new EnergyMetadataParseException(key + " needs a unit, as in '4 kWh', not '" + text + "'");
        }
        QuantityType<?> kilowattHours = toQuantity(text, key).toUnit(Units.KILOWATT_HOUR);
        if (kilowattHours == null) {
            throw new EnergyMetadataParseException(key + " must be an energy like '4 kWh', not '" + text + "'");
        }
        return new QuantityType<>(finite(kilowattHours.doubleValue(), key), Units.KILOWATT_HOUR);
    }

    private static QuantityType<Power> toPower(String text, String key) throws EnergyMetadataParseException {
        return asPower(toQuantity(text, key), key);
    }

    private static QuantityType<Power> asPower(QuantityType<?> quantity, String key)
            throws EnergyMetadataParseException {
        QuantityType<?> watts = quantity.toUnit(Units.WATT);
        if (watts == null) {
            throw new EnergyMetadataParseException(key + " must be a power, not '" + quantity + "'");
        }
        return new QuantityType<>(watts.doubleValue(), Units.WATT);
    }

    private static @Nullable QuantityType<?> bound(Map<String, Object> configuration, String key)
            throws EnergyMetadataParseException {
        QuantityType<?> quantity = quantity(configuration, key);
        if (quantity == null) {
            return null;
        }
        QuantityType<?> amperes = quantity.toUnit(Units.AMPERE);
        if (amperes != null) {
            return new QuantityType<>(amperes.doubleValue(), Units.AMPERE);
        }
        QuantityType<?> watts = quantity.toUnit(Units.WATT);
        if (watts == null) {
            throw new EnergyMetadataParseException(key + " must be a power or a current, not '" + quantity + "'");
        }
        return new QuantityType<>(watts.doubleValue(), Units.WATT);
    }

    private static @Nullable QuantityType<?> quantity(Map<String, Object> configuration, String key)
            throws EnergyMetadataParseException {
        Object raw = configuration.get(key);
        if (raw instanceof Number number) {
            return new QuantityType<>(finite(number.doubleValue(), key), Units.WATT);
        }
        String text = text(configuration, key);
        return text == null ? null : toQuantity(text, key);
    }

    private static QuantityType<?> toQuantity(String text, String key) throws EnergyMetadataParseException {
        if (PLAIN_NUMBER.matcher(text).matches()) {
            return new QuantityType<>(toDouble(text, key), Units.WATT);
        }
        // QuantityType reads with an English locale, where a comma groups digits: "2,4 kW" would become 24 kW.
        String numberPart = text.split("\\s+", 2)[0];
        if (numberPart.indexOf(',') >= 0) {
            throw new EnergyMetadataParseException(key + " has a comma in the number, use a dot as decimal separator: "
                    + "2.4 kW, not '" + text + "'");
        }
        try {
            QuantityType<?> quantity = new QuantityType<>(text);
            return new QuantityType<>(finite(quantity.doubleValue(), key), quantity.getUnit());
        } catch (IllegalArgumentException e) {
            throw new EnergyMetadataParseException(
                    key + " must be a number with a unit like '2.4 kW', not '" + text + "'", e);
        }
    }

    private static @Nullable Duration duration(Map<String, Object> configuration, String key)
            throws EnergyMetadataParseException {
        String text = text(configuration, key);
        if (text == null) {
            return null;
        }
        try {
            return DurationUtils.parse(text);
        } catch (IllegalArgumentException | ArithmeticException e) {
            throw new EnergyMetadataParseException(key + " must be a duration like '45 m', not '" + text + "'", e);
        }
    }
}
