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

import java.io.IOException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.auth.AuthenticationException;
import org.openhab.core.auth.Role;
import org.openhab.core.io.rest.auth.AuthFilter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.SecurityContext;

/**
 * Lets the servlets of this bundle require the user role in the same way as the REST API, whose {@link AuthFilter}
 * does not run for them.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class ServletAuthorization {

    private final Logger logger = LoggerFactory.getLogger(ServletAuthorization.class);

    private final AuthFilter authFilter;

    /**
     * @param authFilter the filter of the REST API
     */
    public ServletAuthorization(AuthFilter authFilter) {
        this.authFilter = authFilter;
    }

    /**
     * Checks whether a request has the user or the administrator role, from its credentials or from the implicit user
     * role. Besides the headers accepted by the REST API, the token may be passed in the "accessToken" query
     * parameter, as for WebSockets, because browsers load these servlets in elements that cannot send headers.
     *
     * @param request the request to check
     * @return true if the request may read what the user role may read through the REST API
     */
    public boolean hasUserRole(HttpServletRequest request) {
        try {
            SecurityContext securityContext = authFilter.getSecurityContext(request, true);
            return securityContext != null
                    && (securityContext.isUserInRole(Role.USER) || securityContext.isUserInRole(Role.ADMIN));
        } catch (AuthenticationException | IOException | IllegalArgumentException e) {
            // Basic credentials that are not valid Base64 cause an IllegalArgumentException
            logger.debug("Refusing request from {} with invalid credentials: {}", request.getRemoteAddr(),
                    e.getMessage());
            return false;
        }
    }
}
