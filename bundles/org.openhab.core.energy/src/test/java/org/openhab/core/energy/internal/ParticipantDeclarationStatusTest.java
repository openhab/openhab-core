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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

/**
 * Tests that the declaration status announces a change only when something changed.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ParticipantDeclarationStatusTest {

    @Test
    public void theSameRejectionReportedAgainIsNotAnnouncedAgain() {
        ParticipantDeclarationStatus status = new ParticipantDeclarationStatus();
        AtomicInteger announcements = new AtomicInteger();
        status.setConfigStatusCallback(source -> announcements.incrementAndGet());

        status.declarationRejected("Boiler_Switch", "profile must be simple");
        status.declarationRejected("Boiler_Switch", "profile must be simple");
        assertThat(announcements.get(), is(1));

        status.declarationRejected("Boiler_Switch", "profile must be batch");
        assertThat(announcements.get(), is(2));

        status.declarationAccepted("Boiler_Switch", List.of());
        assertThat(announcements.get(), is(3));
        status.declarationAccepted("Boiler_Switch", List.of());
        assertThat(announcements.get(), is(3));
    }
}
