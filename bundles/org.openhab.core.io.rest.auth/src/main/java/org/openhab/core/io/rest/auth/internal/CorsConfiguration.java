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
package org.openhab.core.io.rest.auth.internal;

import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Modified;

/**
 * Holds whether CORS is enabled for the REST API. The setting belongs to the CORS filter of the REST API; this
 * component follows its changes, so that requests do not have to read it.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
@Component(service = CorsConfiguration.class, configurationPid = CorsConfiguration.CONFIG_PID)
public class CorsConfiguration {

    static final String CONFIG_PID = "org.openhab.cors";
    static final String CONFIG_ENABLE = "enable";

    private volatile boolean enabled;

    @Activate
    public CorsConfiguration(Map<String, Object> config) {
        modified(config);
    }

    @Modified
    protected void modified(Map<String, Object> config) {
        enabled = "true".equalsIgnoreCase(String.valueOf(config.get(CONFIG_ENABLE)));
    }

    /**
     * Tells whether the REST API lets pages of other sites use it.
     *
     * @return true if CORS is enabled
     */
    public boolean isEnabled() {
        return enabled;
    }
}
