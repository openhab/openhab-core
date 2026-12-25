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
 * The metadata value is {@code provider} or {@code consumer}, in any case.
 * <p>
 * Keys are case-sensitive. A key that is not in the table, or that belongs to another profile class than the
 * declared one, is ignored with a warning. A value that cannot be read refuses the whole declaration.
 * <p>
 * A bare number, or a numeric metadata value, is watts wherever a power is read; the exceptions are
 * {@code ackTolerance} on a {@code controllable} consumer, which takes the unit of its {@code min}, and
 * {@code demand}, which refuses a bare number. A power may carry its own unit, as in {@code 2.4 kW}; {@code min},
 * {@code max} and {@code ackTolerance} also take amperes. The decimal separator is a dot, a comma in a number is
 * refused; only an ISO-8601 duration may write a fraction of a second with a comma, as in {@code PT0,5S}.
 * <p>
 * A duration always carries a unit, either ISO-8601 or as in {@code 1h 30m}; a bare number is refused. A flag is
 * {@code true} or {@code false} in any case, nothing else.
 * <p>
 * The keys:
 *
 * <table>
 * <caption>Keys of an {@code energy} declaration</caption>
 * <tr>
 * <th>Key</th>
 * <th>Applies to</th>
 * <th>Value</th>
 * <th>Default</th>
 * <th>Rules</th>
 * </tr>
 * <tr>
 * <td>{@code id}</td>
 * <td>provider, consumer</td>
 * <td>text</td>
 * <td>the Item name</td>
 * <td>The stable participant id.</td>
 * </tr>
 * <tr>
 * <td>{@code priority}</td>
 * <td>provider, consumer</td>
 * <td>whole number</td>
 * <td>{@code 100}</td>
 * <td>Lower is better, on one scale for providers and consumers.</td>
 * </tr>
 * <tr>
 * <td>{@code sink}</td>
 * <td>provider, consumer</td>
 * <td>text</td>
 * <td>none</td>
 * <td>The id of the sink that carries commands to the participant.</td>
 * </tr>
 * <tr>
 * <td>{@code ackWindow}</td>
 * <td>provider, consumer</td>
 * <td>duration, above zero</td>
 * <td>none</td>
 * <td>The time within which a command is to be acknowledged.</td>
 * </tr>
 * <tr>
 * <td>{@code ackTolerance}</td>
 * <td>provider, consumer</td>
 * <td>power or current, not negative</td>
 * <td>none, an exact match is required</td>
 * <td>The largest difference between a reported and a commanded value that counts as an acknowledgement. On a
 * {@code controllable} consumer a bare number takes the unit of {@code min}, and a tolerance in another
 * dimension than {@code min} is refused. Everywhere else a bare number is watts, and a power or a current is
 * accepted whatever the setpoint.</td>
 * </tr>
 * <tr>
 * <td>{@code maxAge}</td>
 * <td>provider, consumer</td>
 * <td>duration, above zero</td>
 * <td>none</td>
 * <td>The age beyond which a reading is out of date.</td>
 * </tr>
 * <tr>
 * <td>{@code meter}</td>
 * <td>provider, consumer</td>
 * <td>Item name</td>
 * <td>none</td>
 * <td>A cumulative energy counter. Provider: what a grid imported, a PV produced, a battery charged. Consumer:
 * what it has used.</td>
 * </tr>
 * <tr>
 * <td>{@code role}</td>
 * <td>provider</td>
 * <td>{@code grid}, {@code pv} ({@code solar}), {@code battery} ({@code storage}), {@code wind},
 * {@code generator} ({@code genset}, {@code chp}), {@code producer} ({@code other})</td>
 * <td>required</td>
 * <td>Any case.</td>
 * </tr>
 * <tr>
 * <td>{@code control}</td>
 * <td>provider</td>
 * <td>Item name</td>
 * <td>none, the provider takes no setpoint</td>
 * <td>The Item that accepts a setpoint. Needs {@code min} and {@code max}.</td>
 * </tr>
 * <tr>
 * <td>{@code min}, {@code max}</td>
 * <td>provider</td>
 * <td>power or current</td>
 * <td>none</td>
 * <td>Both are needed with {@code control}, and both in the same dimension, {@code min} not above {@code max}.
 * Without {@code control} they take no effect on a setpoint and a warning says so, but they are still read and
 * checked the same way, so a bad pair refuses the declaration.</td>
 * </tr>
 * <tr>
 * <td>{@code soc}</td>
 * <td>provider</td>
 * <td>Item name</td>
 * <td>none</td>
 * <td>The Item holding the state of charge.</td>
 * </tr>
 * <tr>
 * <td>{@code invert}</td>
 * <td>provider</td>
 * <td>{@code true} or {@code false}</td>
 * <td>{@code false}</td>
 * <td>The device counts the other way round to grid positive = export, PV positive = producing, battery positive
 * = charging, as a battery that reports charging as negative.</td>
 * </tr>
 * <tr>
 * <td>{@code returnMeter}</td>
 * <td>provider</td>
 * <td>Item name</td>
 * <td>none</td>
 * <td>The opposite cumulative counter: what a grid exported, a battery discharged. Ignored with a warning for
 * {@code pv}, {@code wind}, {@code generator} and {@code producer}.</td>
 * </tr>
 * <tr>
 * <td>{@code phase1}, {@code phase2}, {@code phase3}</td>
 * <td>provider</td>
 * <td>Item name</td>
 * <td>none</td>
 * <td>The reading Item of that phase.</td>
 * </tr>
 * <tr>
 * <td>{@code profile}</td>
 * <td>consumer</td>
 * <td>{@code simple}, {@code controllable}, {@code mode} ({@code modecontrollable}), {@code batch}</td>
 * <td>required</td>
 * <td>Any case. It decides which of the profile keys below are known.</td>
 * </tr>
 * <tr>
 * <td>{@code measure}</td>
 * <td>consumer</td>
 * <td>Item name</td>
 * <td>none</td>
 * <td>The Item reporting measured power.</td>
 * </tr>
 * <tr>
 * <td>{@code ready}</td>
 * <td>consumer</td>
 * <td>Item name</td>
 * <td>none</td>
 * <td>The Item holding the readiness interlock.</td>
 * </tr>
 * <tr>
 * <td>{@code handsOff}</td>
 * <td>consumer</td>
 * <td>{@code true} or {@code false}</td>
 * <td>{@code false}</td>
 * <td>The consumer is not to be controlled; its values may still be read.</td>
 * </tr>
 * <tr>
 * <td>{@code phases}</td>
 * <td>consumer</td>
 * <td>comma-separated whole numbers from 1 to 3</td>
 * <td>none</td>
 * <td>The phases the consumer draws on.</td>
 * </tr>
 * <tr>
 * <td>{@code demand}</td>
 * <td>consumer</td>
 * <td>energy with a unit, as in {@code 4 kWh}, not negative</td>
 * <td>none</td>
 * <td>A bare number is refused. Needs {@code deadline}, and the other way round.</td>
 * </tr>
 * <tr>
 * <td>{@code deadline}</td>
 * <td>consumer</td>
 * <td>time of day, as in {@code 07:00} or {@code 07:00:30}, with a two-digit hour</td>
 * <td>none</td>
 * <td>Repeats every day. Needs {@code demand}.</td>
 * </tr>
 * <tr>
 * <td>{@code consecutive}</td>
 * <td>consumer</td>
 * <td>{@code true} or {@code false}</td>
 * <td>{@code false}</td>
 * <td>Read only together with {@code demand}: the demand must be served in contiguous slots.</td>
 * </tr>
 * <tr>
 * <td>{@code chargeMode}</td>
 * <td>consumer</td>
 * <td>{@code auto}, {@code off}, {@code surplus}, {@code minsurplus}, {@code fast}</td>
 * <td>{@code auto}</td>
 * <td>Any case. {@code auto} applies to every consumer. {@code off}, {@code surplus} and {@code fast} apply
 * to {@code controllable} and {@code simple} consumers, {@code minsurplus} to {@code controllable} consumers
 * only. Where a mode does not apply it is read as {@code auto} with a warning.</td>
 * </tr>
 * <tr>
 * <td>{@code modeItem}</td>
 * <td>consumer</td>
 * <td>Item name</td>
 * <td>none</td>
 * <td>The String Item that holds the mode at runtime. Only for {@code controllable} and {@code simple}
 * consumers; for the others it is ignored with a warning.</td>
 * </tr>
 * <tr>
 * <td>{@code level}</td>
 * <td>simple consumer</td>
 * <td>{@code blocked}, {@code normal}, {@code encouraged}, {@code overcapacity}</td>
 * <td>{@code blocked}, which is any level</td>
 * <td>The lowest site level at which the consumer may run. Any case. On another profile it is ignored with a
 * warning.</td>
 * </tr>
 * <tr>
 * <td>{@code onThreshold}</td>
 * <td>simple consumer</td>
 * <td>power, not negative</td>
 * <td>none</td>
 * <td>The surplus above which the device may be switched on.</td>
 * </tr>
 * <tr>
 * <td>{@code ratedPower}</td>
 * <td>simple or batch consumer</td>
 * <td>power</td>
 * <td>none for {@code simple}, required for {@code batch}</td>
 * <td>Not negative for {@code simple}, above zero for {@code batch}.</td>
 * </tr>
 * <tr>
 * <td>{@code minOn}, {@code maxOn}, {@code minOff}, {@code maxOff}</td>
 * <td>simple consumer</td>
 * <td>duration, zero or more</td>
 * <td>none</td>
 * <td>The shortest and longest time the device is to stay on, and to stay off. A minimum may not exceed its
 * maximum.</td>
 * </tr>
 * <tr>
 * <td>{@code min}, {@code max}</td>
 * <td>controllable consumer</td>
 * <td>power or current</td>
 * <td>required</td>
 * <td>Both in the same dimension, {@code min} not negative and not above {@code max}.</td>
 * </tr>
 * <tr>
 * <td>{@code belowMinimum}</td>
 * <td>controllable consumer</td>
 * <td>{@code stop}, {@code hold}</td>
 * <td>{@code stop}</td>
 * <td>What the owner wants while the surplus offered to the device stays below {@code min}. {@code stop}: solar
 * only, the device is not to run; {@code hold}: the device is to keep {@code min}, the difference drawn from the
 * grid. Any case.</td>
 * </tr>
 * <tr>
 * <td>{@code modes}</td>
 * <td>mode consumer</td>
 * <td>comma-separated names, at least two, none twice</td>
 * <td>required</td>
 * <td>The modes the device accepts, most restricted first. Case counts: {@code Normal} and {@code normal} are
 * two modes.</td>
 * </tr>
 * <tr>
 * <td>{@code modeDraws}</td>
 * <td>mode consumer</td>
 * <td>comma-separated {@code name=power} pairs, as in {@code normal=800, forced=2400}</td>
 * <td>none</td>
 * <td>Each name must be one of {@code modes}, written the same way, case included. A draw is not
 * negative. A name given twice keeps its last draw.</td>
 * </tr>
 * <tr>
 * <td>{@code runtime}</td>
 * <td>batch consumer</td>
 * <td>duration, above zero</td>
 * <td>required</td>
 * <td>The wall-clock length of the program.</td>
 * </tr>
 * <tr>
 * <td>{@code shape}</td>
 * <td>batch consumer</td>
 * <td>comma-separated numbers</td>
 * <td>none, the program draws {@code ratedPower} throughout</td>
 * <td>The draw as fractions of {@code ratedPower}, evenly spaced across {@code runtime}, none negative and not
 * all zero. {@code ratedPower} times the highest fraction must be a finite number of watts.</td>
 * </tr>
 * </table>
 * <p>
 * The rules say what a value declares. This bundle only reads the values into the participant model and acts on none
 * of them.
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
    public record ParsedDeclaration(EnergyParticipant participant, List<String> warnings) {

        /** Copies the warnings so the record stays immutable. */
        public ParsedDeclaration {
            warnings = List.copyOf(warnings);
        }
    }

    public static ParsedDeclaration parse(String itemName, String value, Map<String, Object> configuration)
            throws EnergyMetadataParseException {
        List<String> warnings = new ArrayList<>();
        try {
            EnergyParticipant participant = switch (value.trim().toLowerCase(Locale.ROOT)) {
                case VALUE_PROVIDER -> parseProvider(itemName, configuration, warnings);
                case VALUE_CONSUMER -> parseConsumer(itemName, configuration, warnings);
                default -> throw new EnergyMetadataParseException(
                        "the value must be '" + VALUE_PROVIDER + "' or '" + VALUE_CONSUMER + "', not '" + value + "'");
            };
            return new ParsedDeclaration(participant, warnings);
        } catch (IllegalArgumentException | ArithmeticException | DateTimeException e) {
            throw new EnergyMetadataParseException(e.getMessage(), e);
        }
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
            warnings.add(
                    KEY_MIN + " and " + KEY_MAX + " take no effect on a setpoint without a " + KEY_CONTROL + " item");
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
                ackTolerance(configuration,
                        profile instanceof ControllableProfile controllable ? controllable.min() : null),
                duration(configuration, KEY_MAX_AGE), text(configuration, KEY_METER), chargeMode, modeItem);
    }

    /** Reads the charge mode, which only some profile classes apply. */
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

    /** Reads an energy, which must carry its own unit: a bare number is refused. */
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

    /**
     * Reads the acknowledgement tolerance of a consumer. A bare number is in the unit of the setpoint bound, amperes
     * for a current setpoint; without a setpoint bound it is watts, as every other bare quantity.
     */
    private static @Nullable QuantityType<?> ackTolerance(Map<String, Object> configuration,
            @Nullable QuantityType<?> setpoint) throws EnergyMetadataParseException {
        QuantityType<?> tolerance = bound(configuration, KEY_ACK_TOLERANCE);
        String text = text(configuration, KEY_ACK_TOLERANCE);
        if (tolerance != null && setpoint != null && text != null && PLAIN_NUMBER.matcher(text).matches()) {
            return new QuantityType<>(tolerance.doubleValue(), setpoint.getUnit());
        }
        return tolerance;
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
