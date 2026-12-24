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
package org.openhab.core.energy;

import java.time.Duration;
import java.util.Collections;
import java.util.Comparator;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.util.ModelChecks;
import org.openhab.core.library.types.QuantityType;

/**
 * A load the engine may steer, expressed through one of the four {@link PowerProfile} classes.
 *
 * @param id the stable participant id, defaulting to the name of the Item carrying the declaration
 * @param itemName the Item the engine steers
 * @param profile the control surface of this consumer
 * @param demand the declared future demand, or {@code null} if the consumer declares none
 * @param priority the allocation priority, lower is better
 * @param measureItemName the Item reporting measured power, or {@code null} if the consumer is unmetered
 * @param readyItemName the Item holding the readiness interlock, or {@code null} if the consumer is always ready
 * @param handsOff whether the engine must leave this consumer alone; it still reads it
 * @param phases the phase indices (1, 2 or 3) this consumer draws on; empty exempts it from per-phase limits
 * @param sinkId the actuation sink this consumer's decisions are written through, or {@code null} for the site-wide one
 * @param ackWindow how long a command to this consumer may go unacknowledged before it lapses, or {@code null} to use
 *            the engine's default
 * @param ackTolerance how far the reported value may sit from the commanded one and still acknowledge it - an absolute
 *            quantity in the control Item's own dimension - or {@code null} to require an exact match
 * @param maxReadingAge how old a reading from this consumer may be before it counts as stale, or {@code null} when it
 *            declares no age; {@code UNDEF}, {@code NULL} and unreadable states
 *            count as stale either way
 * @param meterItemName the Item holding the cumulative energy this consumer has used, or {@code null}
 * @param chargeMode the mode in force while no mode Item is declared or it holds no known mode
 * @param modeItemName the String Item holding the mode the user switches at runtime, or {@code null} for a fixed mode
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record EnergyConsumer(String id, String itemName, PowerProfile profile, @Nullable Demand demand, int priority,
        @Nullable String measureItemName, @Nullable String readyItemName, boolean handsOff, Set<Integer> phases,
        @Nullable String sinkId, @Nullable Duration ackWindow, @Nullable QuantityType<?> ackTolerance,
        @Nullable Duration maxReadingAge, @Nullable String meterItemName, ChargeMode chargeMode,
        @Nullable String modeItemName) implements EnergyParticipant {

    /**
     * The canonical allocation order: better priority first, ties broken on the participant id so that the order is
     * total, stateless and independent of registration or iteration order.
     */
    public static final Comparator<EnergyConsumer> PRIORITY_ORDER = Comparator.comparingInt(EnergyConsumer::priority)
            .thenComparing(EnergyConsumer::id);

    /**
     * Validates the consumer and takes an immutable, numerically ordered copy of the phase set.
     *
     * @throws IllegalArgumentException if an identifier or Item name is blank, a phase is not 1, 2 or 3, a declared
     *             duration is not positive, or the tolerance band is negative
     */
    public EnergyConsumer {
        id = ModelChecks.requireText(id, "id");
        itemName = ModelChecks.requireText(itemName, "itemName");
        String measure = measureItemName;
        if (measure != null) {
            measureItemName = ModelChecks.requireText(measure, "measureItemName");
        }
        String ready = readyItemName;
        if (ready != null) {
            readyItemName = ModelChecks.requireText(ready, "readyItemName");
        }
        String sink = sinkId;
        if (sink != null) {
            sinkId = ModelChecks.requireText(sink, "sinkId");
        }
        phases = Collections.unmodifiableSet(new TreeSet<>(ModelChecks.requirePhases(phases)));
        ackWindow = ModelChecks.requirePositiveOrNull(ackWindow, "ackWindow");
        ackTolerance = ModelChecks.requireNonNegativeOrNull(ackTolerance, "ackTolerance");
        maxReadingAge = ModelChecks.requirePositiveOrNull(maxReadingAge, "maxReadingAge");
        String meter = meterItemName;
        if (meter != null) {
            meterItemName = ModelChecks.requireText(meter, "meterItemName");
        }
        String modeItem = modeItemName;
        if (modeItem != null) {
            modeItemName = ModelChecks.requireText(modeItem, "modeItemName");
        }
    }

    /**
     * Creates a consumer identified by the Item carrying its declaration, with the default priority, no demand, no
     * measurement, no readiness interlock, no phase declaration and hands-off unset.
     *
     * @param itemName the Item the engine steers, which is also the participant id
     * @param profile the control surface of this consumer
     */
    public static EnergyConsumer of(String itemName, PowerProfile profile) {
        return of(itemName, itemName, profile, DEFAULT_PRIORITY);
    }

    /**
     * Creates a consumer with no demand, no measurement, no readiness interlock and no phase declaration.
     *
     * @param id the stable participant id
     * @param itemName the Item the engine steers
     * @param profile the control surface of this consumer
     * @param priority the allocation priority, lower is better
     */
    public static EnergyConsumer of(String id, String itemName, PowerProfile profile, int priority) {
        return new EnergyConsumer(id, itemName, profile, null, priority, null, null, false, Set.of(), null, null, null,
                null, null, ChargeMode.AUTO, null);
    }

    /** Returns a copy declaring the future demand of this consumer. */
    public EnergyConsumer withDemand(Demand declaredDemand) {
        return new EnergyConsumer(id, itemName, profile, declaredDemand, priority, measureItemName, readyItemName,
                handsOff, phases, sinkId, ackWindow, ackTolerance, maxReadingAge, meterItemName, chargeMode,
                modeItemName);
    }

    /** Returns a copy declaring the Item that reports what this consumer actually draws. */
    public EnergyConsumer withMeasurement(String itemNameOfMeasurement) {
        return new EnergyConsumer(id, itemName, profile, demand, priority, itemNameOfMeasurement, readyItemName,
                handsOff, phases, sinkId, ackWindow, ackTolerance, maxReadingAge, meterItemName, chargeMode,
                modeItemName);
    }

    /** Returns a copy declaring the Item that holds the cumulative energy this consumer has used. */
    public EnergyConsumer withMeter(String itemNameOfMeter) {
        return new EnergyConsumer(id, itemName, profile, demand, priority, measureItemName, readyItemName, handsOff,
                phases, sinkId, ackWindow, ackTolerance, maxReadingAge, itemNameOfMeter, chargeMode, modeItemName);
    }

    /** Returns a copy declaring the readiness interlock of this consumer. */
    public EnergyConsumer withReadiness(String itemNameOfInterlock) {
        return new EnergyConsumer(id, itemName, profile, demand, priority, measureItemName, itemNameOfInterlock,
                handsOff, phases, sinkId, ackWindow, ackTolerance, maxReadingAge, meterItemName, chargeMode,
                modeItemName);
    }

    /**
     * Returns a copy declaring how eagerly the engine runs this consumer, and optionally the Item that switches the
     * mode at runtime.
     *
     * @param declaredMode the mode in force while the Item is absent or holds no known mode
     * @param itemNameOfMode the String Item holding the mode, or {@code null} for a fixed mode
     */
    public EnergyConsumer withChargeMode(ChargeMode declaredMode, @Nullable String itemNameOfMode) {
        return new EnergyConsumer(id, itemName, profile, demand, priority, measureItemName, readyItemName, handsOff,
                phases, sinkId, ackWindow, ackTolerance, maxReadingAge, meterItemName, declaredMode, itemNameOfMode);
    }

    /** Returns a copy marked hands-off: the engine reads it and never steers it. */
    public EnergyConsumer withHandsOff() {
        return new EnergyConsumer(id, itemName, profile, demand, priority, measureItemName, readyItemName, true, phases,
                sinkId, ackWindow, ackTolerance, maxReadingAge, meterItemName, chargeMode, modeItemName);
    }

    /**
     * Returns a copy declaring the phases this consumer draws on.
     *
     * @throws IllegalArgumentException if a phase is not 1, 2 or 3
     */
    public EnergyConsumer withPhases(Set<Integer> declaredPhases) {
        return new EnergyConsumer(id, itemName, profile, demand, priority, measureItemName, readyItemName, handsOff,
                declaredPhases, sinkId, ackWindow, ackTolerance, maxReadingAge, meterItemName, chargeMode,
                modeItemName);
    }

    /** Returns a copy whose decisions are written through the named actuation sink rather than the site-wide one. */
    public EnergyConsumer withSink(String declaredSinkId) {
        return new EnergyConsumer(id, itemName, profile, demand, priority, measureItemName, readyItemName, handsOff,
                phases, declaredSinkId, ackWindow, ackTolerance, maxReadingAge, meterItemName, chargeMode,
                modeItemName);
    }

    /**
     * Returns a copy whose commands lapse after the declared window rather than after the engine's default.
     *
     * @throws IllegalArgumentException if the window is not positive
     */
    public EnergyConsumer withAckWindow(Duration declaredWindow) {
        return new EnergyConsumer(id, itemName, profile, demand, priority, measureItemName, readyItemName, handsOff,
                phases, sinkId, declaredWindow, ackTolerance, maxReadingAge, meterItemName, chargeMode, modeItemName);
    }

    /**
     * Returns a copy that accepts a reported value within the declared band as an acknowledgement.
     *
     * @throws IllegalArgumentException if the band is negative
     */
    public EnergyConsumer withAckTolerance(QuantityType<?> declaredTolerance) {
        return new EnergyConsumer(id, itemName, profile, demand, priority, measureItemName, readyItemName, handsOff,
                phases, sinkId, ackWindow, declaredTolerance, maxReadingAge, meterItemName, chargeMode, modeItemName);
    }

    /**
     * Returns a copy whose readings count as stale once they are older than the declared age.
     *
     * @throws IllegalArgumentException if the age is not positive
     */
    public EnergyConsumer withMaxReadingAge(Duration declaredAge) {
        return new EnergyConsumer(id, itemName, profile, demand, priority, measureItemName, readyItemName, handsOff,
                phases, sinkId, ackWindow, ackTolerance, declaredAge, meterItemName, chargeMode, modeItemName);
    }

    /** Returns the level gate of this consumer. */
    public Optional<LevelGate> levelGate() {
        return profile instanceof SimpleProfile simple ? Optional.of(simple.levelGate()) : Optional.empty();
    }

    /**
     * Returns the power figure scheduling and electrical limits book against this consumer: the maximum for a
     * Controllable, the mean draw for a Batch, the rated power (or else the on-threshold, see
     * {@link #ratingIsInferred()}) for a Simple, none for a ModeControllable.
     */
    public Optional<QuantityType<?>> powerFigure() {
        return switch (profile) {
            case SimpleProfile simple -> simple.powerFigure().map(QuantityType.class::cast);
            case ControllableProfile controllable -> Optional.of(controllable.max());
            case BatchProfile batch -> Optional.of(batch.meanPower());
            case ModeControllableProfile ignored -> Optional.empty();
        };
    }

    /** Returns the power figure to book while admitting this consumer - deciding whether there is room to start it. */
    public Optional<QuantityType<?>> admissionFigure() {
        return profile instanceof BatchProfile batch ? Optional.of(batch.admissionPower()) : powerFigure();
    }

    /** Tests whether the figure this consumer is booked at was inferred rather than declared. */
    public boolean ratingIsInferred() {
        return profile instanceof SimpleProfile simple && simple.ratingIsInferred() && simple.onThreshold() != null;
    }

    /** Tests whether this consumer declares a readiness interlock. */
    public boolean hasReadinessInterlock() {
        return readyItemName != null;
    }

    /** Tests whether this consumer reports measured power. */
    public boolean isMetered() {
        return measureItemName != null;
    }

    /** Tests whether this consumer declares the phases it draws on. */
    public boolean declaresPhases() {
        return !phases.isEmpty();
    }

    /**
     * Tests whether this consumer declares a device protection whose elapsed time is measured from the steered Item's
     * own state history.
     */
    public boolean declaresProtections() {
        return profile instanceof SimpleProfile simple && simple.declaresProtections();
    }
}
