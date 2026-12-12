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
package org.openhab.core.automation.rest.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openhab.core.auth.Role;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.HttpMethod;

/**
 * Tests the roles of {@link TemplateResource} and {@link ModuleTypeResource}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class TemplateAndModuleTypeResourceTest {

    @ParameterizedTest
    @ValueSource(classes = { TemplateResource.class, ModuleTypeResource.class })
    public void everyEndpointIsOnlyForAdministrators(Class<?> resource) {
        List<Method> endpoints = Arrays.stream(resource.getMethods())
                .filter(method -> Arrays.stream(method.getAnnotations())
                        .anyMatch(annotation -> annotation.annotationType().isAnnotationPresent(HttpMethod.class)))
                .toList();

        assertThat(endpoints, is(not(empty())));
        for (Method endpoint : endpoints) {
            assertThat(endpoint.getName(), rolesAllowed(endpoint), is(List.of(Role.ADMIN)));
        }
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
