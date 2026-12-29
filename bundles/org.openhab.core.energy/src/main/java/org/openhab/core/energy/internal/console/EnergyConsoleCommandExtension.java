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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.DeclarationProblem;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyParticipantRegistry;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.io.console.Console;
import org.openhab.core.io.console.extensions.AbstractConsoleCommandExtension;
import org.openhab.core.io.console.extensions.ConsoleCommandExtension;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * Console commands that show which energy participants are declared and what is wrong with the declarations.
 *
 * @author Stamate Viorel - Initial contribution
 */
@Component(immediate = true, service = ConsoleCommandExtension.class)
@NonNullByDefault
public class EnergyConsoleCommandExtension extends AbstractConsoleCommandExtension {

    private static final String SUBCMD_LIST = "list";
    private static final String SUBCMD_PROBLEMS = "problems";

    private final EnergyParticipantRegistry registry;

    @Activate
    public EnergyConsoleCommandExtension(final @Reference EnergyParticipantRegistry registry) {
        super("energy", "Show the energy participants.");
        this.registry = registry;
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
        return List.of(buildCommandUsage(SUBCMD_LIST, "lists the declared energy participants"),
                buildCommandUsage(SUBCMD_PROBLEMS, "lists what is wrong with the declarations"));
    }

    private void list(Console console) {
        Collection<EnergyParticipant> participants = registry.getParticipants();
        if (participants.isEmpty()) {
            console.println("No energy participants are declared.");
            return;
        }
        for (EnergyParticipant participant : participants) {
            console.println(participant.id() + " (" + describe(participant) + ")");
        }
    }

    private void problems(Console console) {
        List<DeclarationProblem> problems = registry.getProblems();
        if (problems.isEmpty()) {
            console.println("No energy declaration has a problem.");
            return;
        }
        problems.forEach(problem -> console.println(
                "Item " + problem.itemName() + (problem.refused() ? ": " : " (warning): ") + problem.message()));
    }

    private static String describe(EnergyParticipant participant) {
        return switch (participant) {
            case EnergyProvider provider -> provider.role().names().getFirst() + ", Item " + provider.itemName()
                    + (provider.socItemName() != null ? ", soc " + provider.socItemName() : "")
                    + (provider.invert() ? ", inverted" : "");
        };
    }
}
