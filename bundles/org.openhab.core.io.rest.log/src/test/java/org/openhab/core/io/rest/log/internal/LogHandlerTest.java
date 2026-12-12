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
package org.openhab.core.io.rest.log.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

import java.lang.reflect.Method;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.core.auth.Role;

import jakarta.annotation.security.RolesAllowed;

/**
 * Tests for {@link LogHandler}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class LogHandlerTest {

    @Test
    public void readingMessagesIsOnlyForAdministrators() throws NoSuchMethodException {
        assertThat(rolesAllowed(LogHandler.class.getMethod("getLastLogs", Integer.class)), is(List.of(Role.ADMIN)));
    }

    @Test
    public void otherEndpointsNeedUserOrAdministrator() throws NoSuchMethodException {
        assertThat(rolesAllowed(LogHandler.class.getMethod("getLogLevels")), containsInAnyOrder(Role.USER, Role.ADMIN));
        assertThat(rolesAllowed(LogHandler.class.getMethod("log", LogHandler.LogMessage.class)),
                containsInAnyOrder(Role.USER, Role.ADMIN));
    }

    /**
     * Returns the roles that may call a resource method. As in the REST API's role check, a role annotation on the
     * method replaces the one on its class.
     */
    private static List<String> rolesAllowed(Method method) {
        @Nullable
        RolesAllowed rolesAllowed = method.getAnnotation(RolesAllowed.class);
        if (rolesAllowed == null) {
            rolesAllowed = method.getDeclaringClass().getAnnotation(RolesAllowed.class);
        }
        return rolesAllowed == null ? List.of() : List.of(rolesAllowed.value());
    }
}
