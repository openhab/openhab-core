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

import java.io.IOException;
import java.io.Serial;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.auth.AuthenticatedUser;
import org.openhab.core.auth.AuthenticationException;
import org.openhab.core.auth.AuthenticationProvider;
import org.openhab.core.auth.LoginLimiter;
import org.openhab.core.auth.User;
import org.openhab.core.auth.UserRegistry;
import org.openhab.core.i18n.LocaleProvider;
import org.osgi.framework.BundleContext;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.servlet.whiteboard.propertytypes.HttpWhiteboardServletName;
import org.osgi.service.servlet.whiteboard.propertytypes.HttpWhiteboardServletPattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.servlet.Servlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * A servlet serving a page allowing users to create a new API token, after confirming their identity by signing in.
 *
 * @author Yannick Schaus - initial contribution
 *
 */
@NonNullByDefault
@Component(immediate = true, service = Servlet.class)
@HttpWhiteboardServletName(CreateAPITokenPageServlet.SERVLET_PATH)
@HttpWhiteboardServletPattern(CreateAPITokenPageServlet.SERVLET_PATH + "/*")
public class CreateAPITokenPageServlet extends AbstractAuthPageServlet {

    @Serial
    private static final long serialVersionUID = 5340598701104679843L;
    public static final String SERVLET_PATH = "/createApiToken";

    private final Logger logger = LoggerFactory.getLogger(CreateAPITokenPageServlet.class);

    @Activate
    public CreateAPITokenPageServlet(BundleContext bundleContext, @Reference UserRegistry userRegistry,
            @Reference AuthenticationProvider authProvider, @Reference LocaleProvider localeProvider,
            @Reference LoginLimiter loginLimiter) {
        super(bundleContext, userRegistry, authProvider, localeProvider, loginLimiter);
    }

    @Override
    @NonNullByDefault({})
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Map<String, String[]> params = req.getParameterMap();

        try {
            String message = getLocalizedMessage("auth.createapitoken.prompt");

            resp.setContentType("text/html;charset=UTF-8");
            resp.getWriter().append(getPageBody(params, message, false));
            resp.getWriter().close();
        } catch (Exception e) {
            resp.setContentType("text/plain;charset=UTF-8");
            resp.getWriter().append(e.getMessage());
            resp.getWriter().close();
        }
    }

    @Override
    @NonNullByDefault({})
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Map<String, String[]> params = req.getParameterMap();
        try {
            if (!params.containsKey("username")) {
                throw new AuthenticationException("no username");
            }
            if (!params.containsKey("password")) {
                throw new AuthenticationException("no password");
            }
            if (!params.containsKey("token_name")) {
                throw new AuthenticationException("no token name");
            }
            if (!params.containsKey("csrf_token") || !csrfTokens.use(params.get("csrf_token")[0])) {
                throw new AuthenticationException("CSRF check failed");
            }

            String username = params.get("username")[0];
            String password = params.get("password")[0];
            String checkedPasswordHash = storedPasswordHash(username);
            String tokenName = params.get("token_name")[0];
            // scopes are not supported yet, the form always sends an empty one
            String tokenScope = params.containsKey("token_scope") ? params.get("token_scope")[0] : "";

            User user = login(req.getRemoteAddr(), username, password);
            String newApiToken;

            if (user instanceof AuthenticatedUser authenticatedUser) {
                if (authenticatedUser.getApiTokens().stream()
                        .anyMatch(apiToken -> apiToken.getName().equals(tokenName))) {
                    resp.setContentType("text/html;charset=UTF-8");
                    resp.getWriter().append(
                            getPageBody(params, getLocalizedMessage("auth.createapitoken.name.unique.fail"), false));
                    resp.getWriter().close();
                    return;
                }

                if (!tokenName.matches("[a-zA-Z0-9]+")) {
                    resp.setContentType("text/html;charset=UTF-8");
                    resp.getWriter().append(
                            getPageBody(params, getLocalizedMessage("auth.createapitoken.name.format.fail"), false));
                    resp.getWriter().close();
                    return;
                }
                try {
                    newApiToken = userRegistry.addUserApiToken(user, tokenName, tokenScope, checkedPasswordHash);
                } catch (IllegalArgumentException e) {
                    logger.debug("API token for user {} refused: {}", username, e.getMessage());
                    resp.setContentType("text/html;charset=UTF-8");
                    resp.getWriter()
                            .append(getPageBody(params, getLocalizedMessage("auth.createapitoken.limit.fail"), false));
                    resp.getWriter().close();
                    return;
                }
            } else {
                throw new AuthenticationException("User authentication is not managed by openHAB");
            }

            String resultMessage = getLocalizedMessage("auth.createapitoken.success") + "<br /><br /><code>"
                    + newApiToken + "</code>";
            resultMessage += "<br /><br /><small>" + getLocalizedMessage("auth.createapitoken.success.footer")
                    + "</small>";
            resp.setContentType("text/html;charset=UTF-8");
            resp.getWriter().append(getResultPageBody(params, resultMessage));
            resp.getWriter().close();
        } catch (AuthenticationException e) {
            processFailedLogin(resp, req.getRemoteAddr(), params, e.getMessage());
        }
    }

    @Override
    protected String getPageBody(Map<String, String[]> params, String message, boolean hideForm) {
        String responseBody = getPageTemplate().replace("{form_fields}", getFormFields(params));
        String buttonLabel = getLocalizedMessage("auth.button.createapitoken");
        responseBody = responseBody.replace("{message}", message);
        responseBody = responseBody.replace("{formAction}", "/createApiToken");
        responseBody = responseBody.replace("{formClass}", hideForm ? "hide" : "show");
        responseBody = responseBody.replace("{repeatPasswordFieldType}", "hidden");
        responseBody = responseBody.replace("{newPasswordFieldType}", "hidden");
        responseBody = responseBody.replace("{tokenNameFieldType}", "text");
        // hide the token_scope field as we currently do not support token scopes
        responseBody = responseBody.replace("{tokenScopeFieldType}", "hidden");
        responseBody = responseBody.replace("{buttonLabel}", buttonLabel);
        responseBody = responseBody.replace("{resultClass}", "");
        return responseBody;
    }

    protected String getResultPageBody(Map<String, String[]> params, String message) {
        String responseBody = getPageTemplate().replace("{form_fields}", "");
        responseBody = responseBody.replace("{message}", message);
        responseBody = responseBody.replace("{formAction}", "/createApiToken");
        responseBody = responseBody.replace("{formClass}", "hide");
        responseBody = responseBody.replace("{repeatPasswordFieldType}", "hidden");
        responseBody = responseBody.replace("{newPasswordFieldType}", "hidden");
        responseBody = responseBody.replace("{tokenNameFieldType}", "text");
        // hide the token_scope field as we currently do not support token scopes
        responseBody = responseBody.replace("{tokenScopeFieldType}", "hidden");
        responseBody = responseBody.replace("{resultClass}", "Password");
        return responseBody;
    }

    @Override
    protected String getFormFields(Map<String, String[]> params) {
        String hiddenFormFields = "";
        String csrfToken = csrfTokens.create();
        hiddenFormFields += "<input type=\"hidden\" name=\"csrf_token\" value=\"" + csrfToken + "\">";

        return hiddenFormFields;
    }
}
