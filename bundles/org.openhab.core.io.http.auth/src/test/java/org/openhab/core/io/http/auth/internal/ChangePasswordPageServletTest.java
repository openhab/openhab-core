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
package org.openhab.core.io.http.auth.internal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.auth.Authentication;
import org.openhab.core.auth.AuthenticationException;
import org.openhab.core.auth.AuthenticationProvider;
import org.openhab.core.auth.LoginLimiter;
import org.openhab.core.auth.ManagedUser;
import org.openhab.core.auth.Role;
import org.openhab.core.auth.UserRegistry;
import org.openhab.core.i18n.LocaleProvider;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Tests the {@link ChangePasswordPageServlet}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class ChangePasswordPageServletTest {

    private final UserRegistry userRegistry = mock(UserRegistry.class);
    private final AuthenticationProvider authProvider = mock(AuthenticationProvider.class);
    private final LoginLimiter loginLimiter = LoginLimiterStub.passingChecks();
    private final CsrfTokens csrfTokens = new CsrfTokens();
    private final ManagedUser bob = new ManagedUser("bob", "salt", "hash");

    @BeforeEach
    public void setUp() throws Exception {
        when(authProvider.authenticate(any())).thenReturn(new Authentication("bob", Role.USER));
        when(userRegistry.get("bob")).thenReturn(bob);
    }

    /**
     * The registry only stores the new password if the checked one is still the user's password.
     */
    @Test
    public void newPasswordIsStoredTogetherWithTheCheckedOne() throws Exception {
        StringWriter body = new StringWriter();

        servlet().doPost(request(), response(body));

        verify(userRegistry).changePassword(bob, "secret", "new secret");
        verify(userRegistry, never()).changePassword(any(), any());
        assertTrue(body.toString().contains("Password changed."));
    }

    @Test
    public void passwordChangedInTheMeantimeIsAFailedLogin() throws Exception {
        doThrow(new AuthenticationException("The password of user bob was changed in the meantime")).when(userRegistry)
                .changePassword(bob, "secret", "new secret");
        StringWriter body = new StringWriter();

        servlet().doPost(request(), response(body));

        assertFalse(body.toString().contains("Password changed."));
        assertTrue(body.toString().contains("Please try again."));
    }

    private ChangePasswordPageServlet servlet() {
        BundleContext bundleContext = mock(BundleContext.class);
        when(bundleContext.getBundle()).thenReturn(mock(Bundle.class));
        LocaleProvider localeProvider = mock(LocaleProvider.class);
        when(localeProvider.getLocale()).thenReturn(Locale.ENGLISH);
        ChangePasswordPageServlet servlet = new ChangePasswordPageServlet(bundleContext, userRegistry, authProvider,
                localeProvider, loginLimiter);
        servlet.csrfTokens = csrfTokens;
        // the real template isn't loaded in tests, so render just the message and the form fields
        servlet.pageTemplate = "{message}|{form_fields}";
        return servlet;
    }

    private HttpServletRequest request() {
        Map<String, String[]> params = new HashMap<>();
        params.put("username", new String[] { "bob" });
        params.put("password", new String[] { "secret" });
        params.put("new_password", new String[] { "new secret" });
        params.put("password_repeat", new String[] { "new secret" });
        params.put("csrf_token", new String[] { csrfTokens.create() });
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getParameterMap()).thenReturn(params);
        when(req.getRemoteAddr()).thenReturn("192.0.2.1");
        return req;
    }

    private static HttpServletResponse response(StringWriter body) throws Exception {
        HttpServletResponse resp = mock(HttpServletResponse.class);
        when(resp.getWriter()).thenReturn(new PrintWriter(body));
        return resp;
    }
}
