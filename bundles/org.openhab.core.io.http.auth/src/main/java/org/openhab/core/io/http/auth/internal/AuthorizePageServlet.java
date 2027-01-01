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
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.http.HttpStatus;
import org.openhab.core.auth.AuthenticatedUser;
import org.openhab.core.auth.AuthenticationException;
import org.openhab.core.auth.AuthenticationProvider;
import org.openhab.core.auth.LoginLimiter;
import org.openhab.core.auth.PendingToken;
import org.openhab.core.auth.Role;
import org.openhab.core.auth.User;
import org.openhab.core.auth.UserRegistry;
import org.openhab.core.auth.UserSession;
import org.openhab.core.i18n.LocaleProvider;
import org.openhab.core.io.rest.auth.AuthFilter;
import org.openhab.core.util.StringUtils;
import org.osgi.framework.BundleContext;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.servlet.whiteboard.propertytypes.HttpWhiteboardServletName;
import org.osgi.service.servlet.whiteboard.propertytypes.HttpWhiteboardServletPattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.servlet.Servlet;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.ws.rs.core.HttpHeaders;

/**
 * A servlet serving the authorization page part of the OAuth2 authorization code flow.
 *
 * The page can register the first administrator account when the {@link UserRegistry} allows a first sign-up, and
 * authenticates the user otherwise. It also presents the scope that is about to be granted to the client, so the user
 * can review what kind of access is being authorized. If successful, it redirects the client back to the URI which was
 * specified and creates an authorization code stored for later in the user's profile.
 *
 * A redirect URI on another origin than the one serving this page (e.g. an AI assistant's OAuth callback) is shown
 * prominently, and the user has to type its host name before signing in, so a code is never handed to an external
 * site the user didn't knowingly pick.
 *
 * When the page is opened under a host name that is not trusted as a name of this server, the user has to type that
 * name as well. A web site can make one of its own names lead to this server, and signing in under such a name would
 * let that site's pages act as the user. The name becomes trusted for requests without credentials only when an
 * administrator confirms it this way.
 *
 * @author Yannick Schaus - initial contribution
 * @author Dan Cunningham - Length limits on stored request values, single first administrator sign-up
 * @author Dan Cunningham - Confirmation of host names that are not trusted yet
 *
 */
@NonNullByDefault
@Component(immediate = true, service = Servlet.class, configurationPid = "org.openhab.restauth")
@HttpWhiteboardServletName(AuthorizePageServlet.SERVLET_PATH)
@HttpWhiteboardServletPattern(AuthorizePageServlet.SERVLET_PATH + "/*")
public class AuthorizePageServlet extends AbstractAuthPageServlet {

    public static final String SERVLET_PATH = "/auth";

    static final String CONFIG_ALLOW_EXTERNAL_SITES = "allowExternalSites";
    static final String CONFIRM_HOST_PARAM = "confirm_host";
    static final String CONFIRM_SERVER_HOST_PARAM = "confirm_server_host";

    // The code challenge is kept in the user's record until the code is exchanged, so its length is limited.
    static final int MAX_CODE_CHALLENGE_LENGTH = 128;

    @Serial
    private static final long serialVersionUID = 5340598701104679843L;

    private static final String X_FORWARDED_PROTO = "X-Forwarded-Proto";
    private static final String X_FORWARDED_HOST = "X-Forwarded-Host";

    // set by the servlet to show the host confirmation fields, never taken from the request
    private static final String EXTERNAL_HOST_PARAM = "external_host";
    private static final String SERVER_HOST_PARAM = "server_host";

    private final Logger logger = LoggerFactory.getLogger(AuthorizePageServlet.class);

    private final AuthFilter authFilter;

    private volatile boolean allowExternalSites = true;

    @Activate
    public AuthorizePageServlet(BundleContext bundleContext, @Reference UserRegistry userRegistry,
            @Reference AuthenticationProvider authProvider, @Reference LocaleProvider localeProvider,
            @Reference LoginLimiter loginLimiter, @Reference AuthFilter authFilter,
            @Nullable Map<String, Object> config) {
        super(bundleContext, userRegistry, authProvider, localeProvider, loginLimiter);
        this.authFilter = authFilter;
        modified(config);
    }

    @Modified
    protected void modified(@Nullable Map<String, Object> config) {
        Object value = config != null ? config.get(CONFIG_ALLOW_EXTERNAL_SITES) : null;
        allowExternalSites = value == null || Boolean.parseBoolean(value.toString());
    }

    @Override
    @NonNullByDefault({})
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        Map<String, String[]> params = pageParams(req);
        denyFraming(resp);

        try {
            validateAuthorizationRequest(params);
            String redirectUri = params.get("redirect_uri")[0];
            String scope = escape(params.get("scope")[0]);
            String clientId = escape(params.get("client_id")[0]);

            @Nullable
            String externalHost = externalHost(req, redirectUri);
            @Nullable
            String serverHost = serverHost(req);
            String message;
            boolean hideForm = false;
            if (externalHost != null && isSignupMode()) {
                message = getLocalizedMessage("auth.redirect.signup.required");
                hideForm = true;
            } else if (externalHost != null) {
                params.put(EXTERNAL_HOST_PARAM, new String[] { externalHost });
                message = externalPrompt(externalHost, redirectUri);
            } else if (isSignupMode()) {
                message = getLocalizedMessage("auth.createaccount.prompt");
            } else if (serverHost == null) {
                message = String.format(getLocalizedMessage("auth.login.prompt"), scope, clientId);
            } else {
                message = "";
            }
            if (serverHost != null) {
                params.put(SERVER_HOST_PARAM, new String[] { serverHost });
                message += serverHostPrompt(serverHost);
            }
            resp.setContentType("text/html;charset=UTF-8");
            resp.getWriter().append(getPageBody(params, message, hideForm));
            resp.getWriter().close();
        } catch (Exception e) {
            resp.setContentType("text/plain;charset=UTF-8");
            resp.getWriter().append(e.getMessage());
            resp.getWriter().close();
        }
    }

    @Override
    @NonNullByDefault({})
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        Map<String, String[]> params = pageParams(req);
        denyFraming(resp);
        try {
            // The authorization request is validated before the login is even looked at: a failing login renders
            // the page again from these very parameters, and an exception thrown while doing so could no longer be
            // handled below - it would escape as an HTTP 500 instead of the login page.
            validateAuthorizationRequest(params);
            String baseRedirectUri = params.get("redirect_uri")[0];
            @Nullable
            String externalHost = externalHost(req, baseRedirectUri);
            if (externalHost != null) {
                // the first account has to be created in openHAB itself, not handed to an external site
                if (isSignupMode()) {
                    throw new IllegalArgumentException("access_denied");
                }
                // set before any failure below, so a retry page still asks for the site name
                params.put(EXTERNAL_HOST_PARAM, new String[] { externalHost });
            }
            @Nullable
            String serverHost = serverHost(req);
            if (serverHost != null) {
                params.put(SERVER_HOST_PARAM, new String[] { serverHost });
            }
            if (!params.containsKey("csrf_token") || !csrfTokens.isValid(params.get("csrf_token")[0])) {
                throw new AuthenticationException("CSRF check failed");
            }
            String csrfToken = params.get("csrf_token")[0];
            if (externalHost != null && !isConfirmed(params, CONFIRM_HOST_PARAM, externalHost)) {
                logger.warn("Site name confirmation for {} failed from {}", externalHost, req.getRemoteAddr());
                refuseConfirmation(resp, params, csrfToken, "auth.redirect.confirm.fail");
                return;
            }
            if (serverHost != null && !isConfirmed(params, CONFIRM_SERVER_HOST_PARAM, serverHost)) {
                logger.warn("Host name confirmation for {} failed from {}", serverHost, req.getRemoteAddr());
                refuseConfirmation(resp, params, csrfToken, "auth.login.prompt.host.fail");
                return;
            }

            if (!params.containsKey("username")) {
                throw new AuthenticationException("no username");
            }
            if (!params.containsKey("password")) {
                throw new AuthenticationException("no password");
            }

            String clientId = params.get("client_id")[0];
            String scope = params.get("scope")[0];
            @Nullable
            String codeChallenge = params.containsKey("code_challenge") ? params.get("code_challenge")[0] : null;
            @Nullable
            String codeChallengeMethod = params.containsKey("code_challenge_method")
                    ? params.get("code_challenge_method")[0]
                    : null;

            if (!csrfTokens.use(csrfToken)) {
                throw new AuthenticationException("CSRF check failed");
            }

            String username = params.get("username")[0];
            String password = params.get("password")[0];
            String checkedPasswordHash = storedPasswordHash(username);

            User user;
            if (isSignupMode()) {
                // Create a first administrator account with the supplied credentials

                // first verify the password confirmation and bail out if necessary
                if (!params.containsKey("password_repeat") || !password.equals(params.get("password_repeat")[0])) {
                    resp.setContentType("text/html;charset=UTF-8");
                    resp.getWriter()
                            .append(getPageBody(params, getLocalizedMessage("auth.password.confirm.fail"), false));
                    resp.getWriter().close();
                    return;
                }

                user = registerFirstUser(username, password);
                checkedPasswordHash = storedPasswordHash(username);
            } else {
                user = login(req.getRemoteAddr(), username, password);
            }

            if (serverHost != null) {
                authFilter.learnHostName(serverHost, user);
            }
            if (externalHost != null) {
                logger.info("User {} granted access to the external site {}", user.getName(), baseRedirectUri);
            }

            String authorizationCode = UUID.randomUUID().toString().replace("-", "");

            if (user instanceof AuthenticatedUser authenticatedUser) {
                PendingToken pendingToken = new PendingToken(authorizationCode, clientId, baseRedirectUri, scope,
                        codeChallenge, codeChallengeMethod);
                if (!userRegistry.setPendingToken(authenticatedUser, pendingToken, checkedPasswordHash)) {
                    throw new AuthenticationException("The password of user " + user.getName()
                            + " was changed, or the user removed, in the meantime");
                }
            }

            String state = params.containsKey("state") ? params.get("state")[0] : null;
            String location = getRedirectUri(baseRedirectUri, authorizationCode, null, state);
            if (externalHost != null) {
                // The login page's CSP has "form-action 'self'", so the browser won't follow a redirect from this
                // form to another site. Send it there from a new page instead.
                resp.setHeader("Cache-Control", "no-store");
                resp.setContentType("text/html;charset=UTF-8");
                resp.getWriter().append(getContinuePage(externalHost, location));
                resp.getWriter().close();
            } else {
                resp.addHeader(HttpHeaders.LOCATION, location);
                resp.setStatus(HttpStatus.MOVED_TEMPORARILY_302);
            }
        } catch (AuthenticationException e) {
            processFailedLogin(resp, req.getRemoteAddr(), params, e.getMessage());
        } catch (IllegalArgumentException e) {
            @Nullable
            String baseRedirectUri = params.containsKey("redirect_uri") ? params.get("redirect_uri")[0] : null;
            @Nullable
            String state = params.containsKey("state") ? params.get("state")[0] : null;
            if (baseRedirectUri != null && isSafeRedirectUri(req, baseRedirectUri)) {
                resp.addHeader(HttpHeaders.LOCATION, getRedirectUri(baseRedirectUri, null, e.getMessage(), state));
                resp.setStatus(HttpStatus.MOVED_TEMPORARILY_302);
            } else {
                resp.setContentType("text/plain;charset=UTF-8");
                resp.getWriter().append(e.getMessage());
                resp.getWriter().close();
            }
        }
    }

    @Override
    protected String getPageBody(Map<String, String[]> params, String message, boolean hideForm) {
        return renderPage(getPageTemplate(), message, getFormFields(params), hideForm);
    }

    private String getContinuePage(String host, String location) {
        String url = escape(location);
        String template = getPageTemplate().replace("</head>",
                "<meta http-equiv=\"refresh\" content=\"0;url=" + url + "\">\n</head>");
        String message = String.format(getLocalizedMessage("auth.redirect.continue"),
                "<a href=\"" + url + "\">" + escape(host) + "</a>");
        return renderPage(template, message, "", true);
    }

    private String renderPage(String template, String message, String formFields, boolean hideForm) {
        String responseBody = template.replace("{form_fields}", formFields);
        String repeatPasswordFieldType = isSignupMode() ? "password" : "hidden";
        String buttonLabel = getLocalizedMessage(isSignupMode() ? "auth.button.createaccount" : "auth.button.signin");
        responseBody = responseBody.replace("{message}", message);
        responseBody = responseBody.replace("{formAction}", "/auth");
        responseBody = responseBody.replace("{formClass}", hideForm ? "hide" : "show");
        responseBody = responseBody.replace("{repeatPasswordFieldType}", repeatPasswordFieldType);
        responseBody = responseBody.replace("{newPasswordFieldType}", "hidden");
        responseBody = responseBody.replace("{tokenNameFieldType}", "hidden");
        responseBody = responseBody.replace("{tokenScopeFieldType}", "hidden");
        responseBody = responseBody.replace("{buttonLabel}", buttonLabel);
        responseBody = responseBody.replace("{resultClass}", "");
        return responseBody;
    }

    @Override
    protected String getFormFields(Map<String, String[]> params) {
        String hiddenFormFields = "";

        if (!params.containsKey("redirect_uri")) {
            throw new IllegalArgumentException("invalid_request");
        }
        if (!params.containsKey("response_type")) {
            throw new IllegalArgumentException("unsupported_response_type");
        }
        if (!params.containsKey("client_id")) {
            throw new IllegalArgumentException("unauthorized_client");
        }
        if (!params.containsKey("scope")) {
            throw new IllegalArgumentException("invalid_scope");
        }
        String csrfToken = csrfTokens.create();
        String redirectUri = params.get("redirect_uri")[0];
        String responseType = params.get("response_type")[0];
        String clientId = params.get("client_id")[0];
        String scope = params.get("scope")[0];
        String state = params.containsKey("state") ? params.get("state")[0] : null;
        String codeChallenge = params.containsKey("code_challenge") ? params.get("code_challenge")[0] : null;
        String codeChallengeMethod = params.containsKey("code_challenge_method")
                ? params.get("code_challenge_method")[0]
                : null;
        // No validation takes place here: doGet and doPost reject an invalid authorization request before the page
        // is rendered, and throwing from this method would escape its callers as an HTTP 500. Every value below is
        // HTML-escaped, so reflecting it is safe in any case.
        hiddenFormFields += hiddenInput("csrf_token", csrfToken);
        hiddenFormFields += hiddenInput("redirect_uri", redirectUri);
        hiddenFormFields += hiddenInput("response_type", responseType);
        hiddenFormFields += hiddenInput("client_id", clientId);
        hiddenFormFields += hiddenInput("scope", scope);
        if (state != null) {
            hiddenFormFields += hiddenInput("state", state);
        }
        hiddenFormFields += hiddenInput("code_challenge", codeChallenge);
        hiddenFormFields += hiddenInput("code_challenge_method", codeChallengeMethod);
        String @Nullable [] externalHost = params.get(EXTERNAL_HOST_PARAM);
        if (externalHost != null) {
            hiddenFormFields += confirmationField(CONFIRM_HOST_PARAM, externalHost[0]);
        }
        String @Nullable [] serverHost = params.get(SERVER_HOST_PARAM);
        if (serverHost != null) {
            hiddenFormFields += confirmationField(CONFIRM_SERVER_HOST_PARAM, serverHost[0]);
        }

        return hiddenFormFields;
    }

    private String confirmationField(String name, String host) {
        // never prefilled: the user has to type it
        return "<div><input class=\"field confirm\" type=\"text\" name=\"" + name + "\" placeholder=\""
                + escape(String.format(getLocalizedMessage("auth.placeholder.confirmhost"), host))
                + "\" autocomplete=\"off\" autocapitalize=\"none\" spellcheck=\"false\" required></div>";
    }

    @Override
    protected String getFailedLoginMessage(Map<String, String[]> params) {
        String message = super.getFailedLoginMessage(params);
        String prompts = confirmationPrompts(params);
        return prompts.isEmpty() ? message : message + " " + prompts;
    }

    private String confirmationPrompts(Map<String, String[]> params) {
        String prompts = "";
        String @Nullable [] externalHost = params.get(EXTERNAL_HOST_PARAM);
        String @Nullable [] redirectUri = params.get("redirect_uri");
        if (externalHost != null && redirectUri != null) {
            prompts += externalPrompt(externalHost[0], redirectUri[0]);
        }
        String @Nullable [] serverHost = params.get(SERVER_HOST_PARAM);
        if (serverHost != null) {
            prompts += serverHostPrompt(serverHost[0]);
        }
        return prompts;
    }

    private static boolean isConfirmed(Map<String, String[]> params, String param, String host) {
        String @Nullable [] typedHost = params.get(param);
        return typedHost != null && host.equalsIgnoreCase(typedHost[0].strip());
    }

    /**
     * Shows the page again with an error, when a typed name does not match.
     */
    private void refuseConfirmation(HttpServletResponse resp, Map<String, String[]> params, String csrfToken,
            String messageKey) throws IOException {
        csrfTokens.use(csrfToken);
        String message = "<div class=\"error\">" + getLocalizedMessage(messageKey) + "</div>"
                + confirmationPrompts(params);
        resp.setContentType("text/html;charset=UTF-8");
        resp.getWriter().append(getPageBody(params, message, false));
        resp.getWriter().close();
    }

    private String serverHostPrompt(String host) {
        return "<div class=\"site\">" + escape(host) + "</div>" + getLocalizedMessage("auth.login.prompt.host")
                + "<div class=\"warning\">" + getLocalizedMessage("auth.login.prompt.host.warning") + "</div>"
                + getLocalizedMessage("auth.login.prompt.host.confirm");
    }

    private String externalPrompt(String host, String redirectUri) {
        return "<div class=\"site\">" + escape(host) + "</div>" + getLocalizedMessage("auth.login.prompt.external")
                + "<div class=\"warning\">" + getLocalizedMessage("auth.login.prompt.external.warning") + "</div>"
                + "<div class=\"uri\">"
                + String.format(getLocalizedMessage("auth.login.prompt.external.uri"), escape(redirectUri)) + "</div>"
                + getLocalizedMessage("auth.login.prompt.external.confirm");
    }

    // braces too, so a value can't contain a page placeholder like {message}
    private static String escape(String value) {
        return StringUtils.escapeXml(value).replace("{", "&#123;").replace("}", "&#125;");
    }

    private static Map<String, String[]> pageParams(HttpServletRequest req) {
        Map<String, String[]> params = new HashMap<>(req.getParameterMap());
        params.remove(EXTERNAL_HOST_PARAM);
        params.remove(SERVER_HOST_PARAM);
        return params;
    }

    private static void denyFraming(HttpServletResponse resp) {
        resp.setHeader("X-Frame-Options", "DENY");
        resp.setHeader("Content-Security-Policy", "frame-ancestors 'none'");
    }

    /**
     * Returns the host the user has to confirm when the redirect URI is on another origin, or null when it's on the
     * origin serving this page.
     *
     * @throws IllegalArgumentException if the redirect URI is on another origin and can't be used
     */
    @Nullable
    String externalHost(HttpServletRequest req, String redirectUri) {
        if (isSafeRedirectUri(req, redirectUri)) {
            return null;
        }
        if (allowExternalSites) {
            @Nullable
            String host = allowedExternalHost(redirectUri);
            if (host != null) {
                return host;
            }
        }
        throw new IllegalArgumentException("unauthorized_client");
    }

    /**
     * Returns the lower-cased host of an external redirect URI, or null if it can't be used: it has to be https (or
     * http to the local machine), without user info or fragment. {@link URI} has no host for non-ASCII names, so
     * those are rejected and the host shown to the user can't hide look-alike characters.
     */
    static @Nullable String allowedExternalHost(String redirectUri) {
        if (redirectUri.length() > UserSession.MAX_REDIRECT_URI_LENGTH) {
            return null;
        }
        try {
            URI uri = new URI(redirectUri);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null || uri.getUserInfo() != null || uri.getFragment() != null) {
                return null;
            }
            host = host.toLowerCase(Locale.ROOT);
            if ("https".equalsIgnoreCase(scheme) || ("http".equalsIgnoreCase(scheme) && isLoopback(host))) {
                return host;
            }
            return null;
        } catch (URISyntaxException e) {
            return null;
        }
    }

    private static boolean isLoopback(String host) {
        return "localhost".equals(host) || "[::1]".equals(host) || "[0:0:0:0:0:0:0:1]".equals(host)
                || host.matches("127\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}");
    }

    private String hiddenInput(String name, @Nullable String value) {
        return value == null ? "" : "<input type=\"hidden\" name=\"" + name + "\" value=\"" + escape(value) + "\">";
    }

    private String getRedirectUri(String baseRedirectUri, @Nullable String authorizationCode, @Nullable String error,
            @Nullable String state) {
        String redirectUri = baseRedirectUri;
        String separator = baseRedirectUri.contains("?") ? "&" : "?";

        if (authorizationCode != null) {
            redirectUri += separator + "code=" + URLEncoder.encode(authorizationCode, StandardCharsets.UTF_8);
            separator = "&";
        } else if (error != null) {
            redirectUri += separator + "error=" + URLEncoder.encode(error, StandardCharsets.UTF_8);
            separator = "&";
        }

        if (state != null) {
            redirectUri += separator + "state=" + URLEncoder.encode(state, StandardCharsets.UTF_8);
        }

        return redirectUri;
    }

    static void validateAuthorizationRequest(Map<String, String[]> params) {
        if (!params.containsKey("redirect_uri")) {
            throw new IllegalArgumentException("invalid_request");
        }
        if (!params.containsKey("response_type")) {
            throw new IllegalArgumentException("unsupported_response_type");
        }
        if (!params.containsKey("client_id")) {
            throw new IllegalArgumentException("unauthorized_client");
        }
        String @Nullable [] scope = params.get("scope");
        if (scope == null || scope[0].length() > UserSession.MAX_SCOPE_LENGTH) {
            throw new IllegalArgumentException("invalid_scope");
        }

        @Nullable
        String codeChallenge = params.containsKey("code_challenge") ? params.get("code_challenge")[0] : null;
        @Nullable
        String codeChallengeMethod = params.containsKey("code_challenge_method")
                ? params.get("code_challenge_method")[0]
                : null;
        validateAuthorizationRequest(params.get("redirect_uri")[0], params.get("client_id")[0],
                params.get("response_type")[0], codeChallenge, codeChallengeMethod);
    }

    static void validateAuthorizationRequest(String redirectUri, String clientId, String responseType,
            @Nullable String codeChallenge, @Nullable String codeChallengeMethod) {
        if (!"code".equals(responseType)) {
            throw new IllegalArgumentException("unsupported_response_type");
        }
        if (!clientId.equals(redirectUri)) {
            throw new IllegalArgumentException("unauthorized_client");
        }
        if (codeChallenge == null || codeChallenge.length() > MAX_CODE_CHALLENGE_LENGTH
                || !"S256".equals(codeChallengeMethod)) {
            throw new IllegalArgumentException("invalid_request");
        }
    }

    /**
     * Checks that the {@code redirect_uri} points back to the same origin (scheme, host and port) the browser used to
     * reach this servlet. Since clients aren't pre-registered (the {@code client_id} is required to equal the
     * {@code redirect_uri}), this is the only origin trusted without the user confirming it, and it prevents an
     * attacker from supplying an arbitrary {@code redirect_uri} to have the authorization code (or an error message)
     * silently delivered to a site they control. An overlong {@code redirect_uri} is never accepted, whatever its
     * origin.
     */
    static boolean isSafeRedirectUri(HttpServletRequest req, String redirectUri) {
        if (redirectUri.length() > UserSession.MAX_REDIRECT_URI_LENGTH) {
            return false;
        }
        try {
            URI uri = new URI(redirectUri);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null || uri.getUserInfo() != null || uri.getFragment() != null) {
                return false;
            }
            @Nullable
            String forwardedProto = firstHeaderValue(req, X_FORWARDED_PROTO);
            @Nullable
            String forwardedHost = firstHeaderValue(req, X_FORWARDED_HOST);
            if (forwardedProto == null && forwardedHost == null) {
                return scheme.equalsIgnoreCase(req.getScheme()) && host.equalsIgnoreCase(req.getServerName())
                        && effectivePort(uri) == req.getServerPort();
            }

            // Safe to trust: a page can't make the browser send these headers.
            String originHost = forwardedHost != null ? forwardedHost : req.getHeader(HttpHeaders.HOST);
            if (originHost == null) {
                return false;
            }
            URI origin = new URI((forwardedProto != null ? forwardedProto : req.getScheme()) + "://" + originHost);
            return scheme.equalsIgnoreCase(origin.getScheme()) && host.equalsIgnoreCase(origin.getHost())
                    && effectivePort(uri) == effectivePort(origin);
        } catch (URISyntaxException e) {
            return false;
        }
    }

    private static int effectivePort(URI uri) {
        int port = uri.getPort();
        return port != -1 ? port : ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80);
    }

    private static @Nullable String firstHeaderValue(HttpServletRequest req, String name) {
        String value = req.getHeader(name);
        if (value == null) {
            return null;
        }
        // the first proxy's value is the browser's
        int comma = value.indexOf(',');
        value = (comma >= 0 ? value.substring(0, comma) : value).trim();
        return value.isEmpty() ? null : value;
    }

    /**
     * Returns the host name of the request that the user has to confirm, or null if the name is trusted already. The
     * first account is created without it.
     */
    private @Nullable String serverHost(HttpServletRequest req) {
        return isSignupMode() ? null : authFilter.getUntrustedHostName(req);
    }

    private boolean isSignupMode() {
        return userRegistry.isFirstUserSignupAllowed();
    }

    private synchronized User registerFirstUser(String username, String password) throws AuthenticationException {
        // Checked again under the lock, so two sign-ups sent at once cannot both create an administrator.
        if (!isSignupMode()) {
            throw new AuthenticationException("The first user account has already been created");
        }
        User user = userRegistry.register(username, password, Set.of(Role.ADMIN));
        logger.info("First user account created: {}", username);
        return user;
    }
}
