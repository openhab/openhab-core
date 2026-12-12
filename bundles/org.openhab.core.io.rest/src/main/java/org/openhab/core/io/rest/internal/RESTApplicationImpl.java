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
package org.openhab.core.io.rest.internal;

import java.util.Map;
import java.util.logging.Filter;
import java.util.logging.Logger;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.io.rest.RESTConstants;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsApplicationBase;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsName;

import jakarta.ws.rs.core.Application;

/**
 * The JAX-RS application for the openHAB JAX-RS resources.
 *
 * @author Markus Rathgeb - Initial contribution
 * @author Holger Friedrich - Drop the Jersey warning about resources without a provider interface
 */
@Component(service = Application.class, immediate = true)
@JakartarsName(RESTConstants.JAX_RS_NAME)
@JakartarsApplicationBase("rest")
@NonNullByDefault
public class RESTApplicationImpl extends Application {

    // Name of org.glassfish.jersey.internal.inject.Providers, kept as a string to avoid a Jersey import.
    static final String JERSEY_PROVIDERS_LOGGER = "org.glassfish.jersey.internal.inject.Providers";
    static final String NO_PROVIDER_INTERFACE_MESSAGE = "does not implement any provider interfaces applicable in the SERVER runtime";

    // The LogManager holds loggers only weakly, this reference keeps the logger and with it the filter.
    private final Logger jerseyProvidersLogger = Logger.getLogger(JERSEY_PROVIDERS_LOGGER);
    private final @Nullable Filter originalFilter;
    private final Filter filter;

    /**
     * Jersey warns that a provider "will be ignored" for every resource that the whiteboard registers as an instance,
     * which are all singleton resource services, and for two servlet integration classes that the whiteboard registers
     * itself. All of them work, so the warning is dropped.
     * <p>
     * Jersey logs through java.util.logging. A filter is used instead of a level, because Pax Logging overwrites the
     * java.util.logging levels whenever its configuration is applied.
     * <p>
     * The whiteboard also builds its implicit default application, which logs the warning for the servlet integration
     * classes. To have the filter in place for every build, this component is immediate and its bundle starts before
     * the whiteboard and stops after it, see the start level in the openhab-core-base feature.
     */
    @Activate
    public RESTApplicationImpl() {
        final Filter originalFilter = jerseyProvidersLogger.getFilter();
        this.originalFilter = originalFilter;
        filter = logRecord -> {
            final String message = logRecord.getMessage();
            if (message != null && message.contains(NO_PROVIDER_INTERFACE_MESSAGE)) {
                return false;
            }
            return originalFilter == null || originalFilter.isLoggable(logRecord);
        };
        jerseyProvidersLogger.setFilter(filter);
    }

    @Deactivate
    protected void deactivate() {
        if (filter.equals(jerseyProvidersLogger.getFilter())) {
            jerseyProvidersLogger.setFilter(originalFilter);
        }
    }

    @Override
    @NonNullByDefault({})
    public Map<String, Object> getProperties() {
        // Do not let Jersey publish a WADL (application.wadl), the API is described by OpenAPI instead.
        // Key of org.glassfish.jersey.server.ServerProperties.WADL_FEATURE_DISABLE, kept as a string to avoid a Jersey
        // import.
        return Map.of("jersey.config.server.wadl.disableWadl", true);
    }
}
