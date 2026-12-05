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

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.function.Consumer;
import java.util.regex.Matcher;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.config.core.variable.ConfigurationResolver;
import org.openhab.core.config.core.variable.VariableContext;
import org.openhab.core.config.core.variable.VariableReferences;
import org.openhab.core.config.core.variable.VariableResolutionException;
import org.openhab.core.config.core.variable.VariableResolutionException.Reason;
import org.openhab.core.config.core.variable.VariableResolver;
import org.osgi.framework.Constants;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.osgi.service.component.annotations.ReferencePolicyOption;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Resolves variable references in configurations with the registered {@link VariableResolver} services.
 *
 * @author Christopher Smith - Initial contribution
 */
@NonNullByDefault
@Component(service = ConfigurationResolver.class)
public class ConfigurationResolverImpl implements ConfigurationResolver {

    private static final Comparator<RegisteredResolver> PRECEDENCE = Comparator
            .comparingInt(RegisteredResolver::ranking).reversed()
            .thenComparingLong(registered -> sortKey(registered.serviceId()));

    private final Logger logger = LoggerFactory.getLogger(ConfigurationResolverImpl.class);

    private final Map<String, List<RegisteredResolver>> resolvers = new HashMap<>();
    private final Set<Consumer<String>> listeners = new CopyOnWriteArraySet<>();
    // DS can run the unbind or the update of a service while its bind is still running. These hold, by service ID,
    // the unbinds and the rankings of updates that found no entry. Guarded by the lock on resolvers.
    private final Set<Long> unboundBeforeBind = new HashSet<>();
    private final Map<Long, Integer> updatedBeforeBind = new HashMap<>();

    /**
     * Resolvers are compared by identity, so no add-on code runs while the lock on {@link #resolvers} is held.
     *
     * @param serviceId the service ID, or <code>null</code> if the properties have none
     */
    private record RegisteredResolver(VariableResolver resolver, int ranking, @Nullable Long serviceId,
            Runnable changeListener) {

        boolean matches(VariableResolver otherResolver, @Nullable Long otherServiceId) {
            Long id = serviceId;
            return id != null ? id.equals(otherServiceId) : otherServiceId == null && resolver == otherResolver;
        }
    }

    @Reference(cardinality = ReferenceCardinality.MULTIPLE, policy = ReferencePolicy.DYNAMIC, policyOption = ReferencePolicyOption.GREEDY, updated = "updatedVariableResolver")
    protected void addVariableResolver(VariableResolver resolver, Map<String, Object> properties) {
        String namespace = supportedNamespace(resolver);
        if (namespace == null) {
            logger.warn("Ignoring variable resolver '{}' for unsupported namespace '{}'", resolver.getClass().getName(),
                    callGetNamespace(resolver));
            return;
        }
        @Nullable
        Long serviceId = serviceId(properties);
        // The listener forwards changes only while its registration is the active one, so a resolver that is not in
        // use causes no retries, and an object registered twice forwards each change once.
        Runnable changeListener = () -> {
            RegisteredResolver active = getActiveEntry(namespace);
            if (active != null && active.matches(resolver, serviceId)) {
                notifyListeners(namespace);
            }
        };
        resolver.addChangeListener(changeListener);
        boolean unbound;
        boolean activeChanged = false;
        synchronized (resolvers) {
            unbound = serviceId != null && unboundBeforeBind.remove(serviceId);
            Integer updatedRanking = serviceId == null ? null : updatedBeforeBind.remove(serviceId);
            if (!unbound) {
                RegisteredResolver registered = new RegisteredResolver(resolver,
                        updatedRanking != null ? updatedRanking : ranking(properties), serviceId, changeListener);
                List<RegisteredResolver> candidates = resolvers.get(namespace);
                if (candidates == null) {
                    candidates = new ArrayList<>();
                    resolvers.put(namespace, candidates);
                }
                @Nullable
                VariableResolver previousActive = candidates.isEmpty() ? null : candidates.getFirst().resolver();
                candidates.add(registered);
                activeChanged = sortAndCheckActiveChanged(namespace, candidates, previousActive, registered);
            }
        }
        if (unbound) {
            resolver.removeChangeListener(changeListener);
        }
        if (activeChanged) {
            notifyListeners(namespace);
        }
    }

    protected void updatedVariableResolver(VariableResolver resolver, Map<String, Object> properties) {
        String namespace = supportedNamespace(resolver);
        if (namespace == null) {
            return;
        }
        @Nullable
        Long serviceId = serviceId(properties);
        boolean activeChanged = false;
        boolean found = false;
        synchronized (resolvers) {
            List<RegisteredResolver> candidates = resolvers.getOrDefault(namespace, List.of());
            for (int i = 0; i < candidates.size(); i++) {
                RegisteredResolver current = candidates.get(i);
                if (current.matches(resolver, serviceId)) {
                    found = true;
                    VariableResolver previousActive = candidates.getFirst().resolver();
                    RegisteredResolver updated = new RegisteredResolver(resolver, ranking(properties),
                            current.serviceId(), current.changeListener());
                    candidates.set(i, updated);
                    activeChanged = sortAndCheckActiveChanged(namespace, candidates, previousActive, updated);
                    break;
                }
            }
            if (!found && serviceId != null) {
                updatedBeforeBind.put(serviceId, ranking(properties));
            }
        }
        if (activeChanged) {
            notifyListeners(namespace);
        }
    }

    protected void removeVariableResolver(VariableResolver resolver, Map<String, Object> properties) {
        String namespace = supportedNamespace(resolver);
        if (namespace == null) {
            return;
        }
        @Nullable
        Long serviceId = serviceId(properties);
        @Nullable
        RegisteredResolver removed = null;
        boolean activeChanged = false;
        synchronized (resolvers) {
            List<RegisteredResolver> candidates = resolvers.get(namespace);
            if (candidates != null) {
                for (int i = 0; i < candidates.size(); i++) {
                    if (candidates.get(i).matches(resolver, serviceId)) {
                        removed = candidates.remove(i);
                        activeChanged = i == 0;
                        break;
                    }
                }
                if (candidates.isEmpty()) {
                    resolvers.remove(namespace);
                }
            }
            if (serviceId != null) {
                updatedBeforeBind.remove(serviceId);
                if (removed == null) {
                    unboundBeforeBind.add(serviceId);
                }
            }
        }
        if (removed != null) {
            resolver.removeChangeListener(removed.changeListener());
            if (activeChanged) {
                notifyListeners(namespace);
            }
        }
    }

    /**
     * Sorts the candidates by precedence and reports whether the active resolver changed. Must be called while
     * holding the lock on {@link #resolvers}.
     *
     * @param changed the entry that was just added or updated
     */
    private boolean sortAndCheckActiveChanged(String namespace, List<RegisteredResolver> candidates,
            @Nullable VariableResolver previousActive, RegisteredResolver changed) {
        candidates.sort(PRECEDENCE);
        RegisteredResolver active = candidates.getFirst();
        if (candidates.size() > 1) {
            RegisteredResolver second = candidates.get(1);
            if (active.ranking() == second.ranking()) {
                if (active == changed || second == changed) {
                    logger.warn(
                            "Several variable resolvers with the same ranking registered for namespace '{}'; using '{}'",
                            namespace, active.resolver().getClass().getName());
                }
            } else {
                logger.debug("Using variable resolver '{}' for namespace '{}'", active.resolver().getClass().getName(),
                        namespace);
            }
        }
        return active.resolver() != previousActive;
    }

    @Override
    public Configuration resolve(Configuration raw, String targetUID) throws VariableResolutionException {
        Configuration resolved = new Configuration();
        for (Entry<String, Object> entry : raw.getProperties().entrySet()) {
            VariableContext context = new VariableContext(targetUID, entry.getKey());
            resolved.put(entry.getKey(), resolveValue(entry.getValue(), context));
        }
        return resolved;
    }

    @Override
    public void addChangeListener(Consumer<String> listener) {
        listeners.add(listener);
    }

    @Override
    public void removeChangeListener(Consumer<String> listener) {
        listeners.remove(listener);
    }

    private @Nullable Object resolveValue(@Nullable Object value, VariableContext context) {
        if (value instanceof String string) {
            return resolveString(string, context);
        } else if (value instanceof Collection<?> collection) {
            List<@Nullable Object> elements = new ArrayList<>(collection.size());
            for (Object element : collection) {
                elements.add(resolveValue(element, context));
            }
            return elements;
        }
        return value;
    }

    private String resolveString(String value, VariableContext context) {
        Matcher matcher = VariableReferences.REFERENCE_PATTERN.matcher(value);
        // replaceAll does not scan the replacement text again, so a resolved value is never resolved a second time
        return matcher.replaceAll(match -> {
            String namespace = match.group("namespace");
            String expression = match.group("expression");
            if (expression.contains("${")) {
                throw new VariableResolutionException(Reason.MALFORMED, namespace, expression, context);
            }
            VariableResolver resolver = getActiveResolver(namespace);
            if (resolver == null) {
                throw new VariableResolutionException(Reason.NO_RESOLVER, namespace, expression, context);
            }
            @Nullable
            String resolved;
            try {
                resolved = callResolver(resolver, expression, context);
            } catch (VariableResolutionException e) {
                // Rethrown without the cause that a resolver may have set with initCause
                throw new VariableResolutionException(e.getReason(), namespace, expression, context);
            } catch (RuntimeException e) {
                // The cause is not attached, because its message can contain a value from the backing store
                logger.debug("Variable resolver for namespace '{}' failed with {}", namespace, e.getClass().getName());
                throw new VariableResolutionException(Reason.UNAVAILABLE, namespace, expression, context);
            }
            if (resolved == null) {
                throw new VariableResolutionException(Reason.UNAVAILABLE, namespace, expression, context);
            }
            return Matcher.quoteReplacement(resolved);
        });
    }

    /**
     * Calls a resolver supplied by an add-on. The result is treated as nullable, because the framework cannot
     * enforce the non-null contract of {@link VariableResolver#resolve}.
     */
    private static @Nullable String callResolver(VariableResolver resolver, String expression,
            VariableContext context) {
        return resolver.resolve(expression, context);
    }

    /**
     * Returns the namespace of a resolver if the framework supports it. The namespace is treated as nullable, because
     * the framework cannot enforce the non-null contract of {@link VariableResolver#getNamespace}.
     */
    private static @Nullable String supportedNamespace(VariableResolver resolver) {
        String namespace = callGetNamespace(resolver);
        return namespace != null && VariableReferences.NAMESPACES.contains(namespace) ? namespace : null;
    }

    private static @Nullable String callGetNamespace(VariableResolver resolver) {
        return resolver.getNamespace();
    }

    private @Nullable VariableResolver getActiveResolver(String namespace) {
        RegisteredResolver active = getActiveEntry(namespace);
        return active == null ? null : active.resolver();
    }

    private @Nullable RegisteredResolver getActiveEntry(String namespace) {
        synchronized (resolvers) {
            List<RegisteredResolver> candidates = resolvers.get(namespace);
            return candidates == null || candidates.isEmpty() ? null : candidates.getFirst();
        }
    }

    private void notifyListeners(String namespace) {
        for (Consumer<String> listener : listeners) {
            try {
                listener.accept(namespace);
            } catch (RuntimeException e) {
                logger.warn("Variable change listener failed for namespace '{}'", namespace, e);
            }
        }
    }

    private static int ranking(Map<String, Object> properties) {
        return properties.get(Constants.SERVICE_RANKING) instanceof Integer ranking ? ranking : 0;
    }

    private static @Nullable Long serviceId(Map<String, Object> properties) {
        return properties.get(Constants.SERVICE_ID) instanceof Long id ? id : null;
    }

    private static long sortKey(@Nullable Long serviceId) {
        return serviceId != null ? serviceId : Long.MAX_VALUE;
    }
}
