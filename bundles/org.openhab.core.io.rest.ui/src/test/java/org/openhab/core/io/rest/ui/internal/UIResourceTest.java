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
package org.openhab.core.io.rest.ui.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import java.security.Principal;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openhab.core.auth.Role;
import org.openhab.core.ui.components.RootUIComponent;
import org.openhab.core.ui.components.UIComponentRegistry;
import org.openhab.core.ui.components.UIComponentRegistryFactory;
import org.openhab.core.ui.tiles.TileProvider;

import jakarta.ws.rs.core.Request;
import jakarta.ws.rs.core.SecurityContext;

/**
 * Tests for {@link UIResource}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class UIResourceTest {

    private final UIComponentRegistryFactory factory = mock(UIComponentRegistryFactory.class);
    private final UIComponentRegistry registry = mock(UIComponentRegistry.class);
    private final SecurityContext anonymous = mock(SecurityContext.class);
    private final SecurityContext user = mock(SecurityContext.class);
    private final SecurityContext admin = mock(SecurityContext.class);
    private UIResource resource = new UIResource(factory, mock(TileProvider.class));

    @BeforeEach
    public void setUp() {
        when(factory.getRegistry(anyString())).thenReturn(registry);
        when(registry.get(anyString())).thenReturn(new RootUIComponent("cameras", "Sitemap"));
        when(user.getUserPrincipal()).thenReturn(mock(Principal.class));
        when(admin.getUserPrincipal()).thenReturn(mock(Principal.class));
        when(admin.isUserInRole(Role.ADMIN)).thenReturn(true);
        resource = new UIResource(factory, mock(TileProvider.class));
    }

    @ParameterizedTest
    @ValueSource(strings = { "system:sitemap", "system_sitemap", "SYSTEM:SITEMAP", "\u017Fystem:sitemap",
            "sy\uFB06em:sitemap" })
    public void sitemapComponentsAreOnlyForAdministrators(String namespace) {
        assertEquals(401, resource.getComponentByUID(anonymous, namespace, "cameras").getStatus());
        assertEquals(403, resource.getComponentByUID(user, namespace, "cameras").getStatus());
        assertEquals(403, resource.getAllComponents(mock(Request.class), user, namespace, null).getStatus());
        assertEquals(401, resource.getAllComponents(mock(Request.class), anonymous, namespace, null).getStatus());
        verify(factory, never()).getRegistry(anyString());

        assertEquals(200, resource.getComponentByUID(admin, namespace, "cameras").getStatus());
        assertEquals(200, resource.getAllComponents(mock(Request.class), admin, namespace, null).getStatus());
    }

    @ParameterizedTest
    @ValueSource(strings = { "ui:page", "ui:widget", "habpanel:panelconfig" })
    public void otherComponentsStayOpenToUsers(String namespace) {
        assertEquals(200, resource.getComponentByUID(user, namespace, "cameras").getStatus());
        assertEquals(200, resource.getAllComponents(mock(Request.class), anonymous, namespace, null).getStatus());
    }
}
