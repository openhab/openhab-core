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
package org.openhab.core.energy.internal.console;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.BatchProfile;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyParticipantRegistry;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ModeControllableProfile;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.internal.DeclarationStatusReporter;
import org.openhab.core.energy.spi.ParticipantDeclaration;
import org.openhab.core.io.console.Console;
import org.openhab.core.io.console.extensions.AbstractConsoleCommandExtension;
import org.openhab.core.io.console.extensions.ConsoleCommandExtension;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * Console commands that show which energy participants are in effect and which declarations were refused.
 *
 * @author Stamate Viorel - Initial contribution
 */
@Component(immediate = true, service = ConsoleCommandExtension.class)
@NonNullByDefault
public class EnergyConsoleCommandExtension extends AbstractConsoleCommandExtension {

    private static final String SUBCMD_LIST = "list";
    private static final String SUBCMD_PROBLEMS = "problems";

    private final EnergyParticipantRegistry registry;
    private final DeclarationStatusReporter status;

    @Activate
    public EnergyConsoleCommandExtension(final @Reference EnergyParticipantRegistry registry,
            final @Reference DeclarationStatusReporter status) {
        super("energy", "Show the energy participants.");
        this.registry = registry;
        this.status = status;
    }

    @Override
    public void execute(String[] args, Console console) {
        if (args.length == 1 && SUBCMD_LIST.equals(args[0])) {
            list(console);
        } else if (args.length == 1 && SUBCMD_PROBLEMS.equals(args[0])) {
            problems(console);
        } else {
            printUsage(console);
        }
    }

    @Override
    public List<String> getUsages() {
        return List.of(buildCommandUsage(SUBCMD_LIST, "lists the energy participants in effect"),
                buildCommandUsage(SUBCMD_PROBLEMS, "lists the declarations that were refused, with the reason"));
    }

    private void list(Console console) {
        Collection<EnergyParticipant> participants = registry.getParticipants();
        if (participants.isEmpty()) {
            console.println("No energy participants are declared.");
            return;
        }
        for (EnergyParticipant listed : participants) {
            ParticipantDeclaration declaration = registry.getEffectiveDeclaration(listed.id());
            if (declaration != null) {
                EnergyParticipant participant = declaration.participant();
                console.println(String.format(Locale.ROOT, "%s (%s, Item %s, priority %d, source %s)", participant.id(),
                        describe(participant), participant.itemName(), participant.priority(), declaration.sourceId()));
            }
        }
    }

    private void problems(Console console) {
        Map<String, String> rejections = status.getRejections();
        if (rejections.isEmpty()) {
            console.println("No energy declaration was refused.");
            return;
        }
        rejections.forEach((itemName, reason) -> console.println("Item " + itemName + ": " + reason));
    }

    private static String describe(EnergyParticipant participant) {
        return switch (participant) {
            case EnergyProvider provider -> provider.role().name().toLowerCase(Locale.ROOT);
            case EnergyConsumer consumer -> "consumer, " + switch (consumer.profile()) {
                case SimpleProfile simple -> "simple";
                case ControllableProfile controllable ->
                    "controllable " + controllable.min() + " to " + controllable.max();
                case ModeControllableProfile modes -> "modes " + String.join("/", modes.modes());
                case BatchProfile batch -> "batch";
            };
        };
    }
}
