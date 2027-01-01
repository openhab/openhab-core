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
 * Tests the {@link CreateAPITokenPageServlet}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class CreateAPITokenPageServletTest {

    private final UserRegistry userRegistry = mock(UserRegistry.class);
    private final AuthenticationProvider authProvider = mock(AuthenticationProvider.class);
    private final LoginLimiter loginLimiter = LoginLimiterStub.passingChecks();
    private final CsrfTokens csrfTokens = new CsrfTokens();

    /**
     * The token is only added while the password hash read before the login is still the stored one.
     */
    @Test
    public void passwordChangedInTheMeantimeCreatesNoToken() throws Exception {
        when(authProvider.authenticate(any())).thenReturn(new Authentication("bob", Role.USER));
        when(userRegistry.get("bob")).thenReturn(new ManagedUser("bob", "salt", "hash"));
        when(userRegistry.addUserApiToken(any(), eq("mytoken"), eq(""), eq("hash")))
                .thenThrow(new AuthenticationException("The password of user bob was changed in the meantime"));
        StringWriter body = new StringWriter();
        HttpServletResponse resp = mock(HttpServletResponse.class);
        when(resp.getWriter()).thenReturn(new PrintWriter(body));

        servlet().doPost(request("mytoken"), resp);

        assertFalse(body.toString().contains("New token created"));
        assertTrue(body.toString().contains("Please try again."));
    }

    @Test
    public void refusedTokenShowsTheLimitMessage() throws Exception {
        when(authProvider.authenticate(any())).thenReturn(new Authentication("bob", Role.USER));
        when(userRegistry.get("bob")).thenReturn(new ManagedUser("bob", "salt", "hash"));
        when(userRegistry.addUserApiToken(any(), any(), any(), any()))
                .thenThrow(new IllegalArgumentException("Too many API tokens"));
        CreateAPITokenPageServlet servlet = servlet();
        StringWriter body = new StringWriter();
        HttpServletResponse resp = mock(HttpServletResponse.class);
        when(resp.getWriter()).thenReturn(new PrintWriter(body));

        assertDoesNotThrow(() -> servlet.doPost(request("mytoken"), resp));

        verify(userRegistry).addUserApiToken(any(), eq("mytoken"), eq(""), eq("hash"));
        assertTrue(body.toString().contains("the maximum number of tokens has been reached"));
        assertFalse(body.toString().contains("New token created"));
    }

    @Test
    public void postWithoutParametersDoesNotReachTheLoginLimiter() throws Exception {
        HttpServletRequest req = request("mytoken");
        req.getParameterMap().clear();
        StringWriter body = new StringWriter();
        HttpServletResponse resp = mock(HttpServletResponse.class);
        when(resp.getWriter()).thenReturn(new PrintWriter(body));

        servlet().doPost(req, resp);

        verifyNoInteractions(loginLimiter, authProvider);
        assertTrue(body.toString().contains("Please try again."));
    }

    @Test
    public void loginRefusedByTheLoginLimiterCreatesNoToken() throws Exception {
        LoginLimiterStub.refuseChecks(loginLimiter);
        HttpServletResponse resp = mock(HttpServletResponse.class);
        when(resp.getWriter()).thenReturn(new PrintWriter(new StringWriter()));

        servlet().doPost(request("mytoken"), resp);

        verify(loginLimiter).check(eq("192.0.2.1"), eq("bob"), eq("secret"), any());
        verify(authProvider, never()).authenticate(any());
        verify(userRegistry, never()).addUserApiToken(any(), any(), any(), any());
    }

    @Test
    public void missingScopeCreatesATokenWithoutScope() throws Exception {
        when(authProvider.authenticate(any())).thenReturn(new Authentication("bob", Role.USER));
        when(userRegistry.get("bob")).thenReturn(new ManagedUser("bob", "salt", "hash"));
        when(userRegistry.addUserApiToken(any(), any(), any(), any())).thenReturn("oh.mytoken.secret");
        HttpServletRequest req = request("mytoken");
        req.getParameterMap().remove("token_scope");
        StringWriter body = new StringWriter();
        HttpServletResponse resp = mock(HttpServletResponse.class);
        when(resp.getWriter()).thenReturn(new PrintWriter(body));

        servlet().doPost(req, resp);

        verify(userRegistry).addUserApiToken(any(), eq("mytoken"), eq(""), eq("hash"));
        assertTrue(body.toString().contains("New token created"));
    }

    private CreateAPITokenPageServlet servlet() {
        BundleContext bundleContext = mock(BundleContext.class);
        when(bundleContext.getBundle()).thenReturn(mock(Bundle.class));
        LocaleProvider localeProvider = mock(LocaleProvider.class);
        when(localeProvider.getLocale()).thenReturn(Locale.ENGLISH);
        CreateAPITokenPageServlet servlet = new CreateAPITokenPageServlet(bundleContext, userRegistry, authProvider,
                localeProvider, loginLimiter);
        servlet.csrfTokens = csrfTokens;
        // the real template isn't loaded in tests, so render just the message and the form fields
        servlet.pageTemplate = "{message}|{form_fields}";
        return servlet;
    }

    private HttpServletRequest request(String tokenName) {
        Map<String, String[]> params = new HashMap<>();
        params.put("username", new String[] { "bob" });
        params.put("password", new String[] { "secret" });
        params.put("token_name", new String[] { tokenName });
        params.put("token_scope", new String[] { "" });
        params.put("csrf_token", new String[] { csrfTokens.create() });
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getParameterMap()).thenReturn(params);
        when(req.getRemoteAddr()).thenReturn("192.0.2.1");
        return req;
    }
}
