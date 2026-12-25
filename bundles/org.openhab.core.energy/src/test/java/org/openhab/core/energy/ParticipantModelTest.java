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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * Tests the invariants of the participant model data types.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ParticipantModelTest {

    @Test
    public void energyLevelsAreOrderedAndCarryTheirCodes() {
        assertThat(Stream.of(EnergyLevel.values()).map(EnergyLevel::code).toList(), is(List.of(0, 1, 2, 3)));
        assertThat(EnergyLevel.OVERCAPACITY.atLeast(EnergyLevel.ENCOURAGED), is(true));
        assertThat(EnergyLevel.NORMAL.atLeast(EnergyLevel.ENCOURAGED), is(false));
    }

    @Test
    public void levelGateCollapsesTheScaleToAllowOrDeny() {
        LevelGate encouraged = LevelGate.atLeast(EnergyLevel.ENCOURAGED);
        assertThat(encouraged.permits(EnergyLevel.ENCOURAGED), is(true));
        assertThat(encouraged.permits(EnergyLevel.OVERCAPACITY), is(true));
        assertThat(encouraged.permits(EnergyLevel.NORMAL), is(false));
        assertThat(LevelGate.always().permits(EnergyLevel.BLOCKED), is(true));
        assertThat(LevelGate.always().minimumLevel(), is(EnergyLevel.BLOCKED));
    }

    @Test
    public void theGateAlwaysNamesALevelAndNeverMeansHandsOff() {
        for (EnergyLevel level : EnergyLevel.values()) {
            assertThat(LevelGate.atLeast(level).permits(EnergyLevel.OVERCAPACITY), is(true));
        }
        assertThat(EnergyConsumer.of("pump", "Pool_Pump", SimpleProfile.plain(), 5).handsOff(), is(false));
    }

    @Test
    public void everyRoleButTheGridAndABatteryIsProduction() {
        assertThat(ProviderRole.GRID.isProduction(), is(false));
        assertThat(ProviderRole.BATTERY.isProduction(), is(false));
        for (ProviderRole role : List.of(ProviderRole.PV, ProviderRole.WIND, ProviderRole.GENERATOR,
                ProviderRole.PRODUCER)) {
            assertThat(role.isProduction(), is(true));
        }
    }

    @Test
    public void providerRolesAndProfileKindsParseTheirAliases() {
        assertThat(ProviderRole.parse("SOLAR"), is(Optional.of(ProviderRole.PV)));
        assertThat(ProviderRole.parse(" storage "), is(Optional.of(ProviderRole.BATTERY)));
        assertThat(ProviderRole.parse("wind"), is(Optional.of(ProviderRole.WIND)));
        assertThat(ProviderRole.parse("CHP"), is(Optional.of(ProviderRole.GENERATOR)));
        assertThat(ProviderRole.parse("other"), is(Optional.of(ProviderRole.PRODUCER)));
        assertThat(ProviderRole.parse("nuclear").isEmpty(), is(true));
        assertThat(PowerProfile.Kind.parse("mode"), is(Optional.of(PowerProfile.Kind.MODE_CONTROLLABLE)));
        assertThat(PowerProfile.Kind.parse("batch"), is(Optional.of(PowerProfile.Kind.BATCH)));
    }

    @Test
    public void consumersOrderDeterministicallyByPriorityThenId() {
        EnergyConsumer boiler = EnergyConsumer.of("boiler", "Boiler_Switch", SimpleProfile.plain(), 2);
        EnergyConsumer heating = EnergyConsumer.of("heating", "Heating_Switch", SimpleProfile.plain(), 1);
        EnergyConsumer other = EnergyConsumer.of("aaa", "Other_Switch", SimpleProfile.plain(), 2);
        assertThat(Stream.of(boiler, heating, other).sorted(EnergyConsumer.PRIORITY_ORDER).map(EnergyConsumer::id)
                .toList(), is(List.of("heating", "aaa", "boiler")));
    }

    @Test
    public void levelGateIsReachableFromTheConsumerForSimpleConsumersOnly() {
        SimpleProfile gated = SimpleProfile.withGate(LevelGate.atLeast(EnergyLevel.ENCOURAGED));
        assertThat(EnergyConsumer.of("pump", "Pool_Pump", gated, 5).levelGate(),
                is(Optional.of(LevelGate.atLeast(EnergyLevel.ENCOURAGED))));
        assertThat(EnergyConsumer.of("wallbox", "Wallbox_Power", ControllableProfile.amperes(6, 32), 1).levelGate()
                .isEmpty(), is(true));
    }

    @Test
    public void handsOffIsReachableFromEveryProfileClass() {
        List<PowerProfile> everyClass = List.of(SimpleProfile.plain(), ControllableProfile.amperes(6, 32),
                ModeControllableProfile.of("blocked", "normal"), BatchProfile.flat(2000, Duration.ofHours(2)));

        for (PowerProfile profile : everyClass) {
            EnergyConsumer steered = EnergyConsumer.of("device", "Device_Item", profile, 10);
            assertThat("a fresh declaration is steerable", steered.handsOff(), is(false));
            assertThat("class " + profile.kind() + " can be marked hands-off", steered.withHandsOff().handsOff(),
                    is(true));
        }
    }

    @Test
    public void aHandsOffConsumerStillCarriesItsMeasurementAndItsFigure() {
        EnergyConsumer fridge = EnergyConsumer.of("fridge", "Fridge_Switch", SimpleProfile.switchingAt(150), 30)
                .withMeasurement("Fridge_Power").withPhases(Set.of(1)).withHandsOff();

        assertThat(fridge.handsOff(), is(true));
        assertThat(fridge.isMetered(), is(true));
        assertThat(fridge.measureItemName(), is("Fridge_Power"));
        assertThat(fridge.phases(), is(Set.of(1)));
        assertThat(fridge.powerFigure().orElseThrow().doubleValue(), closeTo(150, 0.001));
    }

    @Test
    public void anUndeclaredPriorityIsTheSameHundredOnEveryDeclarationPath() {
        assertThat(EnergyParticipant.DEFAULT_PRIORITY, is(100));
        assertThat(EnergyConsumer.of("Boiler_Switch", SimpleProfile.plain()).priority(), is(100));
        assertThat(EnergyProvider.of("Battery_Power", ProviderRole.BATTERY).priority(), is(100));
        assertThat(EnergyProvider
                .controllable("battery", "Battery_Power", ProviderRole.BATTERY, "Battery_Setpoint", -3000, 3000, null)
                .withPriority(40).priority(), is(40));
    }

    @Test
    public void identityDefaultsToTheItemNameAndIsOverridable() {
        assertThat(EnergyConsumer.of("Boiler_Switch", SimpleProfile.plain()).id(), is("Boiler_Switch"));
        assertThat(EnergyProvider.of("Grid_Power", ProviderRole.GRID).id(), is("Grid_Power"));
        assertThat(EnergyConsumer.of("boiler", "Boiler_Switch", SimpleProfile.plain(), 1).id(), is("boiler"));
    }

    @Test
    public void controllableProfileAcceptsPowerOrCurrentButNotAMix() {
        assertThat(ControllableProfile.amperes(6, 32).isCurrentBased(), is(true));
        assertThat(ControllableProfile.watts(0, 11000).isPowerBased(), is(true));
        assertThrows(IllegalArgumentException.class,
                () -> new ControllableProfile(new QuantityType<>("6 A"), new QuantityType<>("11000 W")));
        assertThrows(IllegalArgumentException.class, () -> ControllableProfile.amperes(32, 6));
    }

    @Test
    public void modeControllableProfileNeedsAtLeastTwoDistinctModes() {
        ModeControllableProfile heatPump = ModeControllableProfile.of("blocked", "normal", "encouraged", "forced");
        assertThat(heatPump.size(), is(4));
        assertThat(heatPump.mostRestricted(), is("blocked"));
        assertThat(heatPump.leastRestricted(), is("forced"));
        assertThat(heatPump.indexOf("encouraged").getAsInt(), is(2));
        assertThat(heatPump.indexOf("nope").isEmpty(), is(true));
        assertThrows(IllegalArgumentException.class, () -> ModeControllableProfile.of("only"));
        assertThrows(IllegalArgumentException.class, () -> ModeControllableProfile.of("a", "a"));
    }

    @Test
    public void aModeCarriesNoPowerFigureUnlessTheSiteDeclaresOne() {
        ModeControllableProfile plain = ModeControllableProfile.of("blocked", "normal", "encouraged", "forced");
        assertThat(plain.declaresModeDraws(), is(false));
        assertThat(plain.drawOf("forced").isEmpty(), is(true));
        assertThat(EnergyConsumer.of("hp", "HeatPump_Mode", plain, 10).powerFigure().isEmpty(), is(true));
        assertThat(EnergyConsumer.of("hp", "HeatPump_Mode", plain, 10).admissionFigure().isEmpty(), is(true));

        ModeControllableProfile declared = plain.withModeDraws(Map.of("forced", new QuantityType<>(2400, Units.WATT)));
        assertThat(declared.declaresModeDraws(), is(true));
        assertThat(declared.drawOf("forced").orElseThrow().doubleValue(), closeTo(2400, 0.001));
        assertThat("a figure for one mode says nothing about the others", declared.drawOf("normal").isEmpty(),
                is(true));
        assertThrows(IllegalArgumentException.class,
                () -> plain.withModeDraws(Map.of("turbo", new QuantityType<>(2400, Units.WATT))));
    }

    @Test
    public void simpleProfileRejectsInconsistentProtectionTimes() {
        assertThrows(IllegalArgumentException.class, () -> new SimpleProfile(null, null, Duration.ofMinutes(30),
                Duration.ofMinutes(10), null, null, LevelGate.always()));
        assertThrows(IllegalArgumentException.class,
                () -> new SimpleProfile(null, null, null, null, Duration.ofMinutes(-1), null, LevelGate.always()));
    }

    @Test
    public void aSimpleConsumerWithoutARatingFallsBackToItsThresholdAndReportsTheGap() {
        SimpleProfile inferred = SimpleProfile.switchingAt(1500);
        EnergyConsumer withoutRating = EnergyConsumer.of("boiler", "Boiler_Switch", inferred, 10);
        assertThat(withoutRating.powerFigure().orElseThrow().doubleValue(), closeTo(1500, 0.001));
        assertThat(withoutRating.ratingIsInferred(), is(true));

        SimpleProfile declared = new SimpleProfile(new QuantityType<>(1500, Units.WATT),
                new QuantityType<>(2200, Units.WATT), null, null, null, null, LevelGate.always());
        EnergyConsumer withRating = EnergyConsumer.of("boiler", "Boiler_Switch", declared, 10);
        assertThat(withRating.powerFigure().orElseThrow().doubleValue(), closeTo(2200, 0.001));
        assertThat(withRating.ratingIsInferred(), is(false));
        assertThat("the switching figure is untouched by the booking figure",
                Objects.requireNonNull(declared.onThreshold()).doubleValue(), closeTo(1500, 0.001));
    }

    @Test
    public void thePowerFigureIsFixedByTheProfileClass() {
        EnergyConsumer wallbox = EnergyConsumer.of("wallbox", "Wallbox_Current", ControllableProfile.amperes(6, 32), 1);
        assertThat(wallbox.powerFigure().orElseThrow(), is(new QuantityType<>("32 A")));
        assertThat(wallbox.admissionFigure().orElseThrow(), is(new QuantityType<>("32 A")));

        BatchProfile dishwasher = new BatchProfile(new QuantityType<>(2000, Units.WATT), Duration.ofHours(3),
                LoadCurve.of(0.1, 1.0, 0.2));
        EnergyConsumer batch = EnergyConsumer.of("dishwasher", "Dishwasher_Start", dishwasher, 40);
        assertThat(batch.powerFigure().orElseThrow().doubleValue(), closeTo(866.6667, 0.001));
        assertThat("admission books the peak the site has to survive",
                batch.admissionFigure().orElseThrow().doubleValue(), closeTo(2000, 0.001));
    }

    @Test
    public void batchProfileMeanPowerFollowsTheLoadCurve() {
        BatchProfile flat = BatchProfile.flat(2000, Duration.ofHours(2));
        assertThat(flat.meanPower().doubleValue(), closeTo(2000, 0.001));
        LoadCurve curve = LoadCurve.of(0.1, 1.0, 0.2);
        BatchProfile shaped = new BatchProfile(new QuantityType<>(2000, Units.WATT), Duration.ofHours(3), curve);
        assertThat(shaped.meanFraction(), closeTo(0.4333333, 0.0000001));
        assertThat(shaped.meanPower().doubleValue(), closeTo(866.6667, 0.001));
        assertThat(curve.peakFraction(), closeTo(1.0, 0.0000001));
        assertThat(shaped.peakFraction(), closeTo(1.0, 0.0000001));
        assertThat(flat.peakFraction(), closeTo(1.0, 0.0000001));
        assertThat(LoadCurve.of(0.2, 0.5, 0.3).peakFraction(), closeTo(0.5, 0.0000001));
        assertThrows(IllegalArgumentException.class, () -> LoadCurve.of(0, 0));
        assertThrows(IllegalArgumentException.class, () -> BatchProfile.flat(2000, Duration.ZERO));
    }

    @Test
    public void batteryProviderCarriesASignedClampAndAStateOfCharge() {
        EnergyProvider battery = EnergyProvider.controllable("battery", "Battery_Power", ProviderRole.BATTERY,
                "Battery_Setpoint", -3000, 3000, "Battery_SoC");
        assertThat(battery.isControllable(), is(true));
        assertThat(battery.hasStateOfCharge(), is(true));
        assertThat("a positive setpoint is the charging end of the clamp",
                Objects.requireNonNull(battery.maxPower()).doubleValue(), closeTo(3000, 0.001));
        assertThat(EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID).isControllable(), is(false));
        assertThrows(IllegalArgumentException.class,
                () -> EnergyProvider.controllable("b", "I", ProviderRole.BATTERY, "C", 3000, -3000, null));
        assertThrows(IllegalArgumentException.class, () -> EnergyProvider.of(" ", "I", ProviderRole.GRID));
    }

    @Test
    public void aDeviceThatCountsTheOtherWayRoundIsMarkedInverted() {
        EnergyProvider battery = EnergyProvider.controllable("battery", "Battery_Power", ProviderRole.BATTERY,
                "Battery_Setpoint", -3000, 3000, null);
        EnergyProvider hybrid = battery.inverted();

        assertThat(battery.invert(), is(false));
        assertThat(hybrid.invert(), is(true));
        assertThat(hybrid.minPower(), is(battery.minPower()));
        assertThat(EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID).invert(), is(false));
    }

    @Test
    public void aControllableProviderMustCarryACompleteClamp() {
        assertThrows(IllegalArgumentException.class,
                () -> new EnergyProvider("battery", "Battery_Power", ProviderRole.BATTERY, "Battery_Setpoint", null,
                        null, null, 100, false, Map.of(), null, null, null, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new EnergyProvider("battery", "Battery_Power", ProviderRole.BATTERY, "Battery_Setpoint",
                        new QuantityType<>(-3000, Units.WATT), null, null, 100, false, Map.of(), null, null, null, null,
                        null, null));
        assertThat("an uncontrollable provider needs none",
                EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID).minPower(), is(nullValue()));
    }

    @Test
    public void aProviderClampMayBeStatedAsAPowerOrAsACurrent() {
        EnergyProvider amps = new EnergyProvider("battery", "Battery_Power", ProviderRole.BATTERY, "Battery_Setpoint",
                new QuantityType<>("-16 A"), new QuantityType<>("16 A"), null, 100, false, Map.of(), null, null, null,
                null, null, null);
        assertThat(Objects.requireNonNull(amps.maxPower()).getUnit(), is(Units.AMPERE));
        assertThat(amps.isPowerClamped(), is(false));

        EnergyProvider watts = EnergyProvider.controllable("battery", "Battery_Power", ProviderRole.BATTERY,
                "Battery_Setpoint", -3000, 3000, null);
        assertThat(watts.isPowerClamped(), is(true));

        assertThrows(IllegalArgumentException.class,
                () -> new EnergyProvider("battery", "Battery_Power", ProviderRole.BATTERY, "Battery_Setpoint",
                        new QuantityType<>("-16 A"), new QuantityType<>("3000 W"), null, 100, false, Map.of(), null,
                        null, null, null, null, null));
    }

    @Test
    public void phasesAreTheIntegerIndicesOneToThree() {
        EnergyConsumer wallbox = EnergyConsumer.of("wallbox", "Wallbox_Current", ControllableProfile.amperes(6, 32), 1)
                .withPhases(Set.of(3, 1, 2));
        assertThat(wallbox.declaresPhases(), is(true));
        assertThat("the set is numerically ordered whatever order it was declared in", wallbox.phases(),
                is(Set.of(1, 2, 3)));
        assertThat(List.copyOf(wallbox.phases()), is(List.of(1, 2, 3)));

        EnergyConsumer unphased = EnergyConsumer.of("boiler", "Boiler_Switch", SimpleProfile.plain(), 10);
        assertThat("no phase declared is not three phases declared", unphased.declaresPhases(), is(false));
        assertThat(unphased.phases(), is(Set.of()));

        assertThrows(IllegalArgumentException.class, () -> unphased.withPhases(Set.of(0)));
        assertThrows(IllegalArgumentException.class, () -> unphased.withPhases(Set.of(4)));

        EnergyProvider grid = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID)
                .withPhaseItems(Map.of(1, "Grid_L1", 2, "Grid_L2", 3, "Grid_L3"));
        assertThat(grid.hasPerPhaseReadings(), is(true));
        assertThat(grid.phaseItemName(2), is(Optional.of("Grid_L2")));
        assertThat(EnergyProvider.of("pv", "PV_Power", ProviderRole.PV).hasPerPhaseReadings(), is(false));
        assertThrows(IllegalArgumentException.class, () -> grid.withPhaseItems(Map.of(4, "Grid_L4")));
    }

    @Test
    public void aParticipantMayNameItsOwnActuationSink() {
        EnergyConsumer wallbox = EnergyConsumer.of("wallbox", "Wallbox_Current", ControllableProfile.amperes(6, 32), 1);
        assertThat("nothing named means the site-wide sink", wallbox.sinkId(), is(nullValue()));
        assertThat(wallbox.withSink("ocpp").sinkId(), is("ocpp"));
        assertThat(EnergyProvider.of("battery", "Battery_Power", ProviderRole.BATTERY).withSink("modbus").sinkId(),
                is("modbus"));
        assertThrows(IllegalArgumentException.class, () -> wallbox.withSink(" "));
    }

    @Test
    public void dailyDeadlinesWrapPastMidnight() {
        ZoneId zone = ZoneId.of("Europe/Brussels");
        Deadline sevenAm = Deadline.daily(LocalTime.of(7, 0));
        ZonedDateTime beforeDeadline = ZonedDateTime.of(2023, 3, 24, 5, 0, 0, 0, zone);
        ZonedDateTime afterDeadline = ZonedDateTime.of(2023, 3, 24, 9, 0, 0, 0, zone);
        assertThat(sevenAm.resolve(beforeDeadline), is(ZonedDateTime.of(2023, 3, 24, 7, 0, 0, 0, zone).toInstant()));
        assertThat(sevenAm.resolve(afterDeadline), is(ZonedDateTime.of(2023, 3, 25, 7, 0, 0, 0, zone).toInstant()));
        Instant fixed = Instant.parse("2023-03-24T07:00:00Z");
        assertThat(Deadline.at(fixed).resolve(afterDeadline), is(fixed));
    }

    @Test
    public void demandCarriesEnergyDeadlineAndTheConsecutiveFlag() {
        Demand fourKwhBySeven = Demand.kilowattHoursBy(4, LocalTime.of(7, 0));
        assertThat(fourKwhBySeven.kilowattHours(), closeTo(4, 0.001));
        assertThat(fourKwhBySeven.consecutive(), is(false));
        assertThat(new Demand(new QuantityType<>(4, Units.KILOWATT_HOUR), Deadline.daily(LocalTime.NOON), true)
                .consecutive(), is(true));
        assertThrows(IllegalArgumentException.class, () -> Demand.kilowattHoursBy(-1, LocalTime.NOON));
        assertThrows(IllegalArgumentException.class,
                () -> Demand.of(new QuantityType<>("4 W"), Deadline.daily(LocalTime.NOON)));
    }

    @Test
    public void aControllableProfileRefusesANegativeMinimum() {
        assertThrows(IllegalArgumentException.class, () -> ControllableProfile.amperes(-6, 32));
        assertThrows(IllegalArgumentException.class, () -> ControllableProfile.watts(-1, 11000));
    }

    @Test
    public void aDailyDeadlineInTheHourTheClockSkipsDoesNotMoveOnTheNextDay() {
        ZoneId brussels = ZoneId.of("Europe/Brussels");
        ZonedDateTime afterTheGap = ZonedDateTime.of(2023, 3, 26, 4, 0, 0, 0, brussels);

        Instant deadline = Deadline.daily(LocalTime.of(2, 30)).resolve(afterTheGap);

        assertThat(deadline, is(ZonedDateTime.of(2023, 3, 27, 2, 30, 0, 0, brussels).toInstant()));
    }

    @Test
    public void theMeanOfVeryLargeSamplesStaysFinite() {
        assertThat(LoadCurve.of(1e308, 1e308).meanFraction(), is(closeTo(1e308, 1e294)));
    }

    @Test
    public void aRatingIsOnlyInferredWhenThereIsAThresholdToInferItFrom() {
        assertThat(SimpleProfile.plain().ratingIsInferred(), is(false));
        assertThat(SimpleProfile.switchingAt(1250).ratingIsInferred(), is(true));
    }

    @Test
    public void aSignIsJudgedOnALinearScale() {
        QuantityType<?> oneMilliwatt = new QuantityType<>(0, Units.DECIBEL_MILLIWATTS);
        QuantityType<?> aTenthOfAMilliwatt = new QuantityType<>(-10, Units.DECIBEL_MILLIWATTS);

        ModelChecks.requirePositive(oneMilliwatt, "ratedPower");
        ModelChecks.requireNotNegative(aTenthOfAMilliwatt, "ratedPower");
        assertThrows(IllegalArgumentException.class,
                () -> ModelChecks.requirePositive(new QuantityType<>(0, Units.WATT), "ratedPower"));
        assertThrows(IllegalArgumentException.class,
                () -> ModelChecks.requireNotNegative(new QuantityType<>(-1, Units.KILOWATT_HOUR), "energy"));
    }

    @Test
    public void aDailyDeadlineInTheHourTheClockRepeatsIsItsNextOccurrence() {
        ZoneId berlin = ZoneId.of("Europe/Berlin");
        ZonedDateTime betweenTheTwo = ZonedDateTime.ofInstant(Instant.parse("2026-10-25T00:45:00Z"), berlin);
        ZonedDateTime afterBoth = ZonedDateTime.ofInstant(Instant.parse("2026-10-25T01:45:00Z"), berlin);
        ZonedDateTime beforeBoth = ZonedDateTime.ofInstant(Instant.parse("2026-10-25T00:15:00Z"), berlin);
        Deadline deadline = Deadline.daily(LocalTime.of(2, 30));

        assertThat(deadline.resolve(beforeBoth), is(Instant.parse("2026-10-25T00:30:00Z")));
        assertThat(deadline.resolve(betweenTheTwo), is(Instant.parse("2026-10-25T01:30:00Z")));
        assertThat(deadline.resolve(afterBoth), is(Instant.parse("2026-10-26T01:30:00Z")));
    }

    @Test
    public void aBatchProgramTooLargeForAFinitePowerIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> new BatchProfile(new QuantityType<>(2000, Units.WATT), Duration.ofHours(1), LoadCurve.of(1e308)));
        assertThrows(IllegalArgumentException.class,
                () -> new BatchProfile(new QuantityType<>(1e308, Units.WATT), Duration.ofHours(1), LoadCurve.of(2, 1)));
        assertThat("the largest finite power is still a power",
                BatchProfile.flat(1e308, Duration.ofHours(1)).admissionPower().doubleValue(), is(1e308));
    }

    @Test
    public void aControllableConsumerAckToleranceMustBeInTheDimensionOfItsSetpoint() {
        EnergyConsumer wallbox = EnergyConsumer.of("Wallbox_Current", ControllableProfile.amperes(6, 16));
        assertThat(wallbox.withAckTolerance(new QuantityType<>("0.5 A")).ackTolerance(),
                is(new QuantityType<>("0.5 A")));
        assertThrows(IllegalArgumentException.class, () -> wallbox.withAckTolerance(new QuantityType<>("50 W")));
    }

    @Test
    public void aProviderAckToleranceIsNotCheckedAgainstItsClamp() {
        EnergyProvider battery = EnergyProvider.of("battery", "Battery_Power", ProviderRole.BATTERY)
                .withControl("Battery_Setpoint", new QuantityType<>("-16 A"), new QuantityType<>("16 A"));
        EnergyProvider tolerant = new EnergyProvider(battery.id(), battery.itemName(), battery.role(),
                battery.controlItemName(), battery.minPower(), battery.maxPower(), null, battery.priority(), false,
                Map.of(), null, null, new QuantityType<>("50 W"), null, null, null);

        assertThat(tolerant.ackTolerance(), is(new QuantityType<>("50 W")));
    }

    @Test
    public void aProviderGainsAClampAndAStateOfChargeThroughItsCopyMethods() {
        EnergyProvider battery = EnergyProvider.of("battery", "Battery_Power", ProviderRole.BATTERY)
                .withStateOfCharge("Battery_SoC")
                .withControl("Battery_Setpoint", new QuantityType<>("-16 A"), new QuantityType<>("16 A"));

        assertThat(battery.isControllable(), is(true));
        assertThat(battery.controlItemName(), is("Battery_Setpoint"));
        assertThat(battery.minPower(), is(new QuantityType<>("-16 A")));
        assertThat(battery.maxPower(), is(new QuantityType<>("16 A")));
        assertThat(battery.socItemName(), is("Battery_SoC"));
        assertThrows(IllegalArgumentException.class,
                () -> battery.withControl("Battery_Setpoint", new QuantityType<>("-16 A"), new QuantityType<>("3 kW")));
        assertThrows(IllegalArgumentException.class, () -> battery.withStateOfCharge(" "));
    }

    @Test
    public void everyCopyMethodSetsItsComponentAndKeepsTheRest() {
        Demand demand = Demand.of(new QuantityType<>(4, Units.KILOWATT_HOUR), Deadline.daily(LocalTime.of(7, 0)));
        EnergyConsumer wallbox = EnergyConsumer.of("Wallbox_Current", ControllableProfile.amperes(6, 16))
                .withDemand(demand).withMeter("Wallbox_Energy").withReadiness("Wallbox_Plugged")
                .withChargeMode(ChargeMode.SURPLUS, "Wallbox_Mode").withAckWindow(Duration.ofSeconds(30));

        assertThat(wallbox.demand(), is(demand));
        assertThat(wallbox.meterItemName(), is("Wallbox_Energy"));
        assertThat(wallbox.readyItemName(), is("Wallbox_Plugged"));
        assertThat(wallbox.chargeMode(), is(ChargeMode.SURPLUS));
        assertThat(wallbox.modeItemName(), is("Wallbox_Mode"));
        assertThat(wallbox.ackWindow(), is(Duration.ofSeconds(30)));
        assertThat(wallbox.withChargeMode(ChargeMode.FAST, null).modeItemName(), is(nullValue()));
        assertThrows(IllegalArgumentException.class, () -> wallbox.withAckWindow(Duration.ZERO));

        EnergyProvider grid = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID)
                .withMaxReadingAge(Duration.ofMinutes(2)).withMeters("Grid_Import", "Grid_Export");

        assertThat(grid.maxReadingAge(), is(Duration.ofMinutes(2)));
        assertThat(grid.meterItemName(), is("Grid_Import"));
        assertThat(grid.returnMeterItemName(), is("Grid_Export"));
        assertThat(grid.withMeters(null, null).meterItemName(), is(nullValue()));
        assertThrows(IllegalArgumentException.class, () -> grid.withMaxReadingAge(Duration.ofSeconds(-1)));

        ControllableProfile held = ControllableProfile.amperes(6, 16)
                .withBelowMinimum(ControllableProfile.BelowMinimum.HOLD);

        assertThat(held.stopsBelowMinimum(), is(false));
        assertThat(held.min(), is(new QuantityType<>(6, Units.AMPERE)));
        assertThat(held.withBelowMinimum(ControllableProfile.BelowMinimum.STOP).stopsBelowMinimum(), is(true));
    }
}
