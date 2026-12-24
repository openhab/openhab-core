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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.common.registry.Provider;
import org.openhab.core.common.registry.ProviderChangeListener;
import org.openhab.core.config.core.status.ConfigStatusMessage;
import org.openhab.core.energy.BatchProfile;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.internal.ParticipantDeclarationStatus;
import org.openhab.core.energy.spi.DeclarationOrigin;
import org.openhab.core.energy.spi.EnergyDeclarations;
import org.openhab.core.energy.spi.ParticipantDeclaration;
import org.openhab.core.energy.spi.ProgramSelector;
import org.openhab.core.items.Metadata;
import org.openhab.core.items.MetadataKey;
import org.openhab.core.items.MetadataRegistry;

/**
 * Tests that item metadata is a live declaration mechanism and that one bad declaration costs only itself.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
public class MetadataParticipantSourceTest {

    private @Mock @NonNullByDefault({}) MetadataRegistry metadataRegistryMock;
    private final Map<String, String> programs = new HashMap<>();
    private final List<ProgramSelector.ProgramListener> programListeners = new ArrayList<>();
    private final ProgramSelector programSelector = new ProgramSelector() {
        @Override
        public @Nullable String selectedProgram(String itemName) {
            return programs.get(itemName);
        }

        @Override
        public void addProgramListener(ProgramListener listener) {
            programListeners.add(listener);
        }

        @Override
        public void removeProgramListener(ProgramListener listener) {
            programListeners.remove(listener);
        }
    };

    private final ParticipantDeclarationStatus configStatus = new ParticipantDeclarationStatus();
    private final List<ParticipantDeclaration> added = new ArrayList<>();
    private final List<ParticipantDeclaration> removed = new ArrayList<>();
    private final List<ParticipantDeclaration> updated = new ArrayList<>();

    private static final Map<String, Object> WALLBOX = Map.of("profile", "controllable", "min", "6 A", "max", "32 A",
            "priority", 1);

    private static Metadata energy(String itemName, String value, Map<String, Object> configuration) {
        return new Metadata(new MetadataKey(EnergyMetadataParser.NAMESPACE, itemName), value, configuration);
    }

    /** What the metadata registry holds, which is what the source believes when an event and the registry differ. */
    private final Map<MetadataKey, Metadata> held = new HashMap<>();

    private void tellAdded(MetadataParticipantSource source, Metadata metadata) {
        held.put(metadata.getUID(), metadata);
        source.added(metadata);
    }

    private void tellUpdated(MetadataParticipantSource source, Metadata oldMetadata, Metadata metadata) {
        held.put(metadata.getUID(), metadata);
        source.updated(oldMetadata, metadata);
    }

    private void tellRemoved(MetadataParticipantSource source, Metadata metadata) {
        held.remove(metadata.getUID());
        source.removed(metadata);
    }

    private MetadataParticipantSource start(Metadata... existing) {
        when(metadataRegistryMock.stream()).thenReturn(Stream.of(existing));
        for (Metadata metadata : existing) {
            held.put(metadata.getUID(), metadata);
        }
        when(metadataRegistryMock.get(any())).thenAnswer(invocation -> held.get(invocation.getArgument(0)));
        MetadataParticipantSource source = new MetadataParticipantSource(metadataRegistryMock, configStatus);
        source.activate();
        source.addProviderChangeListener(new ProviderChangeListener<>() {
            @Override
            public void added(Provider<ParticipantDeclaration> provider, ParticipantDeclaration element) {
                added.add(element);
            }

            @Override
            public void removed(Provider<ParticipantDeclaration> provider, ParticipantDeclaration element) {
                removed.add(element);
            }

            @Override
            public void updated(Provider<ParticipantDeclaration> provider, ParticipantDeclaration oldElement,
                    ParticipantDeclaration element) {
                updated.add(element);
            }
        });
        return source;
    }

    private static List<String> participantIds(MetadataParticipantSource source) {
        return source.getAll().stream().map(ParticipantDeclaration::participantId).sorted().toList();
    }

    private static final Map<String, Object> DISHWASHER = Map.of("profile", "batch", "ratedPower", "2000 W", "runtime",
            "2 h", "programs", "eco,intensive", "programItem", "Dishwasher_Program", "eco_ratedPower", "900 W",
            "intensive_ratedPower", "2400 W");

    private static double ratedWatts(MetadataParticipantSource source) {
        EnergyConsumer consumer = (EnergyConsumer) source.getAll().iterator().next().participant();
        return ((BatchProfile) consumer.profile()).ratedPower().doubleValue();
    }

    private void select(@Nullable String program) {
        if (program == null) {
            programs.remove("Dishwasher_Program");
        } else {
            programs.put("Dishwasher_Program", program);
        }
        List.copyOf(programListeners).forEach(listener -> listener.programSelected("Dishwasher_Program", program));
    }

    @Test
    public void theProgramItemSelectsTheProgramWhenTheDeclarationIsRead() {
        programs.put("Dishwasher_Program", "eco");
        MetadataParticipantSource source = start();
        source.setProgramSelector(programSelector);

        tellAdded(source, energy("Dishwasher_Start", "consumer", DISHWASHER));

        assertThat(ratedWatts(source), is(900.0));
    }

    @Test
    public void withoutASelectorOrAValueTheDeviceRunsAsDeclared() {
        MetadataParticipantSource source = start(energy("Dishwasher_Start", "consumer", DISHWASHER));

        assertThat(ratedWatts(source), is(2000.0));

        source.setProgramSelector(programSelector);

        assertThat(ratedWatts(source), is(2000.0));
    }

    @Test
    public void aSelectorThatComesLaterAppliesTheProgramAndOneThatGoesTakesItAway() {
        programs.put("Dishwasher_Program", "intensive");
        MetadataParticipantSource source = start(energy("Dishwasher_Start", "consumer", DISHWASHER));

        source.setProgramSelector(programSelector);

        assertThat(ratedWatts(source), is(2400.0));

        source.unsetProgramSelector(programSelector);

        assertThat(ratedWatts(source), is(2000.0));
        assertThat(programListeners, is(empty()));
    }

    @Test
    public void aChangeOfTheProgramItemDeclaresTheDeviceAnewAndAnotherItemDoesNot() {
        MetadataParticipantSource source = start(energy("Dishwasher_Start", "consumer", DISHWASHER));
        source.setProgramSelector(programSelector);

        select("INTENSIVE");

        assertThat(ratedWatts(source), is(2400.0));
        assertThat(updated, hasSize(1));

        programListeners.get(0).programSelected("Some_Other_Item", "eco");
        select("INTENSIVE");

        assertThat(ratedWatts(source), is(2400.0));
        assertThat(updated, hasSize(1));

        select(null);

        assertThat(ratedWatts(source), is(2000.0));
        assertThat(participantIds(source), contains("Dishwasher_Start"));
    }

    @Test
    public void aWithdrawnDeclarationNoLongerFollowsItsProgramItem() {
        MetadataParticipantSource source = start(energy("Dishwasher_Start", "consumer", DISHWASHER));
        source.setProgramSelector(programSelector);

        tellRemoved(source, energy("Dishwasher_Start", "consumer", DISHWASHER));
        select("eco");

        assertThat(source.getAll(), is(empty()));
    }

    @Test
    public void aWallboxDeclaredInMetadataIsDiscovered() {
        MetadataParticipantSource source = start(energy("Wallbox_Current", "consumer", WALLBOX));

        assertThat(source.getSourceId(), is(EnergyDeclarations.METADATA_SOURCE_ID));
        assertThat(source.getOrigin(), is(DeclarationOrigin.EXPLICIT));
        assertThat(participantIds(source), contains("Wallbox_Current"));
        ParticipantDeclaration declaration = source.getAll().iterator().next();
        assertThat(declaration.participant(), instanceOf(EnergyConsumer.class));
        assertThat(declaration.getUID(), is("metadata::Wallbox_Current"));
    }

    @Test
    public void aDeviceModeledWithoutAThingIsDeclaredJustTheSame() {
        MetadataParticipantSource source = start(energy("Virtual_Heater", "consumer", Map.of("profile", "simple")));

        assertThat(participantIds(source), contains("Virtual_Heater"));
        verify(metadataRegistryMock).stream();
        verify(metadataRegistryMock).get(new MetadataKey(EnergyMetadataParser.NAMESPACE, "Virtual_Heater"));
        verify(metadataRegistryMock).addRegistryChangeListener(source);
        verifyNoMoreInteractions(metadataRegistryMock);
    }

    @Test
    public void aDeclarationMadeWhileRunningAppearsWithoutARestart() {
        MetadataParticipantSource source = start();
        assertThat(source.getAll(), is(empty()));

        tellAdded(source, energy("Wallbox_Current", "consumer", WALLBOX));

        assertThat(participantIds(source), contains("Wallbox_Current"));
        assertThat(added, hasSize(1));
    }

    @Test
    public void anEditedDeclarationIsUpdatedInPlace() {
        MetadataParticipantSource source = start(
                energy("Boiler_Switch", "consumer", Map.of("profile", "simple", "priority", 2)));

        tellUpdated(source, energy("Boiler_Switch", "consumer", Map.of("profile", "simple", "priority", 2)),
                energy("Boiler_Switch", "consumer", Map.of("profile", "simple", "priority", 5)));

        assertThat(participantIds(source), contains("Boiler_Switch"));
        assertThat(updated, hasSize(1));
        EnergyConsumer consumer = (EnergyConsumer) updated.getFirst().participant();
        assertThat(consumer.priority(), is(5));
    }

    @Test
    public void reApplyingAnUnchangedDeclarationIsNotAnUpdate() {
        MetadataParticipantSource source = start(
                energy("Boiler_Switch", "consumer", Map.of("profile", "simple", "priority", 2)));

        tellUpdated(source, energy("Boiler_Switch", "consumer", Map.of("profile", "simple", "priority", 2)),
                energy("Boiler_Switch", "consumer", Map.of("profile", "simple", "priority", 2)));

        assertThat(updated, is(empty()));
    }

    @Test
    public void aDeletedDeclarationWithdrawsItsParticipant() {
        MetadataParticipantSource source = start(energy("Wallbox_Current", "consumer", WALLBOX));

        tellRemoved(source, energy("Wallbox_Current", "consumer", WALLBOX));

        assertThat(source.getAll(), is(empty()));
        assertThat(removed, hasSize(1));
    }

    @Test
    public void anInvalidDeclarationIsSkippedAndTheValidOnesSurvive() {
        MetadataParticipantSource source = start(energy("Wallbox_Current", "consumer", WALLBOX),
                energy("Mystery_Item", "manager", Map.of()),
                energy("Grid_Power", "provider", Map.of("role", "not-a-role")));

        assertThat(participantIds(source), contains("Wallbox_Current"));
    }

    @Test
    public void aRefusedDeclarationIsReportedAsAConfigurationError() {
        start(energy("Wallbox_Current", "consumer", WALLBOX),
                energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")));

        List<ConfigStatusMessage> status = List.copyOf(configStatus.getConfigStatus());
        assertThat(status, hasSize(1));
        assertThat(status.getFirst().type, is(ConfigStatusMessage.Type.ERROR));
        assertThat(status.getFirst().parameterName, is("Boiler_Switch"));
    }

    @Test
    public void theConfigurationErrorClearsWhenTheDeclarationIsCorrected() {
        MetadataParticipantSource source = start(energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")));
        assertThat(configStatus.getConfigStatus(), hasSize(1));

        tellUpdated(source, energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")),
                energy("Boiler_Switch", "consumer", Map.of("profile", "simple")));
        assertThat(configStatus.getConfigStatus(), is(empty()));

        tellRemoved(source, energy("Boiler_Switch", "consumer", Map.of("profile", "simple")));
        assertThat(configStatus.getConfigStatus(), is(empty()));
    }

    @Test
    public void aRefusedDeclarationBlocksTheIdentityItClaims() {
        MetadataParticipantSource source = start(energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")));

        assertThat(source.getBlockedParticipants(), contains("Boiler_Switch"));
        assertThat(participantIds(source), is(empty()));
    }

    @Test
    public void theBlockedIdentityIsTheOneTheDeclarationNames() {
        MetadataParticipantSource source = start(
                energy("Boiler_Switch", "consumer", Map.of("id", "boiler", "profile", "unicycle")));

        assertThat(source.getBlockedParticipants(), contains("boiler"));
    }

    /** Over-blocking is the deliberate direction to err in. */
    @Test
    public void anEditThatBreaksTheIdKeyBlocksBothIdentities() {
        MetadataParticipantSource source = start(
                energy("Boiler_Switch", "consumer", Map.of("id", "boiler", "profile", "simple")));

        tellUpdated(source, energy("Boiler_Switch", "consumer", Map.of("id", "boiler", "profile", "simple")),
                energy("Boiler_Switch", "consumer", Map.of("id", "kettle", "profile", "unicycle")));

        assertThat(source.getBlockedParticipants(), containsInAnyOrder("boiler", "kettle"));
        assertThat(participantIds(source), is(empty()));
    }

    @Test
    public void theBlockLiftsWhenTheDeclarationIsCorrectedOrDeleted() {
        MetadataParticipantSource source = start(energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")));
        assertThat(source.getBlockedParticipants(), contains("Boiler_Switch"));

        tellUpdated(source, energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")),
                energy("Boiler_Switch", "consumer", Map.of("profile", "simple")));
        assertThat(source.getBlockedParticipants(), is(empty()));
        assertThat(participantIds(source), contains("Boiler_Switch"));

        tellUpdated(source, energy("Boiler_Switch", "consumer", Map.of("profile", "simple")),
                energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")));
        assertThat(source.getBlockedParticipants(), contains("Boiler_Switch"));

        tellRemoved(source, energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")));
        assertThat(source.getBlockedParticipants(), is(empty()));
    }

    @Test
    public void theReportedErrorSaysTheParticipantIsUnmanaged() {
        start(energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")));

        List<ConfigStatusMessage> status = List.copyOf(configStatus.getConfigStatus());
        assertThat(status, hasSize(1));
        assertThat(status.getFirst().toString(), allOf(containsString("Boiler_Switch"), containsString("unmanaged")));
    }

    @Test
    public void deactivationLiftsEveryBlock() {
        MetadataParticipantSource source = start(energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")));
        assertThat(source.getBlockedParticipants(), hasSize(1));

        source.deactivate();

        assertThat(source.getBlockedParticipants(), is(empty()));
    }

    @Test
    public void anAcceptedDeclarationWithARemarkIsReportedAsAWarning() {
        start(energy("Pool_Pump", "consumer", Map.of("profile", "simple", "typo", "1")));

        List<ConfigStatusMessage> status = List.copyOf(configStatus.getConfigStatus());
        assertThat(status, hasSize(1));
        assertThat(status.getFirst().type, is(ConfigStatusMessage.Type.WARNING));
        assertThat(status.getFirst().parameterName, is("Pool_Pump"));
    }

    @Test
    public void aDeclarationThatIsEditedIntoAnInvalidOneWithdrawsItsParticipant() {
        MetadataParticipantSource source = start(energy("Wallbox_Current", "consumer", WALLBOX));

        tellUpdated(source, energy("Wallbox_Current", "consumer", WALLBOX),
                energy("Wallbox_Current", "consumer", Map.of("profile", "controllable")));

        assertThat(source.getAll(), is(empty()));
        assertThat(removed, hasSize(1));
    }

    @Test
    public void renamingTheParticipantIdWithdrawsTheOldOne() {
        MetadataParticipantSource source = start(
                energy("Wallbox_Current", "consumer", Map.of("profile", "simple", "id", "car")));

        tellUpdated(source, energy("Wallbox_Current", "consumer", Map.of("profile", "simple", "id", "car")),
                energy("Wallbox_Current", "consumer", Map.of("profile", "simple", "id", "car2")));

        assertThat(participantIds(source), contains("car2"));
        assertThat(removed, hasSize(1));
        assertThat(removed.getFirst().participantId(), is("car"));
    }

    @Test
    public void theSameDeclarationReadAgainPresentsTheSameIdentity() {
        MetadataParticipantSource before = start(energy("Wallbox_Current", "consumer", WALLBOX));
        List<String> firstRun = participantIds(before);
        String firstUid = before.getAll().iterator().next().getUID();
        before.deactivate();

        MetadataParticipantSource after = start(energy("Wallbox_Current", "consumer", WALLBOX));

        assertThat(participantIds(after), is(firstRun));
        assertThat(participantIds(after), contains("Wallbox_Current"));
        assertThat(after.getAll().iterator().next().origin(), is(DeclarationOrigin.EXPLICIT));
        assertThat("and it is still the same statement, not a new one", after.getAll().iterator().next().getUID(),
                is(firstUid));
    }

    @Test
    public void aDeclarationNamingItemsThatDoNotExistIsStillAccepted() {
        MetadataParticipantSource source = start(
                energy("Not_Created_Yet", "consumer",
                        Map.of("profile", "simple", "measure", "Also_Missing", "ready", "Missing_Too")),
                energy("Wallbox_Current", "consumer", Map.of("profile", "controllable", "min", "6 A")));

        assertThat("the unresolved name is registered, the unreadable declaration is not", participantIds(source),
                contains("Not_Created_Yet"));
        EnergyConsumer accepted = (EnergyConsumer) source.getAll().iterator().next().participant();
        assertThat(accepted.measureItemName(), is("Also_Missing"));
        assertThat(accepted.readyItemName(), is("Missing_Too"));
    }

    @Test
    public void metadataInOtherNamespacesIsIgnored() {
        MetadataParticipantSource source = start();

        tellAdded(source, new Metadata(new MetadataKey("expire", "Wallbox_Current"), "5m", Map.of()));
        tellRemoved(source, new Metadata(new MetadataKey("expire", "Wallbox_Current"), "5m", Map.of()));

        assertThat(source.getAll(), is(empty()));
        assertThat(added, is(empty()));
    }

    @Test
    public void deactivationWithdrawsEveryDeclarationAndStopsListening() {
        MetadataParticipantSource source = start(energy("Wallbox_Current", "consumer", WALLBOX));

        source.deactivate();

        assertThat(source.getAll(), is(empty()));
        assertThat(removed, hasSize(1));
        verify(metadataRegistryMock).removeRegistryChangeListener(source);
    }

    @Test
    public void aBlockNamesTheItemThatCarriesTheBrokenDeclaration() {
        MetadataParticipantSource source = start(
                energy("Boiler_Switch", "consumer", Map.of("id", "boiler", "profile", "unicycle")));

        assertThat(source.getBlockedItems(), is(Map.of("boiler", "Boiler_Switch")));
    }

    /** A corrected identity counts as blocked until listeners have heard of its declaration. */
    @Test
    public void listenersHearOfACorrectedDeclarationWhileBlockedAndAgainOnceTheBlockIsGone() {
        MetadataParticipantSource source = start(energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")));
        List<String> heard = new ArrayList<>();
        source.addProviderChangeListener(new ProviderChangeListener<>() {
            @Override
            public void added(Provider<ParticipantDeclaration> provider, ParticipantDeclaration element) {
                heard.add("added, declared " + source.getAll().contains(element) + ", blocked "
                        + source.getBlockedParticipants().contains(element.participantId()));
            }

            @Override
            public void removed(Provider<ParticipantDeclaration> provider, ParticipantDeclaration element) {
            }

            @Override
            public void updated(Provider<ParticipantDeclaration> provider, ParticipantDeclaration oldElement,
                    ParticipantDeclaration element) {
                heard.add("updated, declared " + source.getAll().contains(element) + ", blocked "
                        + source.getBlockedParticipants().contains(element.participantId()));
            }
        });

        tellUpdated(source, energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")),
                energy("Boiler_Switch", "consumer", Map.of("profile", "simple")));

        assertThat(heard, contains("added, declared true, blocked true", "updated, declared true, blocked false"));
        assertThat(source.getBlockedParticipants(), is(empty()));
    }

    @Test
    public void whenTwoItemsShareAnIdTheOtherTakesOverWhenOneIsDeleted() {
        Metadata first = energy("Boiler_A", "consumer", Map.of("id", "boiler", "profile", "simple"));
        Metadata second = energy("Boiler_B", "consumer", Map.of("id", "boiler", "profile", "simple", "priority", 2));
        MetadataParticipantSource source = start(first, second);
        assertThat(participantIds(source), contains("boiler"));

        tellRemoved(source, first);

        assertThat(participantIds(source), contains("boiler"));
        assertThat(ownerOfBoiler(source), is("Boiler_B"));
    }

    private static String ownerOfBoiler(MetadataParticipantSource source) {
        return ((EnergyConsumer) source.getAll().stream().filter(d -> "boiler".equals(d.participantId())).findFirst()
                .orElseThrow().participant()).itemName();
    }

    private static final Metadata BOILER_A = energy("Boiler_A", "consumer",
            Map.of("id", "boiler", "profile", "simple"));
    private static final Metadata BOILER_B = energy("Boiler_B", "consumer",
            Map.of("id", "boiler", "profile", "simple", "priority", 2));

    @Test
    public void whenTwoItemsShareAnIdTheFirstByNameHasItWhateverTheOrderTheyArriveIn() {
        assertThat(ownerOfBoiler(start(BOILER_A, BOILER_B)), is("Boiler_A"));
        assertThat(ownerOfBoiler(start(BOILER_B, BOILER_A)), is("Boiler_A"));
    }

    @Test
    public void theItemThatDoesNotGetASharedIdIsToldWhichItemHasIt() {
        start(BOILER_A, BOILER_B);

        List<ConfigStatusMessage> status = List.copyOf(configStatus.getConfigStatus());
        assertThat(status, hasSize(1));
        assertThat(status.getFirst().type, is(ConfigStatusMessage.Type.WARNING));
        assertThat(status.getFirst().parameterName, is("Boiler_B"));
    }

    @Test
    public void whenTheOwnerOfASharedIdTakesAnotherIdTheOtherItemHasIt() {
        MetadataParticipantSource source = start(BOILER_A, BOILER_B);

        tellUpdated(source, BOILER_A, energy("Boiler_A", "consumer", Map.of("id", "kettle", "profile", "simple")));

        assertThat(participantIds(source), contains("boiler", "kettle"));
        assertThat(ownerOfBoiler(source), is("Boiler_B"));
        assertThat(configStatus.getConfigStatus(), is(empty()));
    }

    @Test
    public void whenTheOtherItemOfASharedIdTakesAnotherIdTheOwnerKeepsIt() {
        MetadataParticipantSource source = start(BOILER_A, BOILER_B);

        tellUpdated(source, BOILER_B, energy("Boiler_B", "consumer", Map.of("id", "kettle", "profile", "simple")));

        assertThat(participantIds(source), contains("boiler", "kettle"));
        assertThat(ownerOfBoiler(source), is("Boiler_A"));
    }

    @Test
    public void aSharedIdComesBackWhenTheItemWithTheBrokenDeclarationIsDeleted() {
        MetadataParticipantSource source = start(BOILER_A, BOILER_B);
        Metadata broken = energy("Boiler_A", "consumer", Map.of("id", "boiler", "profile", "unicycle"));

        tellUpdated(source, BOILER_A, broken);
        assertThat(source.getBlockedParticipants(), contains("boiler"));

        tellRemoved(source, broken);

        assertThat(source.getBlockedParticipants(), is(empty()));
        assertThat(participantIds(source), contains("boiler"));
        assertThat(ownerOfBoiler(source), is("Boiler_B"));
    }

    @Test
    public void aProgramChangeOnTheItemThatDoesNotHaveASharedIdLeavesTheOwnerInPlace() {
        Map<String, Object> second = new HashMap<>(DISHWASHER);
        second.put("id", "boiler");
        MetadataParticipantSource source = start(BOILER_A, energy("Boiler_Z", "consumer", second));
        source.setProgramSelector(programSelector);

        select("intensive");

        assertThat(ownerOfBoiler(source), is("Boiler_A"));
    }

    @Test
    public void anIdentityStaysBlockedWhileASecondUnreadableDeclarationClaimsIt() {
        MetadataParticipantSource source = start();
        tellAdded(source, energy("Heater_A", "consumer", Map.of("id", "heater", "profile", "unicycle")));
        tellAdded(source, energy("Heater_B", "consumer", Map.of("id", "heater", "profile", "unicycle")));

        tellRemoved(source, energy("Heater_A", "consumer", Map.of("id", "heater", "profile", "unicycle")));

        assertThat(source.getBlockedParticipants(), contains("heater"));
        assertThat(source.getBlockedItems().get("heater"), is("Heater_B"));

        tellRemoved(source, energy("Heater_B", "consumer", Map.of("id", "heater", "profile", "unicycle")));

        assertThat(source.getBlockedParticipants(), is(empty()));
    }

    @Test
    public void aDeclarationThatWentWhileStartingIsNotDeclared() {
        Metadata gone = energy("Wallbox_Current", "consumer", WALLBOX);
        when(metadataRegistryMock.stream()).thenReturn(Stream.of(gone));
        MetadataParticipantSource source = new MetadataParticipantSource(metadataRegistryMock, configStatus);

        source.activate();

        assertThat(source.getAll(), is(empty()));
    }

    @Test
    public void aDurationTooLongToCountIsRefusedLikeAnyOtherUnreadableValue() {
        MetadataParticipantSource source = start();

        tellAdded(source,
                energy("Pool_Pump", "consumer", Map.of("profile", "simple", "minOn", "999999999999999999 d")));

        assertThat(source.getAll(), is(empty()));
        assertThat(source.getBlockedParticipants(), contains("Pool_Pump"));
    }

    @Test
    public void aBrokenDeclarationOnTheItemThatDoesNotHaveASharedIdLeavesTheOwnerInPlace() {
        MetadataParticipantSource source = start(BOILER_A, BOILER_B);

        tellUpdated(source, BOILER_B, energy("Boiler_B", "consumer", Map.of("id", "boiler", "profile", "unicycle")));

        assertThat(source.getBlockedParticipants(), is(empty()));
        assertThat(participantIds(source), contains("boiler"));
        assertThat(ownerOfBoiler(source), is("Boiler_A"));
        assertThat(removed, is(empty()));
    }

    @Test
    public void aBrokenDeclarationBlocksASharedIdOnceTheOwnerBeforeItIsDeleted() {
        MetadataParticipantSource source = start(BOILER_A, BOILER_B);
        tellUpdated(source, BOILER_B, energy("Boiler_B", "consumer", Map.of("id", "boiler", "profile", "unicycle")));

        tellRemoved(source, BOILER_A);

        assertThat(source.getBlockedItems(), is(Map.of("boiler", "Boiler_B")));
        assertThat(participantIds(source), is(empty()));
    }

    @Test
    public void aBrokenDeclarationThatGoesFirstBlocksASharedIdAndTheOtherItemKeepsItsDeclaration() {
        MetadataParticipantSource source = start(BOILER_A, BOILER_B);

        tellUpdated(source, BOILER_A, energy("Boiler_A", "consumer", Map.of("id", "boiler", "profile", "unicycle")));

        assertThat(source.getBlockedItems(), is(Map.of("boiler", "Boiler_A")));
        assertThat(ownerOfBoiler(source), is("Boiler_B"));

        tellUpdated(source, BOILER_A, BOILER_A);

        assertThat(source.getBlockedParticipants(), is(empty()));
        assertThat(ownerOfBoiler(source), is("Boiler_A"));
    }

    @Test
    public void aProgramHeardOfWhileTheSelectorIsAskedIsNotOverwrittenByItsAnswer() {
        MetadataParticipantSource source = start(energy("Dishwasher_Start", "consumer", DISHWASHER));
        List<ProgramSelector.ProgramListener> listeners = new ArrayList<>();
        ProgramSelector overtaken = new ProgramSelector() {
            @Override
            public @Nullable String selectedProgram(String itemName) {
                listeners.forEach(listener -> listener.programSelected(itemName, "eco"));
                listeners.forEach(listener -> listener.programSelected(itemName, null));
                return "intensive";
            }

            @Override
            public void addProgramListener(ProgramListener listener) {
                listeners.add(listener);
            }

            @Override
            public void removeProgramListener(ProgramListener listener) {
                listeners.remove(listener);
            }
        };

        source.setProgramSelector(overtaken);

        assertThat(ratedWatts(source), is(2000.0));
    }

    @Test
    public void stoppingWithdrawsEveryDeclarationAndEveryReport() {
        MetadataParticipantSource source = start(energy("Wallbox_Current", "consumer", WALLBOX),
                energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")));

        source.deactivate();

        assertThat(source.getAll(), is(empty()));
        assertThat(source.getBlockedParticipants(), is(empty()));
        assertThat(configStatus.getConfigStatus(), is(empty()));
        assertThat(removed, hasSize(1));
    }

    @Test
    public void anUpdateThatArrivesAfterTheDeclarationWentIsDropped() {
        Metadata wallbox = energy("Wallbox_Current", "consumer", WALLBOX);
        MetadataParticipantSource source = start(wallbox);
        tellRemoved(source, wallbox);

        source.updated(wallbox, wallbox);

        assertThat(source.getAll(), is(empty()));
    }

    @Test
    public void aRemovalThatArrivesAfterANewerDeclarationLeavesThatInPlace() {
        Metadata wallbox = energy("Wallbox_Current", "consumer", WALLBOX);
        MetadataParticipantSource source = start(wallbox);

        source.removed(wallbox);

        assertThat(participantIds(source), contains("Wallbox_Current"));
    }

    @Test
    public void aSelectorThatComesWhileADeclarationIsReadIsAskedForItsProgram() {
        MetadataParticipantSource source = start();
        Metadata dishwasher = energy("Dishwasher_Start", "consumer", DISHWASHER);
        held.put(dishwasher.getUID(), dishwasher);
        programs.put("Dishwasher_Program", "eco");
        when(metadataRegistryMock.get(dishwasher.getUID())).thenAnswer(invocation -> {
            source.setProgramSelector(programSelector);
            return dishwasher;
        }).thenReturn(dishwasher);

        source.added(dishwasher);

        assertThat(ratedWatts(source), is(900.0));
    }

    @Test
    public void aProgramRememberedForADeclarationThatWentIsNotUsedWhenItReturns() {
        Metadata dishwasher = energy("Dishwasher_Start", "consumer", DISHWASHER);
        programs.put("Dishwasher_Program", "eco");
        MetadataParticipantSource source = start();
        source.setProgramSelector(programSelector);
        tellAdded(source, dishwasher);
        assertThat(ratedWatts(source), is(900.0));

        tellRemoved(source, dishwasher);
        source.unsetProgramSelector(programSelector);
        tellAdded(source, dishwasher);

        assertThat(ratedWatts(source), is(2000.0));
    }

    @Test
    public void aDeclarationThatArrivesAfterTheSourceStoppedChangesNothing() {
        MetadataParticipantSource source = start();
        source.deactivate();
        Metadata wallbox = energy("Wallbox_Current", "consumer", WALLBOX);
        Metadata broken = energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle"));

        tellAdded(source, wallbox);
        tellAdded(source, broken);

        assertThat(source.getAll(), is(empty()));
        assertThat(configStatus.getRejections().keySet(), is(empty()));
    }

    @Test
    public void aReportThatWaitsWhileTheSourceStopsIsNotMade() {
        ParticipantDeclarationStatus status = mock(ParticipantDeclarationStatus.class);
        Metadata wallbox = energy("Wallbox_Current", "consumer", WALLBOX);
        held.put(wallbox.getUID(), wallbox);
        when(metadataRegistryMock.stream()).thenReturn(Stream.of());
        when(metadataRegistryMock.get(any())).thenAnswer(invocation -> held.get(invocation.getArgument(0)));
        MetadataParticipantSource source = new MetadataParticipantSource(metadataRegistryMock, status);
        source.activate();
        source.addProviderChangeListener(new ProviderChangeListener<>() {
            @Override
            public void added(Provider<ParticipantDeclaration> provider, ParticipantDeclaration element) {
                source.deactivate();
            }

            @Override
            public void removed(Provider<ParticipantDeclaration> provider, ParticipantDeclaration element) {
            }

            @Override
            public void updated(Provider<ParticipantDeclaration> provider, ParticipantDeclaration oldElement,
                    ParticipantDeclaration element) {
            }
        });

        source.added(wallbox);

        verify(status, never()).declarationAccepted(any(), any());
        verify(status).declarationWithdrawn("Wallbox_Current");
    }
}
