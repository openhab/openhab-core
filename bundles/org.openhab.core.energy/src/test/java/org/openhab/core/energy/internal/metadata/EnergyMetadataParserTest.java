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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.time.LocalTime;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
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
import org.openhab.core.energy.ModeControllableProfile;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.internal.metadata.EnergyMetadataParser.ParsedDeclaration;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * Tests that the {@code energy} item metadata can declare each kind of participant.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EnergyMetadataParserTest {

    private static EnergyParticipant parse(String itemName, String value, Map<String, Object> configuration)
            throws EnergyMetadataParseException {
        return EnergyMetadataParser.parse(itemName, value, configuration).participant();
    }

    private static EnergyConsumer consumer(String itemName, Map<String, Object> configuration)
            throws EnergyMetadataParseException {
        EnergyParticipant participant = parse(itemName, "consumer", configuration);
        assertThat(participant, instanceOf(EnergyConsumer.class));
        return (EnergyConsumer) participant;
    }

    private static EnergyProvider provider(String itemName, Map<String, Object> configuration)
            throws EnergyMetadataParseException {
        EnergyParticipant participant = parse(itemName, "provider", configuration);
        assertThat(participant, instanceOf(EnergyProvider.class));
        return (EnergyProvider) participant;
    }

    @Test
    public void wallboxIsDeclaredOnAnExistingNumberItemAsControllable() throws EnergyMetadataParseException {
        EnergyConsumer wallbox = consumer("Wallbox_Current",
                Map.of("profile", "controllable", "min", "6 A", "max", "32 A", "priority", 1));

        assertThat(wallbox.id(), is("Wallbox_Current"));
        assertThat(wallbox.itemName(), is("Wallbox_Current"));
        assertThat(wallbox.priority(), is(1));
        assertThat(wallbox.profile(), instanceOf(ControllableProfile.class));
        ControllableProfile profile = (ControllableProfile) wallbox.profile();
        assertThat(profile.isCurrentBased(), is(true));
        assertThat(profile.min().doubleValue(), is(6.0));
        assertThat(profile.max().doubleValue(), is(32.0));
    }

    @Test
    public void aSetpointConsumerStopsBelowItsMinimumUnlessItIsDeclaredToHold() throws EnergyMetadataParseException {
        Map<String, Object> wallbox = Map.of("profile", "controllable", "min", "6 A", "max", "16 A");
        Map<String, Object> holding = Map.of("profile", "controllable", "min", "6 A", "max", "16 A", "belowMinimum",
                "Hold");
        Map<String, Object> stopping = Map.of("profile", "controllable", "min", "500", "max", "3000", "belowMinimum",
                "stop");

        assertThat(((ControllableProfile) consumer("Wallbox_Current", wallbox).profile()).belowMinimum(),
                is(BelowMinimum.STOP));
        assertThat(((ControllableProfile) consumer("Wallbox_Current", holding).profile()).belowMinimum(),
                is(BelowMinimum.HOLD));
        assertThat(((ControllableProfile) consumer("Heater_Power", stopping).profile()).stopsBelowMinimum(), is(true));
        assertThat(ControllableProfile.amperes(6, 16).belowMinimum(), is(BelowMinimum.STOP));
    }

    @Test
    public void anUnknownChoiceBelowTheMinimumIsRefusedWithTheWordsThatMayBeWritten() {
        EnergyMetadataParseException failure = assertThrows(EnergyMetadataParseException.class,
                () -> EnergyMetadataParser.parse("Wallbox_Current", "consumer",
                        Map.of("profile", "controllable", "min", "6 A", "max", "16 A", "belowMinimum", "pause")));

        assertThat(failure.getMessage(), is("belowMinimum must be stop or hold, not 'pause'"));
    }

    @Test
    public void aChoiceBelowTheMinimumOnAnOnOffConsumerIsIgnoredWithAWarning() throws EnergyMetadataParseException {
        EnergyMetadataParser.ParsedDeclaration parsed = EnergyMetadataParser.parse("Boiler_Switch", "consumer",
                Map.of("profile", "simple", "belowMinimum", "hold"));

        assertThat(parsed.warnings(), hasItem(containsString("belowMinimum")));
    }

    @Test
    public void boilerIsDeclaredAsSimple() throws EnergyMetadataParseException {
        EnergyConsumer boiler = consumer("Boiler_Switch", Map.of("profile", "simple", "priority", 2));

        assertThat(boiler.profile(), instanceOf(SimpleProfile.class));
        assertThat(boiler.levelGate().isPresent(), is(true));
    }

    @Test
    public void heatPumpIsDeclaredWithOrderedModes() throws EnergyMetadataParseException {
        EnergyConsumer heatPump = consumer("HeatPump_Mode",
                Map.of("profile", "mode", "modes", "blocked, normal, encouraged, forced", "priority", 1));

        assertThat(heatPump.profile(), instanceOf(ModeControllableProfile.class));
        ModeControllableProfile profile = (ModeControllableProfile) heatPump.profile();
        assertThat(profile.modes(), contains("blocked", "normal", "encouraged", "forced"));
        assertThat(profile.mostRestricted(), is("blocked"));
        assertThat(profile.leastRestricted(), is("forced"));
    }

    private static final Map<String, Object> DISHWASHER_PROGRAMS = Map.of("profile", "batch", "ratedPower", "2000 W",
            "runtime", "2 h", "programs", "eco, intensive", "programItem", "Dishwasher_Program", "eco_ratedPower",
            "900 W", "eco_runtime", "3 h 30 m", "intensive_ratedPower", "2400 W");

    @Test
    public void aNamedProgramSetsItsOwnParametersAndKeepsTheRest() throws EnergyMetadataParseException {
        ParsedDeclaration parsed = EnergyMetadataParser.parse("Dishwasher_Start", "consumer", DISHWASHER_PROGRAMS);

        assertThat(parsed.warnings(), is(empty()));
        assertThat(parsed.programItem(), is("Dishwasher_Program"));
        assertThat(parsed.programs().keySet(), contains("eco", "intensive"));
        BatchProfile declared = (BatchProfile) ((EnergyConsumer) parsed.participant()).profile();
        BatchProfile eco = (BatchProfile) ((EnergyConsumer) parsed.participantFor("ECO")).profile();
        BatchProfile intensive = (BatchProfile) ((EnergyConsumer) parsed.participantFor("intensive")).profile();
        assertThat(declared.ratedPower().doubleValue(), is(2000.0));
        assertThat(eco.ratedPower().doubleValue(), is(900.0));
        assertThat(eco.runtime(), is(Duration.ofMinutes(210)));
        assertThat(intensive.ratedPower().doubleValue(), is(2400.0));
        assertThat(intensive.runtime(), is(Duration.ofHours(2)));
        assertThat(parsed.participantFor("eco").id(), is("Dishwasher_Start"));
    }

    @Test
    public void aProgramNobodyDeclaredAndNoProgramAtAllGiveTheDeclarationAsItStands()
            throws EnergyMetadataParseException {
        ParsedDeclaration parsed = EnergyMetadataParser.parse("Dishwasher_Start", "consumer", DISHWASHER_PROGRAMS);

        assertThat(parsed.participantFor(null), is(parsed.participant()));
        assertThat(parsed.participantFor("delicate"), is(parsed.participant()));
        ParsedDeclaration plain = EnergyMetadataParser.parse("Dishwasher_Start", "consumer",
                Map.of("profile", "batch", "ratedPower", "2000 W", "runtime", "2 h"));
        assertThat(plain.programs().isEmpty(), is(true));
        assertThat(plain.programItem(), is(nullValue()));
        assertThat(plain.participantFor("eco"), is(plain.participant()));
    }

    @Test
    public void aProgramThatCannotBeReadRefusesTheDeclarationAndNamesTheProgram() {
        EnergyMetadataParseException badValue = assertThrows(EnergyMetadataParseException.class,
                () -> EnergyMetadataParser.parse("Dishwasher_Start", "consumer",
                        Map.of("profile", "batch", "ratedPower", "2000 W", "runtime", "2 h", "programs", "eco",
                                "programItem", "P", "eco_runtime", "-1 h")));
        assertThat(badValue.getMessage(), startsWith("program 'eco': "));

        EnergyMetadataParseException badName = assertThrows(EnergyMetadataParseException.class,
                () -> EnergyMetadataParser.parse("Dishwasher_Start", "consumer",
                        Map.of("profile", "batch", "ratedPower", "2000 W", "runtime", "2 h", "programs", "eco mode")));
        assertThat(badName.getMessage(), containsString("'eco mode'"));

        EnergyMetadataParseException changedId = assertThrows(EnergyMetadataParseException.class,
                () -> EnergyMetadataParser.parse("Dishwasher_Start", "consumer",
                        Map.of("profile", "batch", "ratedPower", "2000 W", "runtime", "2 h", "programs", "eco",
                                "programItem", "P", "eco_id", "other")));
        assertThat(changedId.getMessage(), containsString("cannot change the id"));
    }

    @Test
    public void programsAndTheirItemAreReportedWhenOneIsMissingAndAStrayKeyIsUnknown()
            throws EnergyMetadataParseException {
        assertThat(EnergyMetadataParser
                .parse("Dishwasher_Start", "consumer",
                        Map.of("profile", "batch", "ratedPower", "2000 W", "runtime", "2 h", "programs", "eco"))
                .warnings(), contains("'programs' does nothing without a 'programItem'"));
        assertThat(EnergyMetadataParser
                .parse("Dishwasher_Start", "consumer",
                        Map.of("profile", "batch", "ratedPower", "2000 W", "runtime", "2 h", "programItem", "P"))
                .warnings(), contains("'programItem' does nothing without 'programs'"));
        assertThat(
                EnergyMetadataParser.parse("Dishwasher_Start", "consumer",
                        Map.of("profile", "batch", "ratedPower", "2000 W", "runtime", "2 h", "programs", "eco",
                                "programItem", "P", "delicate_ratedPower", "500 W"))
                        .warnings(),
                contains("unknown key 'delicate_ratedPower' is ignored"));
        assertThat(
                EnergyMetadataParser.parse("Dishwasher_Start", "consumer",
                        Map.of("profile", "batch", "ratedPower", "2000 W", "runtime", "2 h", "programs", "eco",
                                "programItem", "P", "eco_color", "blue"))
                        .warnings(),
                contains("program 'eco': unknown key 'color' is ignored"));
    }

    @Test
    public void dishwasherIsDeclaredAsBatchWithItsLoadCurveAndDeadline() throws EnergyMetadataParseException {
        EnergyConsumer dishwasher = consumer("Dishwasher_Start", Map.of("profile", "batch", "ratedPower", "2000 W",
                "runtime", "2 h 30 m", "shape", "0.2, 1.0, 0.4, 0.1", "demand", "1.4 kWh", "deadline", "07:00"));

        assertThat(dishwasher.profile(), instanceOf(BatchProfile.class));
        BatchProfile profile = (BatchProfile) dishwasher.profile();
        assertThat(profile.ratedPower().doubleValue(), is(2000.0));
        assertThat(profile.runtime(), is(Duration.ofMinutes(150)));
        assertThat(profile.loadCurve(), is(notNullValue()));
        assertThat(profile.meanFraction(), is(closeTo(0.425, 1e-9)));
        assertThat(Objects.requireNonNull(profile.loadCurve()).size(), is(4));

        Demand demand = Objects.requireNonNull(dishwasher.demand());
        assertThat(demand.kilowattHours(), is(closeTo(1.4, 1e-9)));
        assertThat(demand.deadline(), is(Deadline.daily(LocalTime.of(7, 0))));
        assertThat(demand.consecutive(), is(false));
    }

    @Test
    public void demandCanRequireConsecutiveHours() throws EnergyMetadataParseException {
        EnergyConsumer boiler = consumer("Boiler_Switch",
                Map.of("profile", "simple", "demand", "4 kWh", "deadline", "07:00", "consecutive", true));

        Demand demand = Objects.requireNonNull(boiler.demand());
        assertThat(demand.consecutive(), is(true));
    }

    @Test
    public void pvAndGridAreDeclaredAsProviders() throws EnergyMetadataParseException {
        EnergyProvider grid = provider("Grid_Power", Map.of("role", "grid"));
        EnergyProvider pv = provider("Solar_Power", Map.of("role", "solar"));

        assertThat(grid.role(), is(ProviderRole.GRID));
        assertThat(grid.isControllable(), is(false));
        assertThat(pv.role(), is(ProviderRole.PV));
    }

    @Test
    public void batteryIsDeclaredAsAControllableProvider() throws EnergyMetadataParseException {
        EnergyProvider battery = provider("Battery_Power", Map.of("role", "battery", "control", "Battery_Setpoint",
                "min", "-3000", "max", "3 kW", "soc", "Battery_Soc"));

        assertThat(battery.role(), is(ProviderRole.BATTERY));
        assertThat(battery.isControllable(), is(true));
        assertThat(battery.controlItemName(), is("Battery_Setpoint"));
        assertThat(battery.hasStateOfCharge(), is(true));
        assertThat(Objects.requireNonNull(battery.minPower()).doubleValue(), is(-3000.0));
        assertThat(Objects.requireNonNull(battery.maxPower()).doubleValue(), is(3000.0));
        assertThat(Objects.requireNonNull(battery.maxPower()).getUnit(), is(Units.WATT));
    }

    @Test
    public void simpleConsumerCarriesTheFullProtectionSet() throws EnergyMetadataParseException {
        EnergyConsumer fridge = consumer("Fridge_Switch", Map.of("profile", "simple", "onThreshold", "150 W", "minOn",
                "10 m", "maxOn", "2 h", "minOff", "15 m", "maxOff", "45 m"));

        SimpleProfile profile = (SimpleProfile) fridge.profile();
        assertThat(Objects.requireNonNull(profile.onThreshold()).doubleValue(), is(150.0));
        assertThat(profile.minOn(), is(Duration.ofMinutes(10)));
        assertThat(profile.maxOn(), is(Duration.ofHours(2)));
        assertThat(profile.minOff(), is(Duration.ofMinutes(15)));
        assertThat(profile.maxOff(), is(Duration.ofMinutes(45)));
    }

    @Test
    public void poolPumpDeclaresTheLevelItRunsFrom() throws EnergyMetadataParseException {
        EnergyConsumer poolPump = consumer("Pool_Pump", Map.of("profile", "simple", "level", "encouraged"));

        LevelGate gate = poolPump.levelGate().orElseThrow();
        assertThat(gate.permits(EnergyLevel.ENCOURAGED), is(true));
        assertThat(gate.permits(EnergyLevel.NORMAL), is(false));
    }

    @Test
    public void manualOnlyDeviceDeclaresItselfHandsOff() throws EnergyMetadataParseException {
        EnergyConsumer manual = consumer("Sauna_Switch", Map.of("profile", "simple", "handsOff", true));

        assertThat(manual.handsOff(), is(true));
        assertThat("hands-off is not a level, so the gate is untouched",
                manual.levelGate().orElseThrow().minimumLevel(), is(EnergyLevel.BLOCKED));
    }

    @Test
    public void handsOffIsDeclarableOnEveryProfileClass() throws EnergyMetadataParseException {
        assertThat(
                consumer("Wallbox_Current",
                        Map.of("profile", "controllable", "min", "6 A", "max", "32 A", "handsOff", true)).handsOff(),
                is(true));
        assertThat(
                consumer("HeatPump_Mode", Map.of("profile", "mode", "modes", "off,on", "handsOff", "true")).handsOff(),
                is(true));
        assertThat(consumer("Dishwasher_Start",
                Map.of("profile", "batch", "ratedPower", "2000 W", "runtime", "2 h", "handsOff", true)).handsOff(),
                is(true));
        assertThat("an undeclared flag leaves the device steerable",
                consumer("Boiler_Switch", Map.of("profile", "simple")).handsOff(), is(false));
    }

    @Test
    public void aHandsOffDeclarationKeepsItsMeasurement() throws EnergyMetadataParseException {
        EnergyConsumer sauna = consumer("Sauna_Switch",
                Map.of("profile", "simple", "handsOff", true, "measure", "Sauna_Power", "onThreshold", "3000 W"));

        assertThat(sauna.handsOff(), is(true));
        assertThat(sauna.isMetered(), is(true));
        assertThat(sauna.measureItemName(), is("Sauna_Power"));
    }

    @Test
    public void readinessInterlockAndMeasurementAreDeclared() throws EnergyMetadataParseException {
        EnergyConsumer poolPump = consumer("Pool_Pump",
                Map.of("profile", "simple", "ready", "Pool_Pump_Ready", "measure", "Pool_Pump_Power"));

        assertThat(poolPump.hasReadinessInterlock(), is(true));
        assertThat(poolPump.readyItemName(), is("Pool_Pump_Ready"));
        assertThat(poolPump.isMetered(), is(true));
        assertThat(poolPump.measureItemName(), is("Pool_Pump_Power"));
    }

    @Test
    public void aLevelGateAlwaysNamesOneOfTheFourLevels() throws EnergyMetadataParseException {
        assertThrows(EnergyMetadataParseException.class,
                () -> parse("Pool_Pump", "consumer", Map.of("profile", "simple", "level", "sometimes")));
        assertThat(consumer("Sauna_Switch", Map.of("profile", "simple")).levelGate().orElseThrow().minimumLevel(),
                is(EnergyLevel.BLOCKED));
    }

    @Test
    public void aLevelIsNamedInAnyCase() throws EnergyMetadataParseException {
        assertThat(
                consumer("A", Map.of("profile", "simple", "level", "Blocked")).levelGate().orElseThrow().minimumLevel(),
                is(EnergyLevel.BLOCKED));
        assertThat(consumer("C", Map.of("profile", "simple", "level", "overcapacity")).levelGate().orElseThrow()
                .minimumLevel(), is(EnergyLevel.OVERCAPACITY));
        assertThrows(EnergyMetadataParseException.class,
                () -> parse("Pool_Pump", "consumer", Map.of("profile", "simple", "level", "2")));
    }

    @Test
    public void anUndeclaredPriorityFallsBackToTheDocumentedDefault() throws EnergyMetadataParseException {
        assertThat(consumer("Pool_Pump", Map.of("profile", "simple")).priority(),
                is(EnergyParticipant.DEFAULT_PRIORITY));
    }

    @Test
    public void aProviderCarriesAPriorityOnTheConsumerScale() throws EnergyMetadataParseException {
        assertThat(provider("Battery_Power", Map.of("role", "battery")).priority(),
                is(EnergyParticipant.DEFAULT_PRIORITY));
        assertThat(provider("Battery_Power", Map.of("role", "battery", "priority", 40)).priority(), is(40));
    }

    /** An absent class is a configuration error, like an unreadable one. */
    @Test
    public void anUndeclaredProfileIsRefusedRatherThanDefaultedToSimple() throws EnergyMetadataParseException {
        EnergyMetadataParseException failure = assertThrows(EnergyMetadataParseException.class,
                () -> EnergyMetadataParser.parse("Pool_Pump", "consumer", Map.of()));

        assertThat(failure.getMessage(), containsString("profile"));
        assertThat("the refusal says what may be written instead", failure.getMessage(),
                containsString("controllable"));
    }

    @Test
    public void anUnreadableProfileIsRejectedRatherThanDefaulted() throws EnergyMetadataParseException {
        EnergyMetadataParseException failure = assertThrows(EnergyMetadataParseException.class,
                () -> EnergyMetadataParser.parse("Pool_Pump", "consumer", Map.of("profile", "wobbly")));

        assertThat(failure.getMessage(), containsString("wobbly"));
    }

    @Test
    public void theParticipantIdDefaultsToTheItemNameAndCanBeOverridden() throws EnergyMetadataParseException {
        assertThat(consumer("Pool_Pump", Map.of("profile", "simple")).id(), is("Pool_Pump"));
        assertThat(consumer("Pool_Pump", Map.of("profile", "simple", "id", "pool")).id(), is("pool"));
        assertThat(consumer("Pool_Pump", Map.of("profile", "simple", "id", "pool")).itemName(), is("Pool_Pump"));
    }

    @Test
    public void keysThatDoNotApplyAreReportedButDoNotDropTheDeclaration() throws EnergyMetadataParseException {
        ParsedDeclaration parsed = EnergyMetadataParser.parse("Pool_Pump", "consumer",
                Map.of("profile", "simple", "modes", "a,b", "typo", "1"));

        assertThat(parsed.participant(), instanceOf(EnergyConsumer.class));
        assertThat(parsed.warnings(), hasSize(2));
        assertThat(parsed.warnings(), hasItem(containsString("modes")));
        assertThat(parsed.warnings(), hasItem(containsString("typo")));
    }

    @Test
    public void aLevelOnANonSimpleConsumerIsReported() throws EnergyMetadataParseException {
        ParsedDeclaration parsed = EnergyMetadataParser.parse("Wallbox_Current", "consumer",
                Map.of("profile", "controllable", "min", "6 A", "max", "32 A", "level", "encouraged"));

        assertThat(parsed.warnings(), hasItem(containsString("level")));
        assertThat(((EnergyConsumer) parsed.participant()).levelGate().isEmpty(), is(true));
    }

    @Test
    public void aClampWithoutASetpointItemIsReported() throws EnergyMetadataParseException {
        ParsedDeclaration parsed = EnergyMetadataParser.parse("Battery_Power", "provider",
                Map.of("role", "battery", "min", "-3000", "max", "3000"));

        assertThat(parsed.warnings(), hasItem(containsString("control")));
    }

    @Test
    public void acknowledgementTermsAreDeclarable() throws EnergyMetadataParseException {
        EnergyConsumer wallbox = consumer("Wallbox_Current", Map.of("profile", "controllable", "min", "6 A", "max",
                "32 A", "ackWindow", "3 min", "ackTolerance", "0.01 A"));

        assertThat(wallbox.ackWindow(), is(Duration.ofMinutes(3)));
        assertThat(wallbox.ackTolerance(), is(new QuantityType<>("0.01 A")));

        EnergyProvider battery = provider("Battery_Power", Map.of("role", "battery", "control", "Battery_Setpoint",
                "min", "-3000", "max", "3000", "ackWindow", "PT10S"));

        assertThat(battery.ackWindow(), is(Duration.ofSeconds(10)));
        assertThat("declaring one does not imply the other", battery.ackTolerance(), is(nullValue()));

        EnergyConsumer plain = consumer("Boiler_Switch", Map.of("profile", "simple", "onThreshold", "2000"));
        assertThat(plain.ackWindow(), is(nullValue()));
        assertThat(plain.ackTolerance(), is(nullValue()));
    }

    @Test
    public void aMaximumReadingAgeIsDeclarable() throws EnergyMetadataParseException {
        assertThat(provider("Grid_Power", Map.of("role", "grid", "maxAge", "30 s")).maxReadingAge(),
                is(Duration.ofSeconds(30)));
        assertThat(consumer("Boiler_Switch", Map.of("profile", "simple", "onThreshold", "2000", "maxAge", "PT2M"))
                .maxReadingAge(), is(Duration.ofMinutes(2)));
        assertThat(provider("Grid_Power", Map.of("role", "grid")).maxReadingAge(), is(nullValue()));
    }

    @Test
    public void cumulativeEnergyMetersAreDeclarable() throws EnergyMetadataParseException {
        EnergyProvider grid = provider("Grid_Power",
                Map.of("role", "grid", "meter", "Grid_Import_Total", "returnMeter", "Grid_Export_Total"));
        assertThat(grid.meterItemName(), is("Grid_Import_Total"));
        assertThat(grid.returnMeterItemName(), is("Grid_Export_Total"));
        assertThat(provider("Pv_Power", Map.of("role", "pv", "meter", "Pv_Total")).meterItemName(), is("Pv_Total"));
        assertThat(consumer("Dish_Switch", Map.of("profile", "simple", "onThreshold", "100", "meter", "Dish_Total"))
                .meterItemName(), is("Dish_Total"));
        assertThat(provider("Grid_Power", Map.of("role", "grid")).meterItemName(), is(nullValue()));
        assertThat(EnergyMetadataParser.parse("Grid_Power", "provider", Map.of("role", "grid", "meter", "Total"))
                .warnings(), is(empty()));
    }

    @Test
    public void aGeneratorIsDeclaredAsAProviderAndHasNoReturnMeter() throws EnergyMetadataParseException {
        EnergyMetadataParser.ParsedDeclaration parsed = EnergyMetadataParser.parse("Genset_Power", "provider",
                Map.of("role", "generator", "meter", "Genset_Total", "returnMeter", "Genset_Back"));

        EnergyProvider generator = (EnergyProvider) parsed.participant();
        assertThat(generator.role(), is(ProviderRole.GENERATOR));
        assertThat(generator.meterItemName(), is("Genset_Total"));
        assertThat(generator.returnMeterItemName(), is(nullValue()));
        assertThat(parsed.warnings(), contains("'returnMeter' does nothing for a generator provider and is ignored"));
    }

    @Test
    public void aPvProviderHasNoReturnMeter() throws EnergyMetadataParseException {
        EnergyMetadataParser.ParsedDeclaration parsed = EnergyMetadataParser.parse("Pv_Power", "provider",
                Map.of("role", "pv", "meter", "Pv_Total", "returnMeter", "Pv_Back"));

        assertThat(((EnergyProvider) parsed.participant()).returnMeterItemName(), is(nullValue()));
        assertThat(parsed.warnings(), contains("'returnMeter' does nothing for a pv provider and is ignored"));
    }

    @Test
    public void aReturnMeterOnAConsumerIsAnUnknownKey() throws EnergyMetadataParseException {
        EnergyMetadataParser.ParsedDeclaration parsed = EnergyMetadataParser.parse("Dish_Switch", "consumer",
                Map.of("profile", "simple", "onThreshold", "100", "returnMeter", "Dish_Total"));

        assertThat(parsed.warnings(), contains("unknown key 'returnMeter' is ignored"));
    }

    /** Surfaces as a parse failure, as the parser turns every model complaint into one. */
    @Test
    public void aZeroWindowOrAgeIsRefusedRatherThanReadAsAbsent() {
        assertThrows(EnergyMetadataParseException.class, () -> consumer("Boiler_Switch",
                Map.of("profile", "simple", "onThreshold", "2000", "ackWindow", "0 s")));
        assertThrows(EnergyMetadataParseException.class,
                () -> provider("Grid_Power", Map.of("role", "grid", "maxAge", "PT0S")));
    }

    @Test
    public void aProviderThatCountsTheOtherWayRoundDeclaresTheInvertFlag() throws EnergyMetadataParseException {
        assertThat(provider("Battery_Power", Map.of("role", "battery", "invert", true)).invert(), is(true));
        assertThat(provider("Battery_Power", Map.of("role", "battery", "invert", "true")).invert(), is(true));
        assertThat(provider("Battery_Power", Map.of("role", "battery")).invert(), is(false));
    }

    @Test
    public void aConsumerDeclaresThePhasesItDrawsOn() throws EnergyMetadataParseException {
        assertThat(
                consumer("Wallbox_Current",
                        Map.of("profile", "controllable", "min", "6 A", "max", "32 A", "phases", "1,2,3")).phases(),
                is(Set.of(1, 2, 3)));
        assertThat(consumer("Boiler_Switch", Map.of("profile", "simple", "phases", " 1 ")).phases(), is(Set.of(1)));
        assertThat("declaring none is not declaring all three",
                consumer("Boiler_Switch", Map.of("profile", "simple")).declaresPhases(), is(false));
        assertThrows(EnergyMetadataParseException.class,
                () -> parse("Boiler_Switch", "consumer", Map.of("profile", "simple", "phases", "1,4")));
        assertThrows(EnergyMetadataParseException.class,
                () -> parse("Boiler_Switch", "consumer", Map.of("profile", "simple", "phases", "left")));
    }

    @Test
    public void aMalformedPhaseDeclarationIsRefusedWholeAndLeavesTheOthersAlone() throws EnergyMetadataParseException {
        EnergyMetadataParseException failure = assertThrows(EnergyMetadataParseException.class,
                () -> parse("Boiler_Switch", "consumer", Map.of("profile", "simple", "phases", "left")));
        assertThat(failure.getMessage(), containsString("left"));

        assertThat("a different Item's declaration is read on its own terms",
                consumer("Wallbox_Current",
                        Map.of("profile", "controllable", "min", "6 A", "max", "32 A", "phases", "1,2,3")).phases(),
                is(Set.of(1, 2, 3)));
    }

    @Test
    public void aProviderDeclaresAReadingPerPhase() throws EnergyMetadataParseException {
        EnergyProvider grid = provider("Grid_Power",
                Map.of("role", "grid", "phase1", "Grid_L1", "phase2", "Grid_L2", "phase3", "Grid_L3"));

        assertThat(grid.hasPerPhaseReadings(), is(true));
        assertThat(grid.phaseItemName(1).orElseThrow(), is("Grid_L1"));
        assertThat(grid.phaseItemName(3).orElseThrow(), is("Grid_L3"));
        assertThat(provider("Solar_Power", Map.of("role", "pv")).hasPerPhaseReadings(), is(false));
    }

    @Test
    public void aSimpleConsumerMayDeclareItsRatedPowerSeparatelyFromItsThreshold() throws EnergyMetadataParseException {
        EnergyConsumer declared = consumer("Boiler_Switch",
                Map.of("profile", "simple", "onThreshold", "1500 W", "ratedPower", "2200 W"));
        SimpleProfile profile = (SimpleProfile) declared.profile();

        assertThat(Objects.requireNonNull(profile.onThreshold()).doubleValue(), is(1500.0));
        assertThat(Objects.requireNonNull(profile.ratedPower()).doubleValue(), is(2200.0));
        assertThat(declared.ratingIsInferred(), is(false));
        assertThat(declared.powerFigure().orElseThrow().doubleValue(), is(2200.0));

        EnergyConsumer inferred = consumer("Boiler_Switch", Map.of("profile", "simple", "onThreshold", 1500));
        assertThat("an existing declaration is not invalidated by the new key", inferred.ratingIsInferred(), is(true));
        assertThat(inferred.powerFigure().orElseThrow().doubleValue(), is(1500.0));
    }

    @Test
    public void aModeConsumerMayDeclareWhatItsModesDraw() throws EnergyMetadataParseException {
        ModeControllableProfile plain = (ModeControllableProfile) consumer("HeatPump_Mode",
                Map.of("profile", "mode", "modes", "blocked,normal,encouraged,forced")).profile();
        assertThat(plain.declaresModeDraws(), is(false));

        ModeControllableProfile declared = (ModeControllableProfile) consumer("HeatPump_Mode", Map.of("profile", "mode",
                "modes", "blocked,normal,encouraged,forced", "modeDraws", "normal=800, forced=2.4 kW")).profile();
        assertThat(declared.drawOf("normal").orElseThrow().doubleValue(), is(800.0));
        assertThat(declared.drawOf("forced").orElseThrow().doubleValue(), is(2400.0));
        assertThat(declared.drawOf("blocked").isEmpty(), is(true));

        assertThrows(EnergyMetadataParseException.class, () -> parse("HeatPump_Mode", "consumer",
                Map.of("profile", "mode", "modes", "off,on", "modeDraws", "turbo=2400")));
        assertThrows(EnergyMetadataParseException.class, () -> parse("HeatPump_Mode", "consumer",
                Map.of("profile", "mode", "modes", "off,on", "modeDraws", "on")));
    }

    @Test
    public void aParticipantMayNameTheAdapterItIsWrittenThrough() throws EnergyMetadataParseException {
        assertThat(
                consumer("Wallbox_Current",
                        Map.of("profile", "controllable", "min", "6 A", "max", "32 A", "sink", "ocpp")).sinkId(),
                is("ocpp"));
        assertThat(provider("Battery_Power",
                Map.of("role", "battery", "control", "Battery_Setpoint", "min", -3000, "max", 3000, "sink", "modbus"))
                .sinkId(), is("modbus"));
        assertThat("nothing named means the site-wide sink",
                consumer("Boiler_Switch", Map.of("profile", "simple")).sinkId(), is(nullValue()));
    }

    @Test
    public void aControllableProviderWithoutAClampIsRejected() throws EnergyMetadataParseException {
        assertThrows(EnergyMetadataParseException.class,
                () -> parse("Battery_Power", "provider", Map.of("role", "battery", "control", "Battery_Setpoint")));
        assertThrows(EnergyMetadataParseException.class, () -> parse("Battery_Power", "provider",
                Map.of("role", "battery", "control", "Battery_Setpoint", "min", -3000)));
        assertThat("an uncontrollable provider needs none", provider("Grid_Power", Map.of("role", "grid")).minPower(),
                is(nullValue()));
    }

    @Test
    public void aProviderClampMayBeDeclaredInAmps() throws EnergyMetadataParseException {
        EnergyProvider battery = provider("Battery_Power",
                Map.of("role", "battery", "control", "Battery_Setpoint", "min", "-16 A", "max", "16 A"));

        assertThat(battery.isCurrentClamped(), is(true));
        assertThat(Objects.requireNonNull(battery.maxPower()).getUnit(), is(Units.AMPERE));
        assertThrows(EnergyMetadataParseException.class, () -> parse("Battery_Power", "provider",
                Map.of("role", "battery", "control", "Battery_Setpoint", "min", "-16 A", "max", "3 kW")));
    }

    @Test
    public void anUnknownDeclarationValueIsRejected() throws EnergyMetadataParseException {
        assertThrows(EnergyMetadataParseException.class, () -> parse("Some_Item", "manager", Map.of()));
        assertThrows(EnergyMetadataParseException.class, () -> parse("Some_Item", "", Map.of()));
    }

    @Test
    public void aProviderWithoutAReadableRoleIsRejected() throws EnergyMetadataParseException {
        assertThrows(EnergyMetadataParseException.class, () -> parse("Grid_Power", "provider", Map.of()));
        assertThrows(EnergyMetadataParseException.class,
                () -> parse("Grid_Power", "provider", Map.of("role", "windmill")));
    }

    @Test
    public void aControllableConsumerWithoutBoundsIsRejected() throws EnergyMetadataParseException {
        assertThrows(EnergyMetadataParseException.class,
                () -> parse("Wallbox_Current", "consumer", Map.of("profile", "controllable", "min", "6 A")));
    }

    @Test
    public void boundsOfDifferentDimensionsAreRejected() throws EnergyMetadataParseException {
        assertThrows(EnergyMetadataParseException.class, () -> parse("Wallbox_Current", "consumer",
                Map.of("profile", "controllable", "min", "6 A", "max", "7000 W")));
    }

    @Test
    public void aModeConsumerWithoutModesIsRejected() throws EnergyMetadataParseException {
        assertThrows(EnergyMetadataParseException.class,
                () -> parse("HeatPump_Mode", "consumer", Map.of("profile", "mode")));
        assertThrows(EnergyMetadataParseException.class,
                () -> parse("HeatPump_Mode", "consumer", Map.of("profile", "mode", "modes", "onlyone")));
    }

    @Test
    public void aBatchConsumerWithoutItsProgramIsRejected() throws EnergyMetadataParseException {
        assertThrows(EnergyMetadataParseException.class,
                () -> parse("Dishwasher_Start", "consumer", Map.of("profile", "batch", "ratedPower", "2000 W")));
    }

    @Test
    public void aHalfDeclaredDemandIsRejected() throws EnergyMetadataParseException {
        assertThrows(EnergyMetadataParseException.class,
                () -> parse("Boiler_Switch", "consumer", Map.of("profile", "simple", "demand", "4 kWh")));
        assertThrows(EnergyMetadataParseException.class,
                () -> parse("Boiler_Switch", "consumer", Map.of("profile", "simple", "deadline", "07:00")));
        assertThrows(EnergyMetadataParseException.class, () -> parse("Boiler_Switch", "consumer",
                Map.of("profile", "simple", "demand", "4 kWh", "deadline", "24:00")));
    }

    @Test
    public void unreadableNumbersDurationsAndQuantitiesAreRejected() throws EnergyMetadataParseException {
        assertThrows(EnergyMetadataParseException.class,
                () -> parse("Pool_Pump", "consumer", Map.of("profile", "simple", "priority", "soon")));
        assertThrows(EnergyMetadataParseException.class,
                () -> parse("Pool_Pump", "consumer", Map.of("profile", "simple", "minOn", "45")));
        assertThrows(EnergyMetadataParseException.class,
                () -> parse("Pool_Pump", "consumer", Map.of("profile", "simple", "onThreshold", "quite a lot")));
        assertThrows(EnergyMetadataParseException.class,
                () -> parse("Pool_Pump", "consumer", Map.of("profile", "simple", "onThreshold", "20 kWh")));
    }

    @Test
    public void inconsistentProtectionTimesAreRejected() throws EnergyMetadataParseException {
        assertThrows(EnergyMetadataParseException.class,
                () -> parse("Fridge_Switch", "consumer", Map.of("profile", "simple", "minOn", "2 h", "maxOn", "10 m")));
    }

    @Test
    public void aCommaInAQuantityIsRefusedInsteadOfBeingReadAsGrouping() throws EnergyMetadataParseException {
        for (String text : new String[] { "2,4 kW", "1,000 W", "2,4", "6,5 A" }) {
            EnergyMetadataParseException e = assertThrows(EnergyMetadataParseException.class,
                    () -> parse("Heater_Power", "consumer",
                            Map.of("profile", "controllable", "min", text, "max", "3000")));
            assertThat(text, e.getMessage(), containsString("dot"));
        }
        EnergyConsumer ok = consumer("Heater_Power", Map.of("profile", "controllable", "min", "2.4 kW", "max", "3 kW"));
        assertThat(((ControllableProfile) ok.profile()).min().doubleValue(), is(2400.0));
    }

    @Test
    public void nonFiniteAndHexNumbersAreRefused() {
        for (String text : new String[] { "NaN", "Infinity", "-Infinity", "0x1p3", "1e999", "5d" }) {
            assertThrows(EnergyMetadataParseException.class,
                    () -> parse("Heater_Power", "consumer", Map.of("profile", "simple", "priority", text)), text);
        }
        assertThrows(EnergyMetadataParseException.class,
                () -> parse("Heater_Power", "consumer", Map.of("profile", "simple", "priority", Double.NaN)));
        assertThrows(EnergyMetadataParseException.class,
                () -> parse("Heater_Power", "consumer", Map.of("profile", "simple", "priority", "99999999999")));
    }

    @Test
    public void aFlagThatIsNeitherTrueNorFalseIsAParseError() throws EnergyMetadataParseException {
        assertThat(consumer("Boiler", Map.of("profile", "simple", "handsOff", "TRUE")).handsOff(), is(true));
        assertThat(consumer("Boiler", Map.of("profile", "simple", "handsOff", false)).handsOff(), is(false));
        EnergyMetadataParseException e = assertThrows(EnergyMetadataParseException.class,
                () -> consumer("Boiler", Map.of("profile", "simple", "handsOff", "yes")));
        assertThat(e.getMessage(), allOf(containsString("handsOff"), containsString("true or false")));
        assertThrows(EnergyMetadataParseException.class,
                () -> provider("Grid", Map.of("role", "grid", "invert", "ture")));
    }

    @Test
    public void aLevelOnANonSimpleConsumerIsWarnedAboutOnce() throws EnergyMetadataParseException {
        ParsedDeclaration parsed = EnergyMetadataParser.parse("Wallbox", "consumer",
                Map.of("profile", "controllable", "min", "6 A", "max", "16 A", "level", "normal"));

        assertThat(parsed.warnings(), hasSize(1));
        assertThat(parsed.warnings().getFirst(), containsString("only applies to simple consumers"));
    }

    @Test
    public void aChargeModeAndItsItemAreDeclaredOnAControllableConsumer() throws EnergyMetadataParseException {
        EnergyConsumer car = consumer("Car_Current", Map.of("profile", "controllable", "min", "6 A", "max", "16 A",
                "chargeMode", "MinSurplus", "modeItem", "Car_Mode"));

        assertThat(car.chargeMode(), is(ChargeMode.MINSURPLUS));
        assertThat(car.modeItemName(), is("Car_Mode"));
        assertThat(consumer("Car_Current", Map.of("profile", "controllable", "min", "6 A", "max", "16 A")).chargeMode(),
                is(ChargeMode.AUTO));
    }

    @Test
    public void anUnknownChargeModeIsRefusedWithTheWordsThatMayBeWritten() {
        EnergyMetadataParseException e = assertThrows(EnergyMetadataParseException.class, () -> consumer("Car_Current",
                Map.of("profile", "controllable", "min", "6 A", "max", "16 A", "chargeMode", "turbo")));

        assertThat(e.getMessage(),
                allOf(containsString("auto"), containsString("minsurplus"), containsString("turbo")));
    }

    @Test
    public void aChargeModeThatDoesNotFitTheProfileIsReadAsAutoAndWarnedAbout() throws EnergyMetadataParseException {
        ParsedDeclaration batch = EnergyMetadataParser.parse("Dishwasher", "consumer", Map.of("profile", "batch",
                "ratedPower", "2000", "runtime", "2 h", "chargeMode", "fast", "modeItem", "Mode"));
        ParsedDeclaration relay = EnergyMetadataParser.parse("Boiler", "consumer",
                Map.of("profile", "simple", "chargeMode", "minsurplus"));

        assertThat(((EnergyConsumer) batch.participant()).chargeMode(), is(ChargeMode.AUTO));
        assertThat(((EnergyConsumer) batch.participant()).modeItemName(), is(nullValue()));
        assertThat(batch.warnings(), hasSize(2));
        assertThat(((EnergyConsumer) relay.participant()).chargeMode(), is(ChargeMode.AUTO));
        assertThat(relay.warnings(), hasSize(1));
        assertThat(consumer("Boiler", Map.of("profile", "simple", "chargeMode", "off")).chargeMode(),
                is(ChargeMode.OFF));
    }

    @Test
    public void programNamesThatDifferOnlyInCaseAreRefused() {
        EnergyMetadataParseException failure = assertThrows(EnergyMetadataParseException.class,
                () -> EnergyMetadataParser.parse("Dishwasher_Start", "consumer", Map.of("profile", "batch",
                        "ratedPower", "2000 W", "runtime", "2 h", "programs", "Eco,eco", "programItem", "P")));

        assertThat(failure.getMessage(), containsString("named twice"));
    }

    @Test
    public void aBoundThatIsNeitherAPowerNorACurrentSaysWhatItMayBe() {
        EnergyMetadataParseException failure = assertThrows(EnergyMetadataParseException.class,
                () -> EnergyMetadataParser.parse("Wallbox_Current", "consumer",
                        Map.of("profile", "controllable", "min", "6 V", "max", "16 A")));

        assertThat(failure.getMessage(), is("min must be a power or a current, not '6 V'"));
    }

    @Test
    public void theKeysOfAProgramAreFoundWhateverTheCaseOfItsName() throws EnergyMetadataParseException {
        ParsedDeclaration parsed = EnergyMetadataParser.parse("Dishwasher_Start", "consumer",
                Map.of("profile", "batch", "ratedPower", "2000 W", "runtime", "2 h", "programs", "Eco", "programItem",
                        "Dishwasher_Program", "eco_ratedPower", "900 W"));

        assertThat(parsed.warnings(), is(empty()));
        assertThat(((BatchProfile) ((EnergyConsumer) parsed.participantFor("eco")).profile()).ratedPower(),
                is(new QuantityType<>(900, Units.WATT)));
    }

    @Test
    public void aProgramNameWithNothingAfterItIsAnUnknownKey() throws EnergyMetadataParseException {
        ParsedDeclaration parsed = EnergyMetadataParser.parse("Dishwasher_Start", "consumer",
                Map.of("profile", "batch", "ratedPower", "2000 W", "runtime", "2 h", "programs", "eco", "programItem",
                        "Dishwasher_Program", "eco_", "900 W"));

        assertThat(parsed.warnings(), contains(containsString("'eco_'")));
    }

    @Test
    public void thePriorityTakesTheWholeIntegerRange() throws EnergyMetadataParseException {
        EnergyConsumer lowest = consumer("Boiler_Switch", Map.of("profile", "simple", "priority", Integer.MIN_VALUE));

        assertThat(lowest.priority(), is(Integer.MIN_VALUE));
        assertThrows(EnergyMetadataParseException.class,
                () -> consumer("Boiler_Switch", Map.of("profile", "simple", "priority", Integer.MIN_VALUE - 1L)));
        assertThrows(EnergyMetadataParseException.class,
                () -> consumer("Boiler_Switch", Map.of("profile", "simple", "priority", Integer.MAX_VALUE + 1L)));
    }

    @Test
    public void aPlainNumberMayEndInADotStartWithOneOrCarryAnExponent() throws EnergyMetadataParseException {
        for (Map.Entry<String, Double> written : Map.of("2000.", 2000.0, ".5", 0.5, "2.5e3", 2500.0, "+40", 40.0)
                .entrySet()) {
            EnergyConsumer dishwasher = consumer("Dishwasher_Start",
                    Map.of("profile", "batch", "ratedPower", written.getKey(), "runtime", "2 h"));

            assertThat(((BatchProfile) dishwasher.profile()).ratedPower().doubleValue(), is(written.getValue()));
        }
        assertThrows(EnergyMetadataParseException.class, () -> consumer("Dishwasher_Start",
                Map.of("profile", "batch", "ratedPower", "9".repeat(4000) + " parsecs", "runtime", "2 h")));
    }
}
