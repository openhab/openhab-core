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

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Filter;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link RESTApplicationImpl}.
 *
 * @author Holger Friedrich - Initial contribution
 */
@NonNullByDefault
public class RESTApplicationImplTest {

    private static final String IGNORED_RESOURCE_WARNING = "A provider org.openhab.core.io.rest.internal.resources.RootResource registered in SERVER runtime "
            + RESTApplicationImpl.NO_PROVIDER_INTERFACE_MESSAGE
            + ". Due to constraint configuration problems the provider org.openhab.core.io.rest.internal.resources.RootResource will be ignored. ";
    private static final String OTHER_WARNING = "A provider com.example.ClientFilter registered in SERVER runtime is constrained (via @ConstrainedTo) to CLIENT runtime.";

    private final Logger jerseyProvidersLogger = Logger.getLogger(RESTApplicationImpl.JERSEY_PROVIDERS_LOGGER);
    private final List<@Nullable String> published = new ArrayList<>();
    private final Handler handler = new Handler() {
        @Override
        public void publish(@Nullable LogRecord logRecord) {
            if (logRecord != null) {
                published.add(logRecord.getMessage());
            }
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };

    @BeforeEach
    public void setUp() {
        jerseyProvidersLogger.setUseParentHandlers(false);
        jerseyProvidersLogger.addHandler(handler);
    }

    @AfterEach
    public void tearDown() {
        jerseyProvidersLogger.removeHandler(handler);
        jerseyProvidersLogger.setUseParentHandlers(true);
        jerseyProvidersLogger.setFilter(null);
    }

    @Test
    public void dropsWarningAboutResourceWithoutProviderInterface() {
        new RESTApplicationImpl();

        jerseyProvidersLogger.warning(IGNORED_RESOURCE_WARNING);

        assertEquals(List.of(), published);
    }

    @Test
    public void keepsOtherWarnings() {
        new RESTApplicationImpl();

        jerseyProvidersLogger.warning(OTHER_WARNING);

        assertEquals(List.of(OTHER_WARNING), published);
    }

    @Test
    public void keepsFilterThatWasSetBefore() {
        jerseyProvidersLogger.setFilter(logRecord -> !OTHER_WARNING.equals(logRecord.getMessage()));
        new RESTApplicationImpl();

        jerseyProvidersLogger.warning(OTHER_WARNING);
        jerseyProvidersLogger.warning(IGNORED_RESOURCE_WARNING);
        jerseyProvidersLogger.warning("something else");

        assertEquals(List.of("something else"), published);
    }

    @Test
    public void deactivationRestoresFilter() {
        Filter filterBefore = logRecord -> true;
        jerseyProvidersLogger.setFilter(filterBefore);
        RESTApplicationImpl application = new RESTApplicationImpl();

        application.deactivate();
        jerseyProvidersLogger.warning(IGNORED_RESOURCE_WARNING);

        assertSame(filterBefore, jerseyProvidersLogger.getFilter());
        assertEquals(List.of(IGNORED_RESOURCE_WARNING), published);
    }
}
