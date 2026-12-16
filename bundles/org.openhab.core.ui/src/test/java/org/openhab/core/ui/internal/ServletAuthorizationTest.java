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
package org.openhab.core.ui.internal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.IOException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.auth.AuthenticationException;
import org.openhab.core.auth.Role;
import org.openhab.core.io.rest.auth.AuthFilter;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.SecurityContext;

/**
 * Tests for {@link ServletAuthorization}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@NonNullByDefault
public class ServletAuthorizationTest {

    private @Mock @NonNullByDefault({}) AuthFilter authFilterMock;
    private @Mock @NonNullByDefault({}) SecurityContext securityContextMock;
    private @Mock @NonNullByDefault({}) HttpServletRequest requestMock;

    @Test
    public void userRoleIsAccepted() throws Exception {
        when(securityContextMock.isUserInRole(Role.USER)).thenReturn(true);
        when(authFilterMock.getSecurityContext(requestMock, true)).thenReturn(securityContextMock);

        assertTrue(new ServletAuthorization(authFilterMock).hasUserRole(requestMock));
    }

    @Test
    public void adminRoleIsAccepted() throws Exception {
        when(securityContextMock.isUserInRole(Role.ADMIN)).thenReturn(true);
        when(authFilterMock.getSecurityContext(requestMock, true)).thenReturn(securityContextMock);

        assertTrue(new ServletAuthorization(authFilterMock).hasUserRole(requestMock));
    }

    @Test
    public void otherRolesAreRefused() throws Exception {
        when(securityContextMock.isUserInRole(anyString())).thenReturn(false);
        when(authFilterMock.getSecurityContext(requestMock, true)).thenReturn(securityContextMock);

        assertFalse(new ServletAuthorization(authFilterMock).hasUserRole(requestMock));
    }

    @Test
    public void requestWithoutSecurityContextIsRefused() throws Exception {
        when(authFilterMock.getSecurityContext(requestMock, true)).thenReturn(null);

        assertFalse(new ServletAuthorization(authFilterMock).hasUserRole(requestMock));
    }

    @Test
    public void invalidCredentialsAreRefused() throws Exception {
        when(authFilterMock.getSecurityContext(requestMock, true)).thenThrow(new AuthenticationException("invalid"));

        assertFalse(new ServletAuthorization(authFilterMock).hasUserRole(requestMock));
    }

    @Test
    public void malformedBasicCredentialsAreRefused() throws Exception {
        when(authFilterMock.getSecurityContext(requestMock, true))
                .thenThrow(new IllegalArgumentException("Illegal base64 character"));

        assertFalse(new ServletAuthorization(authFilterMock).hasUserRole(requestMock));
    }

    @Test
    public void failureWhileCheckingIsRefused() throws Exception {
        when(authFilterMock.getSecurityContext(requestMock, true)).thenThrow(new IOException("failed"));

        assertFalse(new ServletAuthorization(authFilterMock).hasUserRole(requestMock));
    }

    @Test
    public void tokenMayBePassedInQuery() throws Exception {
        new ServletAuthorization(authFilterMock).hasUserRole(requestMock);

        verify(authFilterMock).getSecurityContext(requestMock, true);
        verify(authFilterMock, never()).getSecurityContext(requestMock, false);
    }
}
