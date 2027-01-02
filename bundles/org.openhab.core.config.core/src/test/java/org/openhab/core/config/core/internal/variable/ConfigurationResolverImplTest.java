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
package org.openhab.core.config.core.internal.variable;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.config.core.variable.VariableContext;
import org.openhab.core.config.core.variable.VariableResolutionException;
import org.openhab.core.config.core.variable.VariableResolutionException.Reason;
import org.openhab.core.config.core.variable.VariableResolver;
import org.osgi.framework.Constants;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * Tests for {@link ConfigurationResolverImpl}.
 *
 * @author Christopher Smith - Initial contribution
 */
@NonNullByDefault
public class ConfigurationResolverImplTest {

    private static final String TARGET = "binding:type:thing";

    private final ConfigurationResolverImpl configurationResolver = new ConfigurationResolverImpl();
    private final List<String> notifications = new CopyOnWriteArrayList<>();
    private final Consumer<String> listener = notifications::add;
    private final Map<VariableResolver, Map<String, Object>> registeredProperties = new IdentityHashMap<>();
    private long nextServiceId = 1;

    private static class MapResolver implements VariableResolver {
        private final String namespace;
        private final Map<String, String> values;
        private final List<VariableContext> contexts = new ArrayList<>();
        private final List<Runnable> changeListeners = new CopyOnWriteArrayList<>();

        MapResolver(String namespace, Map<String, String> values) {
            this.namespace = namespace;
            this.values = values;
        }

        @Override
        public String getNamespace() {
            return namespace;
        }

        @Override
        public String resolve(String expression, VariableContext context) {
            contexts.add(context);
            String value = values.get(expression);
            if (value == null) {
                throw new VariableResolutionException(Reason.NOT_FOUND, namespace, expression, context);
            }
            return value;
        }

        @Override
        public void addChangeListener(Runnable listener) {
            changeListeners.add(listener);
        }

        @Override
        public void removeChangeListener(Runnable listener) {
            changeListeners.remove(listener);
        }

        void fireChange() {
            changeListeners.forEach(Runnable::run);
        }
    }

    @BeforeEach
    public void setUp() {
        configurationResolver.addChangeListener(listener);
    }

    private Map<String, Object> properties(int ranking) {
        return Map.of(Constants.SERVICE_RANKING, ranking, Constants.SERVICE_ID, nextServiceId++);
    }

    private MapResolver register(String namespace, Map<String, String> values) {
        return register(namespace, values, 0);
    }

    private MapResolver register(String namespace, Map<String, String> values, int ranking) {
        MapResolver resolver = new MapResolver(namespace, values);
        Map<String, Object> properties = properties(ranking);
        registeredProperties.put(resolver, properties);
        configurationResolver.addVariableResolver(resolver, properties);
        return resolver;
    }

    private void unregister(VariableResolver resolver) {
        Map<String, Object> properties = registeredProperties.remove(resolver);
        assertNotNull(properties);
        configurationResolver.removeVariableResolver(resolver, properties);
    }

    private Configuration config(String key, @Nullable Object value) {
        Map<String, @Nullable Object> properties = new HashMap<>();
        properties.put(key, value);
        return new Configuration(properties);
    }

    @Test
    public void resolvesWholeValueReference() {
        register("SECRET", Map.of("pw", "s3cret"));

        Configuration resolved = configurationResolver.resolve(config("password", "${SECRET:pw}"), TARGET);

        assertEquals("s3cret", resolved.get("password"));
    }

    @Test
    public void resolvesPartialReferences() {
        register("ENV", Map.of("HOST", "example.org", "PORT", "8443"));

        Configuration resolved = configurationResolver.resolve(config("url", "https://${ENV:HOST}:${ENV:PORT}/api"),
                TARGET);

        assertEquals("https://example.org:8443/api", resolved.get("url"));
    }

    @Test
    public void resolvesListElements() {
        register("SECRET", Map.of("a", "first", "b", "second"));

        Configuration resolved = configurationResolver.resolve(config("list", List.of("${SECRET:a}", "x-${SECRET:b}")),
                TARGET);

        assertEquals(List.of("first", "x-second"), resolved.get("list"));
    }

    @Test
    public void keepsValuesWithoutReferences() {
        Map<String, @Nullable Object> properties = new HashMap<>();
        properties.put("text", "plain");
        properties.put("number", BigDecimal.TEN);
        properties.put("flag", Boolean.TRUE);
        properties.put("empty", null);

        Configuration resolved = configurationResolver.resolve(new Configuration(properties), TARGET);

        assertEquals(new Configuration(properties).getProperties(), resolved.getProperties());
    }

    @Test
    public void doesNotChangeRawConfiguration() {
        register("SECRET", Map.of("pw", "s3cret"));
        Configuration raw = config("password", "${SECRET:pw}");

        Configuration resolved = configurationResolver.resolve(raw, TARGET);

        assertNotSame(raw, resolved);
        assertEquals("${SECRET:pw}", raw.get("password"));
    }

    @Test
    public void keepsUnknownNamespaceLiteral() {
        register("SECRET", Map.of("pw", "s3cret"));

        Configuration resolved = configurationResolver.resolve(config("value", "${OTHER:pw} ${secret:pw}"), TARGET);

        assertEquals("${OTHER:pw} ${secret:pw}", resolved.get("value"));
    }

    @Test
    public void throwsNoResolverWhenNamespaceHasNoResolver() {
        VariableResolutionException e = assertThrows(VariableResolutionException.class,
                () -> configurationResolver.resolve(config("password", "${SECRET:pw}"), TARGET));

        assertEquals(Reason.NO_RESOLVER, e.getReason());
        assertEquals("SECRET", e.getNamespace());
        assertEquals("${SECRET:pw}", e.getReference());
        assertEquals(TARGET, e.getTargetUID());
        assertEquals("password", e.getParameterName());
    }

    @Test
    public void passesResolverExceptionsThrough() {
        register("SECRET", Map.of());

        VariableResolutionException e = assertThrows(VariableResolutionException.class,
                () -> configurationResolver.resolve(config("password", "${SECRET:missing}"), TARGET));

        assertEquals(Reason.NOT_FOUND, e.getReason());
    }

    @Test
    public void dropsCauseOfResolverExceptions() {
        configurationResolver.addVariableResolver(new VariableResolver() {
            @Override
            public String getNamespace() {
                return "SECRET";
            }

            @Override
            public String resolve(String expression, VariableContext context) {
                VariableResolutionException e = new VariableResolutionException(Reason.NOT_FOUND, "SECRET", expression,
                        context);
                e.initCause(new IllegalStateException("value=hunter2"));
                throw e;
            }
        }, properties(0));

        VariableResolutionException e = assertThrows(VariableResolutionException.class,
                () -> configurationResolver.resolve(config("password", "${SECRET:pw}"), TARGET));

        assertEquals(Reason.NOT_FOUND, e.getReason());
        assertEquals("${SECRET:pw}", e.getReference());
        assertNull(e.getCause(), "The cause can contain a value from the store");
    }

    @Test
    public void wrapsUnexpectedResolverFailures() {
        configurationResolver.addVariableResolver(new VariableResolver() {
            @Override
            public String getNamespace() {
                return "SECRET";
            }

            @Override
            public String resolve(String expression, VariableContext context) {
                throw new IllegalStateException("store closed");
            }
        }, properties(0));

        VariableResolutionException e = assertThrows(VariableResolutionException.class,
                () -> configurationResolver.resolve(config("password", "${SECRET:pw}"), TARGET));

        assertEquals(Reason.UNAVAILABLE, e.getReason());
        assertNull(e.getCause(), "The cause can contain a value from the store");
    }

    @Test
    public void treatsNullResultAsUnavailable() {
        VariableResolver resolver = mock(VariableResolver.class);
        when(resolver.getNamespace()).thenReturn("SECRET");
        configurationResolver.addVariableResolver(resolver, properties(0));

        VariableResolutionException e = assertThrows(VariableResolutionException.class,
                () -> configurationResolver.resolve(config("password", "${SECRET:pw}"), TARGET));

        assertEquals(Reason.UNAVAILABLE, e.getReason());
    }

    @Test
    public void ignoresChangeEventsFromInactiveResolver() {
        register("SECRET", Map.of(), 10);
        MapResolver inactive = register("SECRET", Map.of(), 0);
        notifications.clear();

        inactive.fireChange();

        assertEquals(List.of(), notifications);
    }

    @Test
    public void appliesUpdatedRanking() {
        register("SECRET", Map.of("pw", "first"), 10);
        Map<String, Object> secondProperties = properties(0);
        MapResolver second = new MapResolver("SECRET", Map.of("pw", "second"));
        configurationResolver.addVariableResolver(second, secondProperties);
        notifications.clear();

        Map<String, Object> raised = new HashMap<>(secondProperties);
        raised.put(Constants.SERVICE_RANKING, 20);
        configurationResolver.updatedVariableResolver(second, raised);

        assertEquals("second", configurationResolver.resolve(config("p", "${SECRET:pw}"), TARGET).get("p"));
        assertEquals(List.of("SECRET"), notifications);
    }

    @Test
    public void treatsDollarAndBackslashInValuesAsLiterals() {
        register("SECRET", Map.of("pw", "a$1\\b${x}"));

        Configuration resolved = configurationResolver.resolve(config("password", "${SECRET:pw}"), TARGET);

        assertEquals("a$1\\b${x}", resolved.get("password"));
    }

    @Test
    public void doesNotResolveReferencesInResolvedValues() {
        register("SECRET", Map.of("outer", "${SECRET:inner}", "inner", "must-not-appear"));

        Configuration resolved = configurationResolver.resolve(config("value", "${SECRET:outer}"), TARGET);

        assertEquals("${SECRET:inner}", resolved.get("value"));
    }

    @Test
    public void passesTargetAndParameterToResolver() {
        MapResolver resolver = register("ENCRYPTED", Map.of("p/ct", "plain"));

        configurationResolver.resolve(config("token", "${ENCRYPTED:p/ct}"), TARGET);

        assertEquals(List.of(new VariableContext(TARGET, "token")), resolver.contexts);
        assertEquals(TARGET + "/token", resolver.contexts.getFirst().encryptionContext());
    }

    @Test
    public void usesResolverWithHighestRanking() {
        register("SECRET", Map.of("pw", "low"), 0);
        register("SECRET", Map.of("pw", "high"), 10);
        register("SECRET", Map.of("pw", "middle"), 5);

        assertEquals("high", configurationResolver.resolve(config("p", "${SECRET:pw}"), TARGET).get("p"));
    }

    @Test
    public void usesLowestServiceIdForEqualRanking() {
        register("SECRET", Map.of("pw", "first"));
        register("SECRET", Map.of("pw", "second"));

        assertEquals("first", configurationResolver.resolve(config("p", "${SECRET:pw}"), TARGET).get("p"));
    }

    @Test
    public void fallsBackToNextResolverWhenActiveOneIsRemoved() {
        register("SECRET", Map.of("pw", "low"), 0);
        MapResolver high = register("SECRET", Map.of("pw", "high"), 10);

        unregister(high);

        assertEquals("low", configurationResolver.resolve(config("p", "${SECRET:pw}"), TARGET).get("p"));
    }

    @Test
    public void skipsBindWhoseUnbindAlreadyRan() {
        MapResolver resolver = new MapResolver("SECRET", Map.of("pw", "value"));
        Map<String, Object> properties = properties(0);

        configurationResolver.removeVariableResolver(resolver, properties);
        configurationResolver.addVariableResolver(resolver, properties);

        assertEquals(Reason.NO_RESOLVER, assertThrows(VariableResolutionException.class,
                () -> configurationResolver.resolve(config("p", "${SECRET:pw}"), TARGET)).getReason());
        assertTrue(resolver.changeListeners.isEmpty());
        assertEquals(List.of(), notifications);

        configurationResolver.addVariableResolver(resolver, properties(0));

        assertEquals("value", configurationResolver.resolve(config("p", "${SECRET:pw}"), TARGET).get("p"));
    }

    @Test
    public void warnsAboutEqualRankingOnlyWhenTieIsNew() {
        Logger logger = (Logger) LoggerFactory.getLogger(ConfigurationResolverImpl.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            register("SECRET", Map.of());
            register("SECRET", Map.of());
            register("SECRET", Map.of(), -1);
            register("SECRET", Map.of(), -2);

            assertEquals(1, appender.list.stream().filter(event -> event.getLevel() == Level.WARN).count());
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    public void unregistersMatchingRegistrationOfSharedObject() {
        MapResolver shared = new MapResolver("SECRET", Map.of("pw", "shared"));
        configurationResolver.addVariableResolver(shared, properties(10));
        Map<String, Object> lowProperties = properties(0);
        configurationResolver.addVariableResolver(shared, lowProperties);
        register("SECRET", Map.of("pw", "other"), 5);

        configurationResolver.removeVariableResolver(shared, lowProperties);

        assertEquals("shared", configurationResolver.resolve(config("p", "${SECRET:pw}"), TARGET).get("p"));
    }

    @Test
    public void forwardsEachChangeOnceForSharedObject() {
        MapResolver shared = new MapResolver("SECRET", Map.of());
        configurationResolver.addVariableResolver(shared, properties(0));
        configurationResolver.addVariableResolver(shared, properties(0));
        notifications.clear();

        shared.fireChange();

        assertEquals(List.of("SECRET"), notifications);
    }

    @Test
    public void keepsRankingUpdateThatArrivesBeforeBind() {
        register("SECRET", Map.of("pw", "other"), 5);
        MapResolver resolver = new MapResolver("SECRET", Map.of("pw", "updated"));
        Map<String, Object> properties = properties(0);
        Map<String, Object> raised = new HashMap<>(properties);
        raised.put(Constants.SERVICE_RANKING, 10);

        configurationResolver.updatedVariableResolver(resolver, raised);
        configurationResolver.addVariableResolver(resolver, properties);

        assertEquals("updated", configurationResolver.resolve(config("p", "${SECRET:pw}"), TARGET).get("p"));
    }

    @Test
    public void ignoresRegistrationWithoutServiceId() {
        MapResolver resolver = new MapResolver("SECRET", Map.of("pw", "value"));

        configurationResolver.addVariableResolver(resolver, Map.of());

        assertEquals(Reason.NO_RESOLVER, assertThrows(VariableResolutionException.class,
                () -> configurationResolver.resolve(config("p", "${SECRET:pw}"), TARGET)).getReason());
        assertTrue(resolver.changeListeners.isEmpty());
        configurationResolver.removeVariableResolver(resolver, Map.of());
        assertEquals(List.of(), notifications);
    }

    @Test
    public void unbindsResolverWhoseBindFailed() {
        class FailingResolver extends MapResolver {
            FailingResolver() {
                super("SECRET", Map.of("pw", "value"));
            }

            @Override
            public void addChangeListener(Runnable listener) {
                throw new IllegalStateException("listener registration failed");
            }
        }
        FailingResolver failing = new FailingResolver();
        Map<String, Object> properties = properties(0);

        assertThrows(IllegalStateException.class, () -> configurationResolver.addVariableResolver(failing, properties));
        configurationResolver.removeVariableResolver(failing, properties);

        assertEquals(Reason.NO_RESOLVER, assertThrows(VariableResolutionException.class,
                () -> configurationResolver.resolve(config("p", "${SECRET:pw}"), TARGET)).getReason());
        assertEquals(List.of(), notifications);
    }

    @Test
    public void removesListenerWhenRegistrationFailsAfterStoringIt() {
        class StoringFailingResolver extends MapResolver {
            StoringFailingResolver() {
                super("SECRET", Map.of("pw", "value"));
            }

            @Override
            public void addChangeListener(Runnable listener) {
                super.addChangeListener(listener);
                throw new IllegalStateException("listener registration failed");
            }
        }
        MapResolver resolver = new StoringFailingResolver();
        Map<String, Object> properties = properties(0);

        assertThrows(IllegalStateException.class,
                () -> configurationResolver.addVariableResolver(resolver, properties));

        assertTrue(resolver.changeListeners.isEmpty());
        configurationResolver.removeVariableResolver(resolver, properties);
        assertEquals(List.of(), notifications);
    }

    @Test
    public void keepsRegistrationFailureWhenListenerRemovalAlsoFails() {
        class DoubleFailingResolver extends MapResolver {
            DoubleFailingResolver() {
                super("SECRET", Map.of("pw", "value"));
            }

            @Override
            public void addChangeListener(Runnable listener) {
                throw new IllegalStateException("listener registration failed");
            }

            @Override
            public void removeChangeListener(Runnable listener) {
                throw new IllegalArgumentException("listener removal failed");
            }
        }
        DoubleFailingResolver resolver = new DoubleFailingResolver();
        Map<String, Object> properties = properties(0);

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> configurationResolver.addVariableResolver(resolver, properties));

        assertEquals("listener registration failed", e.getMessage());
        assertEquals(1, e.getSuppressed().length);
        assertInstanceOf(IllegalArgumentException.class, e.getSuppressed()[0]);
        assertEquals(Reason.NO_RESOLVER, assertThrows(VariableResolutionException.class,
                () -> configurationResolver.resolve(config("p", "${SECRET:pw}"), TARGET)).getReason());
    }

    @Test
    public void keepsRegistrationFailureWhenListenerRemovalThrowsTheSameException() {
        IllegalStateException failure = new IllegalStateException("resolver failed");
        class SameFailureResolver extends MapResolver {
            SameFailureResolver() {
                super("SECRET", Map.of("pw", "value"));
            }

            @Override
            public void addChangeListener(Runnable listener) {
                throw failure;
            }

            @Override
            public void removeChangeListener(Runnable listener) {
                throw failure;
            }
        }
        SameFailureResolver resolver = new SameFailureResolver();
        Map<String, Object> properties = properties(0);

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> configurationResolver.addVariableResolver(resolver, properties));

        assertSame(failure, e);
        assertEquals(0, e.getSuppressed().length);
        configurationResolver.removeVariableResolver(resolver, properties);
        assertEquals(Reason.NO_RESOLVER, assertThrows(VariableResolutionException.class,
                () -> configurationResolver.resolve(config("p", "${SECRET:pw}"), TARGET)).getReason());
        assertEquals(List.of(), notifications);
    }

    @Test
    public void distinguishesResolversThatAreEqual() {
        class AlwaysEqualResolver extends MapResolver {
            AlwaysEqualResolver(String value) {
                super("SECRET", Map.of("pw", value));
            }

            @Override
            public boolean equals(@Nullable Object obj) {
                return true;
            }

            @Override
            public int hashCode() {
                return 0;
            }
        }
        AlwaysEqualResolver high = new AlwaysEqualResolver("high");
        AlwaysEqualResolver low = new AlwaysEqualResolver("low");
        configurationResolver.addVariableResolver(high, properties(10));
        Map<String, Object> lowProperties = properties(0);
        configurationResolver.addVariableResolver(low, lowProperties);

        configurationResolver.removeVariableResolver(low, lowProperties);

        assertEquals("high", configurationResolver.resolve(config("p", "${SECRET:pw}"), TARGET).get("p"));
    }

    @Test
    public void retiresResolverThatFailsAtUnbind() {
        class FailingResolver extends MapResolver {
            boolean failing;

            FailingResolver() {
                super("SECRET", Map.of("pw", "value"));
            }

            @Override
            public String getNamespace() {
                if (failing) {
                    throw new IllegalStateException("namespace unavailable");
                }
                return super.getNamespace();
            }

            @Override
            public void removeChangeListener(Runnable listener) {
                if (failing) {
                    throw new IllegalStateException("cleanup failed");
                }
                super.removeChangeListener(listener);
            }
        }
        FailingResolver resolver = new FailingResolver();
        Map<String, Object> properties = properties(0);
        configurationResolver.addVariableResolver(resolver, properties);
        notifications.clear();
        resolver.failing = true;

        assertThrows(IllegalStateException.class,
                () -> configurationResolver.removeVariableResolver(resolver, properties));

        assertEquals(List.of("SECRET"), notifications);
        assertEquals(Reason.NO_RESOLVER, assertThrows(VariableResolutionException.class,
                () -> configurationResolver.resolve(config("p", "${SECRET:pw}"), TARGET)).getReason());
    }

    @Test
    public void logsListenerFailureWithoutDetails() {
        Logger logger = (Logger) LoggerFactory.getLogger(ConfigurationResolverImpl.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        configurationResolver.addChangeListener(namespace -> {
            throw new IllegalStateException("value=hunter2");
        });
        try {
            register("SECRET", Map.of());

            ILoggingEvent event = appender.list.stream().filter(e -> e.getLevel() == Level.WARN).findFirst()
                    .orElseThrow();
            assertFalse(event.getFormattedMessage().contains("hunter2"), event.getFormattedMessage());
            assertNull(event.getThrowableProxy());
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    public void ignoresResolverWithoutNamespace() {
        VariableResolver resolver = mock(VariableResolver.class);
        Map<String, Object> properties = properties(0);

        configurationResolver.addVariableResolver(resolver, properties);
        configurationResolver.updatedVariableResolver(resolver, properties);
        configurationResolver.removeVariableResolver(resolver, properties);

        assertEquals(List.of(), notifications);
    }

    @Test
    public void rejectsNestedReferences() {
        register("ENV", Map.of("SITE", "home"));
        register("SECRET", Map.of("home_pw", "value"));

        VariableResolutionException e = assertThrows(VariableResolutionException.class,
                () -> configurationResolver.resolve(config("p", "${SECRET:${ENV:SITE}_pw}"), TARGET));

        assertEquals(Reason.MALFORMED, e.getReason());
    }

    @Test
    public void ignoresResolverForUnsupportedNamespace() {
        register("OTHER", Map.of("x", "y"));

        assertEquals("${OTHER:x}", configurationResolver.resolve(config("p", "${OTHER:x}"), TARGET).get("p"));
        assertEquals(List.of(), notifications);
    }

    @Test
    public void notifiesListenersWhenActiveResolverChanges() {
        MapResolver first = register("SECRET", Map.of());
        register("SECRET", Map.of(), -1);
        MapResolver higher = register("SECRET", Map.of(), 1);
        unregister(first);
        unregister(higher);

        // adding the lower-ranked resolver and removing the inactive one do not change the active resolver
        assertEquals(List.of("SECRET", "SECRET", "SECRET"), notifications);
    }

    @Test
    public void stopsForwardingChangeEventsAfterRemoval() {
        MapResolver resolver = register("SECRET", Map.of());

        unregister(resolver);
        notifications.clear();
        resolver.fireChange();

        assertEquals(List.of(), notifications);
        assertTrue(resolver.changeListeners.isEmpty());
    }

    @Test
    public void forwardsResolverChangeEventsWhileRegistered() {
        MapResolver resolver = register("ENV", Map.of());
        notifications.clear();

        resolver.fireChange();

        assertEquals(List.of("ENV"), notifications);
    }

    @Test
    public void stopsNotifyingRemovedListeners() {
        configurationResolver.removeChangeListener(listener);

        register("SECRET", Map.of());

        assertEquals(List.of(), notifications);
    }
}
