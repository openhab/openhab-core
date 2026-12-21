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

import java.io.EOFException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Filter;
import java.util.logging.Handler;
import java.util.logging.Level;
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
    private static final String WRITE_ERROR = "An I/O error has occurred while writing a response message entity to the container output stream.";

    private final Logger jerseyProvidersLogger = Logger.getLogger(RESTApplicationImpl.JERSEY_PROVIDERS_LOGGER);
    private final Logger jerseyResponderLogger = Logger.getLogger(RESTApplicationImpl.JERSEY_RESPONDER_LOGGER);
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
        for (Logger logger : List.of(jerseyProvidersLogger, jerseyResponderLogger)) {
            logger.setUseParentHandlers(false);
            logger.addHandler(handler);
        }
    }

    @AfterEach
    public void tearDown() {
        for (Logger logger : List.of(jerseyProvidersLogger, jerseyResponderLogger)) {
            logger.removeHandler(handler);
            logger.setUseParentHandlers(true);
            logger.setFilter(null);
        }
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

    @Test
    public void dropsWriteErrorWhenClientClosedConnection() {
        new RESTApplicationImpl();

        // Jersey wraps Jetty's EofException (an EOFException) in a MappableException
        jerseyResponderLogger.log(Level.SEVERE, WRITE_ERROR,
                new RuntimeException(new EOFException("java.io.IOException: Broken pipe")));
        jerseyResponderLogger.log(Level.SEVERE, WRITE_ERROR, new EOFException("Closed"));

        assertEquals(List.of(), published);
    }

    @Test
    public void keepsOtherWriteErrors() {
        new RESTApplicationImpl();

        jerseyResponderLogger.log(Level.SEVERE, WRITE_ERROR, new RuntimeException(new IOException("disk full")));
        jerseyResponderLogger.log(Level.SEVERE, "no exception");

        assertEquals(List.of(WRITE_ERROR, "no exception"), published);
    }

    @Test
    public void deactivationRestoresResponderFilter() {
        Filter filterBefore = logRecord -> true;
        jerseyResponderLogger.setFilter(filterBefore);
        RESTApplicationImpl application = new RESTApplicationImpl();

        application.deactivate();
        jerseyResponderLogger.log(Level.SEVERE, WRITE_ERROR, new EOFException("Closed"));

        assertSame(filterBefore, jerseyResponderLogger.getFilter());
        assertEquals(List.of(WRITE_ERROR), published);
    }
}
