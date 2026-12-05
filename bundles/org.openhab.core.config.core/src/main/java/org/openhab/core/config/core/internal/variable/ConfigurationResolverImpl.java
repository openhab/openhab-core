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
import java.util.Objects;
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
            .comparingInt(RegisteredResolver::ranking).reversed().thenComparingLong(RegisteredResolver::serviceId);

    private final Logger logger = LoggerFactory.getLogger(ConfigurationResolverImpl.class);

    private final Map<String, List<RegisteredResolver>> resolvers = new HashMap<>();
    private final Set<Consumer<String>> listeners = new CopyOnWriteArraySet<>();
    // DS can run the unbind or the update of a service while its bind is still running. These hold, by service ID,
    // the unbinds and the rankings of updates that found no entry. Guarded by the lock on resolvers.
    private final Set<Long> unboundBeforeBind = new HashSet<>();
    private final Map<Long, Integer> updatedBeforeBind = new HashMap<>();
    // Service IDs of resolvers that the bind ignored or failed to register. Guarded by the lock on resolvers.
    private final Set<Long> ignoredAtBind = new HashSet<>();

    /**
     * A registration is identified by its service ID, so no add-on code runs while the lock on {@link #resolvers} is
     * held.
     */
    private record RegisteredResolver(VariableResolver resolver, int ranking, long serviceId, Runnable changeListener) {
    }

    @Reference(cardinality = ReferenceCardinality.MULTIPLE, policy = ReferencePolicy.DYNAMIC, policyOption = ReferencePolicyOption.GREEDY, updated = "updatedVariableResolver")
    protected void addVariableResolver(VariableResolver resolver, Map<String, Object> properties) {
        Long serviceId = serviceId(properties);
        if (serviceId == null) {
            logger.warn("Ignoring variable resolver '{}' without a service ID", resolver.getClass().getName());
            return;
        }
        String namespace = supportedNamespace(resolver);
        if (namespace == null) {
            logger.warn("Ignoring variable resolver '{}' for unsupported namespace '{}'", resolver.getClass().getName(),
                    callGetNamespace(resolver));
            markIgnored(serviceId);
            return;
        }
        long id = serviceId;
        // The listener forwards changes only while its registration is the active one, so a resolver that is not in
        // use causes no retries, and an object registered twice forwards each change once.
        Runnable changeListener = () -> {
            RegisteredResolver active = getActiveEntry(namespace);
            if (active != null && active.serviceId() == id) {
                notifyListeners(namespace);
            }
        };
        try {
            resolver.addChangeListener(changeListener);
        } catch (RuntimeException e) {
            // The resolver may have stored the listener before it failed. A later unbind does not remove it, because
            // the registration is ignored.
            try {
                resolver.removeChangeListener(changeListener);
            } catch (RuntimeException removeFailure) {
                // addSuppressed refuses the exception itself. Throwable does not override equals, so this compares
                // the instances.
                if (!e.equals(removeFailure)) {
                    e.addSuppressed(removeFailure);
                }
            }
            markIgnored(serviceId);
            throw e;
        }
        boolean unbound;
        boolean activeChanged = false;
        synchronized (resolvers) {
            unbound = unboundBeforeBind.remove(serviceId);
            Integer updatedRanking = updatedBeforeBind.remove(serviceId);
            if (!unbound) {
                RegisteredResolver registered = new RegisteredResolver(resolver,
                        updatedRanking != null ? updatedRanking : ranking(properties), id, changeListener);
                List<RegisteredResolver> candidates = resolvers.get(namespace);
                if (candidates == null) {
                    candidates = new ArrayList<>();
                    resolvers.put(namespace, candidates);
                }
                Long previousActive = candidates.isEmpty() ? null : candidates.getFirst().serviceId();
                candidates.add(registered);
                activeChanged = sortAndCheckActiveChanged(namespace, candidates, previousActive, id);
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
        Long serviceId = serviceId(properties);
        if (serviceId == null) {
            return;
        }
        @Nullable
        String namespace = null;
        boolean activeChanged = false;
        synchronized (resolvers) {
            Entry<String, Integer> position = findRegistration(serviceId);
            if (position != null) {
                namespace = position.getKey();
                List<RegisteredResolver> candidates = Objects.requireNonNull(resolvers.get(namespace));
                RegisteredResolver current = candidates.get(position.getValue());
                long previousActive = candidates.getFirst().serviceId();
                candidates.set(position.getValue(), new RegisteredResolver(resolver, ranking(properties),
                        current.serviceId(), current.changeListener()));
                activeChanged = sortAndCheckActiveChanged(namespace, candidates, previousActive, serviceId);
            } else if (!ignoredAtBind.contains(serviceId)) {
                updatedBeforeBind.put(serviceId, ranking(properties));
            }
        }
        if (activeChanged && namespace != null) {
            notifyListeners(namespace);
        }
    }

    protected void removeVariableResolver(VariableResolver resolver, Map<String, Object> properties) {
        Long serviceId = serviceId(properties);
        if (serviceId == null) {
            return;
        }
        @Nullable
        String namespace = null;
        @Nullable
        RegisteredResolver removed = null;
        boolean activeChanged = false;
        synchronized (resolvers) {
            updatedBeforeBind.remove(serviceId);
            // The registration is found by its service ID, so the departing resolver is not asked again for its
            // namespace
            Entry<String, Integer> position = findRegistration(serviceId);
            if (position != null) {
                namespace = position.getKey();
                List<RegisteredResolver> candidates = Objects.requireNonNull(resolvers.get(namespace));
                int index = position.getValue();
                removed = candidates.remove(index);
                activeChanged = index == 0;
                if (candidates.isEmpty()) {
                    resolvers.remove(namespace);
                }
            } else if (!ignoredAtBind.remove(serviceId)) {
                unboundBeforeBind.add(serviceId);
            }
        }
        if (removed != null && namespace != null) {
            // Listeners are notified first, so a failure in the add-on's cleanup cannot suppress the notification
            if (activeChanged) {
                notifyListeners(namespace);
            }
            resolver.removeChangeListener(removed.changeListener());
        }
    }

    /**
     * Records a service ID that the bind did not register, so its unbind and updates leave no state behind. If the
     * unbind already ran, nothing is recorded.
     */
    private void markIgnored(long serviceId) {
        synchronized (resolvers) {
            updatedBeforeBind.remove(serviceId);
            if (!unboundBeforeBind.remove(serviceId)) {
                ignoredAtBind.add(serviceId);
            }
        }
    }

    /**
     * Finds a registration in all namespaces. Must be called while holding the lock on {@link #resolvers}.
     *
     * @return the namespace and the index of the registration, or <code>null</code> if it is not registered
     */
    private @Nullable Entry<String, Integer> findRegistration(long serviceId) {
        for (Entry<String, List<RegisteredResolver>> entry : resolvers.entrySet()) {
            List<RegisteredResolver> candidates = entry.getValue();
            for (int i = 0; i < candidates.size(); i++) {
                if (candidates.get(i).serviceId() == serviceId) {
                    return Map.entry(entry.getKey(), i);
                }
            }
        }
        return null;
    }

    /**
     * Sorts the candidates by precedence and reports whether the active registration changed. Must be called while
     * holding the lock on {@link #resolvers}.
     *
     * @param previousActive the service ID of the active registration before the change, or <code>null</code> if
     *            there was none
     * @param changed the service ID of the registration that was just added or updated
     */
    private boolean sortAndCheckActiveChanged(String namespace, List<RegisteredResolver> candidates,
            @Nullable Long previousActive, long changed) {
        candidates.sort(PRECEDENCE);
        RegisteredResolver active = candidates.getFirst();
        if (candidates.size() > 1) {
            RegisteredResolver second = candidates.get(1);
            if (active.ranking() == second.ranking()) {
                if (active.serviceId() == changed || second.serviceId() == changed) {
                    logger.warn(
                            "Several variable resolvers with the same ranking registered for namespace '{}'; using '{}'",
                            namespace, active.resolver().getClass().getName());
                }
            } else {
                logger.debug("Using variable resolver '{}' for namespace '{}'", active.resolver().getClass().getName(),
                        namespace);
            }
        }
        return previousActive == null || previousActive.longValue() != active.serviceId();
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
                // The exception is not logged, because its message can contain a value from a re-resolved configuration
                logger.warn("Variable change listener failed for namespace '{}' with {}", namespace,
                        e.getClass().getName());
            }
        }
    }

    private static int ranking(Map<String, Object> properties) {
        return properties.get(Constants.SERVICE_RANKING) instanceof Integer ranking ? ranking : 0;
    }

    private static @Nullable Long serviceId(Map<String, Object> properties) {
        return properties.get(Constants.SERVICE_ID) instanceof Long id ? id : null;
    }
}
