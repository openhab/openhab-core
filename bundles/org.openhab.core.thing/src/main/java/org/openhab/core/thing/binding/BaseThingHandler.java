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
package org.openhab.core.thing.binding;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.concurrent.ScheduledExecutorService;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.common.ThreadPoolManager;
import org.openhab.core.config.core.ConfigDescription;
import org.openhab.core.config.core.ConfigUtil;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.config.core.validation.ConfigValidationException;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.builder.ThingBuilder;
import org.openhab.core.thing.binding.builder.ThingStatusInfoBuilder;
import org.openhab.core.thing.type.ChannelTypeUID;
import org.openhab.core.thing.util.ThingHandlerHelper;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.State;
import org.openhab.core.types.TimeSeries;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link BaseThingHandler} provides a base implementation for the {@link ThingHandler} interface.
 * <p>
 * The default behavior for {@link Thing} updates is to {@link #dispose()} this handler first, exchange the
 * {@link Thing} and {@link #initialize()} it again. Override the method {@link #thingUpdated(Thing)} to change the
 * default behavior.
 * <p>
 * It is recommended to extend this abstract base class, because it covers a lot of common logic.
 * <p>
 *
 * @author Dennis Nobel - Initial contribution
 * @author Michael Grammling - Added dynamic configuration update
 * @author Thomas Höfer - Added thing properties and config description validation
 * @author Stefan Bußweiler - Added new thing status handling, refactorings thing/bridge life cycle
 * @author Kai Kreuzer - Refactored isLinked method to not use deprecated functions anymore
 * @author Christoph Weitkamp - Moved OSGI ServiceTracker from BaseThingHandler to ThingHandlerCallback
 * @author Jan N. Klug - added time series support
 * @author Andrew Fiddian-Green - Added semanticEquipmentTag
 * @author Christopher Smith - Keep configuration values out of logs
 */
@NonNullByDefault
public abstract class BaseThingHandler implements ThingHandler {

    private static final String THING_HANDLER_THREADPOOL_NAME = "thingHandler";
    private final Logger logger = LoggerFactory.getLogger(BaseThingHandler.class);

    protected final ScheduledExecutorService scheduler = ThreadPoolManager
            .getScheduledPool(THING_HANDLER_THREADPOOL_NAME);

    protected Thing thing;

    private volatile @Nullable Configuration resolvedConfig;

    private @Nullable ThingHandlerCallback callback;

    /**
     * Creates a new instance of this class for the {@link Thing}.
     *
     * @param thing the thing that should be handled, not null
     */
    public BaseThingHandler(Thing thing) {
        this.thing = thing;
    }

    @Override
    public void handleRemoval() {
        // can be overridden by subclasses
        updateStatus(ThingStatus.REMOVED);
    }

    @Override
    public void handleConfigurationUpdate(Map<String, Object> configurationParameters) {
        if (!isModifyingCurrentConfig(configurationParameters)) {
            return;
        }

        validateConfigurationParameters(configurationParameters);

        // can be overridden by subclasses
        Configuration configuration = editConfiguration();
        for (Entry<String, Object> configurationParameter : configurationParameters.entrySet()) {
            configuration.put(configurationParameter.getKey(), configurationParameter.getValue());
        }

        if (isInitialized()) {
            // persist new configuration and reinitialize handler
            dispose();
            updateConfiguration(configuration);
            initialize();
        } else {
            // persist new configuration and notify Thing Manager
            updateConfiguration(configuration);
            if (this.callback != null) {
                this.callback.configurationUpdated(this.getThing());
            } else {
                logger.warn("Handler {} tried updating its configuration although the handler was already disposed.",
                        this.getClass().getSimpleName());
            }
        }
    }

    /**
     * Checks whether a given list of parameters would mean any change to the existing Thing configuration if applied to
     * it.
     * Note that the passed parameters might be a subset of the existing configuration.
     *
     * @param configurationParameters the parameters to check against the current configuration
     * @return true if the parameters would result in a modified configuration, false otherwise
     */
    protected boolean isModifyingCurrentConfig(Map<String, Object> configurationParameters) {
        Configuration currentConfig = getRawConfig();
        for (Entry<String, Object> entry : configurationParameters.entrySet()) {
            if (!Objects.equals(currentConfig.get(entry.getKey()), entry.getValue())) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void dispose() {
        // can be overridden by subclasses
    }

    @Override
    public Thing getThing() {
        return this.thing;
    }

    @Override
    public void thingUpdated(Thing thing) {
        dispose();
        setThing(thing);
        initialize();
    }

    /**
     * Replaces the {@link Thing} handled by this handler and refreshes its resolved configuration.
     * <p>
     * Custom {@link #thingUpdated(Thing)} implementations should use this method instead of assigning directly to
     * {@link #thing}, so the Thing and resolved configuration remain consistent.
     *
     * @param thing the updated Thing
     */
    protected final void setThing(Thing thing) {
        Configuration resolvedConfiguration;
        try {
            resolvedConfiguration = ConfigUtil.resolveVariables(thing.getConfiguration());
        } catch (IllegalArgumentException e) {
            logger.warn("Updated thing '{}' with a thing containing invalid configuration (keys {}): {}",
                    thing.getUID(), thing.getConfiguration().keySet(), e.getMessage());
            resolvedConfiguration = thing.getConfiguration();
        }
        synchronized (this) {
            this.thing = thing;
            this.resolvedConfig = resolvedConfiguration;
        }
    }

    @Override
    public void setCallback(@Nullable ThingHandlerCallback thingHandlerCallback) {
        synchronized (this) {
            this.callback = thingHandlerCallback;
        }
    }

    /**
     * Get the {@link ThingHandlerCallback} instance.
     *
     * @return the {@link ThingHandlerCallback} instance. Only returns {@code null} while the handler is not
     *         initialized.
     */
    protected @Nullable ThingHandlerCallback getCallback() {
        return this.callback;
    }

    @Override
    public void channelLinked(ChannelUID channelUID) {
        // can be overridden by subclasses
        // standard behavior is to refresh the linked channel,
        // so the newly linked items will receive a state update.
        handleCommand(channelUID, RefreshType.REFRESH);
    }

    @Override
    public void channelUnlinked(ChannelUID channelUID) {
        // can be overridden by subclasses
    }

    /**
     * Validates the given configuration parameters against the configuration description.
     *
     * @param configurationParameters the configuration parameters to be validated
     * @throws ConfigValidationException if one or more of the given configuration parameters do not match
     *             their declarations in the configuration description
     */
    protected void validateConfigurationParameters(Map<String, Object> configurationParameters) {
        ThingHandlerCallback callback = this.callback;
        if (callback != null) {
            callback.validateConfigurationParameters(this.getThing(), configurationParameters);
        } else {
            logger.warn("Handler {} tried validating its configuration although the handler was already disposed.",
                    this.getClass().getSimpleName());
        }
    }

    /**
     * Get the {@link ConfigDescription} of the thing
     *
     * @return the config description (or null if not found or handler disposed)
     */
    protected @Nullable ConfigDescription getConfigDescription() {
        ThingHandlerCallback callback = this.callback;
        if (callback != null) {
            return callback.getConfigDescription(this.thing.getThingTypeUID());
        } else {
            logger.warn("Handler {} tried retrieving its config description although the handler was already disposed.",
                    this.getClass().getSimpleName());
        }
        return null;
    }

    /**
     * Get the {@link ConfigDescription} for a {@link ChannelTypeUID}
     *
     * @return the config description (or null if not found or handler disposed)
     */
    protected @Nullable ConfigDescription getConfigDescription(ChannelTypeUID channelTypeUID) {
        ThingHandlerCallback callback = this.callback;
        if (callback != null) {
            return callback.getConfigDescription(channelTypeUID);
        } else {
            logger.warn(
                    "Handler {} tried retrieving a channel config description although the handler was already disposed.",
                    this.getClass().getSimpleName());
        }
        return null;
    }

    /**
     * Returns the raw configuration of the thing.
     * Variable patterns are not resolved.
     *
     * @return raw configuration of the thing
     */
    private Configuration getRawConfig() {
        return getThing().getConfiguration();
    }

    /**
     * Returns the configuration of the thing.
     * Variable patterns are automatically resolved to the variable value.
     *
     * <p>
     * To modify the configuration, retrieve an editable configuration through {@link #editConfiguration()} and persist
     * the changed configuration with {@link #updateConfiguration(Configuration)}.
     *
     * @return configuration of the thing
     */
    protected Configuration getConfig() {
        Configuration resolvedConfig = this.resolvedConfig;
        if (resolvedConfig == null) {
            synchronized (this) {
                resolvedConfig = this.resolvedConfig;
                if (resolvedConfig == null) {
                    try {
                        this.resolvedConfig = resolvedConfig = ConfigUtil.resolveVariables(getRawConfig());
                    } catch (IllegalArgumentException e) {
                        logger.warn("Failed to resolve variables for configuration (keys {}) of thing '{}': {}",
                                getRawConfig().keySet(), getThing().getUID(), e.getMessage());
                        return new Configuration(getRawConfig());
                    }
                }
            }
        }
        return new Configuration(resolvedConfig);
    }

    /**
     * Returns the configuration of the thing and transforms it to the given
     * class.
     *
     * @param configurationClass configuration class
     * @return configuration of thing in form of the given class
     */
    protected <T> T getConfigAs(Class<T> configurationClass) {
        return getConfig().as(configurationClass);
    }

    /**
     *
     * Updates the state of the thing.
     *
     * @param channelUID unique id of the channel, which was updated
     * @param state new state
     */
    protected void updateState(ChannelUID channelUID, State state) {
        synchronized (this) {
            if (this.callback != null) {
                this.callback.stateUpdated(channelUID, state);
            } else {
                logger.warn(
                        "Handler {} of thing {} tried updating channel {} although the handler was already disposed.",
                        this.getClass().getSimpleName(), channelUID.getThingUID(), channelUID.getId());
            }
        }
    }

    /**
     *
     * Updates the state of the thing. Will use the thing UID to infer the
     * unique channel UID from the given ID.
     *
     * @param channelID id of the channel, which was updated
     * @param state new state
     */
    protected void updateState(String channelID, State state) {
        ChannelUID channelUID = new ChannelUID(this.getThing().getUID(), channelID);
        updateState(channelUID, state);
    }

    /**
     * Send a time series to the channel. This can be used to transfer historic data or forecasts.
     *
     * @param channelUID unique id of the channel
     * @param timeSeries the {@link TimeSeries} that is sent
     */
    protected void sendTimeSeries(ChannelUID channelUID, TimeSeries timeSeries) {
        synchronized (this) {
            ThingHandlerCallback callback1 = this.callback;
            if (callback1 != null) {
                callback1.sendTimeSeries(channelUID, timeSeries);
            } else {
                logger.warn(
                        "Handler {} of thing {} tried sending to channel {} although the handler was already disposed.",
                        this.getClass().getSimpleName(), channelUID.getThingUID(), channelUID.getId());
            }
        }
    }

    /**
     * Send a time series to the channel. This can be used to transfer historic data or forecasts.
     * Will use the thing UID to infer the unique channel UID from the given ID.
     *
     * @param channelID id of the channel
     * @param timeSeries the {@link TimeSeries} that is sent
     */
    protected void sendTimeSeries(String channelID, TimeSeries timeSeries) {
        ChannelUID channelUID = new ChannelUID(this.getThing().getUID(), channelID);
        sendTimeSeries(channelUID, timeSeries);
    }

    /**
     * Emits an event for the given channel.
     *
     * @param channelUID UID of the channel over which the event will be emitted
     * @param event Event to emit
     */
    protected void triggerChannel(ChannelUID channelUID, String event) {
        synchronized (this) {
            if (this.callback != null) {
                this.callback.channelTriggered(this.getThing(), channelUID, event);
            } else {
                logger.warn(
                        "Handler {} of thing {} tried triggering channel {} although the handler was already disposed.",
                        this.getClass().getSimpleName(), channelUID.getThingUID(), channelUID.getId());
            }
        }
    }

    /**
     * Emits an event for the given channel. Will use the thing UID to infer the
     * unique channel UID from the given ID.
     *
     * @param channelID ID of the channel over which the event will be emitted
     * @param event Event to emit
     */
    protected void triggerChannel(String channelID, String event) {
        triggerChannel(new ChannelUID(this.getThing().getUID(), channelID), event);
    }

    /**
     * Emits an event for the given channel. Will use the thing UID to infer the
     * unique channel UID from the given ID.
     *
     * @param channelID ID of the channel over which the event will be emitted
     */
    protected void triggerChannel(String channelID) {
        triggerChannel(new ChannelUID(this.getThing().getUID(), channelID), "");
    }

    /**
     * Emits an event for the given channel.
     *
     * @param channelUID UID of the channel over which the event will be emitted
     */
    protected void triggerChannel(ChannelUID channelUID) {
        triggerChannel(channelUID, "");
    }

    /**
     * Sends a command for a channel of the thing. Will use the thing UID to infer the
     * unique channel UID from the given ID.
     *
     * @param channelID id of the channel, which sends the command
     * @param command command
     */
    protected void postCommand(String channelID, Command command) {
        ChannelUID channelUID = new ChannelUID(this.getThing().getUID(), channelID);
        postCommand(channelUID, command);
    }

    /**
     * Sends a command for a channel of the thing.
     *
     * @param channelUID unique id of the channel, which sends the command
     * @param command command
     */
    protected void postCommand(ChannelUID channelUID, Command command) {
        synchronized (this) {
            if (this.callback != null) {
                this.callback.postCommand(channelUID, command);
            } else {
                logger.warn(
                        "Handler {} of thing {} tried posting a command to channel {} although the handler was already disposed.",
                        this.getClass().getSimpleName(), channelUID.getThingUID(), channelUID.getId());
            }
        }
    }

    /**
     * Updates the status of the thing, deriving the status from the detail.
     *
     * @param statusDetail the detail of the status; must not be {@link ThingStatusDetail#NONE}
     * @throws IllegalArgumentException if the detail is {@link ThingStatusDetail#NONE}
     */
    protected void updateStatus(ThingStatusDetail statusDetail) {
        updateStatus(statusDetail, null);
    }

    /**
     * Updates the status of the thing, deriving the status from the detail.
     *
     * @param statusDetail the detail of the status; must not be {@link ThingStatusDetail#NONE}
     * @param description the description of the status
     * @throws IllegalArgumentException if the detail is {@link ThingStatusDetail#NONE}
     */
    protected void updateStatus(ThingStatusDetail statusDetail, @Nullable String description) {
        ThingStatus status = switch (statusDetail) {
            case NONE -> throw new IllegalArgumentException("A status cannot be derived from the NONE detail");
            case NOT_YET_READY, HANDLER_MISSING_ERROR, HANDLER_REGISTERING_ERROR, HANDLER_INITIALIZING_ERROR,
                    HANDLER_CONFIGURATION_PENDING, BRIDGE_UNINITIALIZED, DISABLED ->
                ThingStatus.UNINITIALIZED;
            case CONFIGURATION_PENDING -> ThingStatus.ONLINE;
            case AUTHORIZATION_PENDING, BRIDGE_OFFLINE, COMMUNICATION_ERROR, CONFIGURATION_ERROR, FIRMWARE_UPDATING,
                    DUTY_CYCLE, GONE ->
                ThingStatus.OFFLINE;
        };
        updateStatusInternal(status, statusDetail, description);
    }

    /**
     * Updates the status of the thing.
     *
     * @param status the status
     * @param statusDetail the detail of the status
     * @param description the description of the status
     * @deprecated since 5.3.0; use {@link #updateStatus(ThingStatus, String)} for a status without detail, or
     *             {@link #updateStatus(ThingStatusDetail, String)} for a detail. This method will be removed in openHAB
     *             6.0.0.
     */
    @Deprecated(since = "5.3.0", forRemoval = true)
    protected void updateStatus(ThingStatus status, ThingStatusDetail statusDetail, @Nullable String description) {
        updateStatusInternal(status, statusDetail, description);
    }

    void updateStatusInternal(ThingStatus status, ThingStatusDetail statusDetail, @Nullable String description) {
        synchronized (this) {
            if (this.callback != null) {
                ThingStatusInfoBuilder statusBuilder = ThingStatusInfoBuilder.create(status, statusDetail);
                ThingStatusInfo statusInfo = statusBuilder.withDescription(description).build();
                this.callback.statusUpdated(this.thing, statusInfo);
            } else {
                logger.warn("Handler {} tried updating the thing status although the handler was already disposed.",
                        this.getClass().getSimpleName());
            }
        }
    }

    /**
     * Updates the status of the thing.
     *
     * @param status the status
     * @param statusDetail the detail of the status
     * @deprecated since 5.3.0; use {@link #updateStatus(ThingStatus)} for a status without detail, or
     *             {@link #updateStatus(ThingStatusDetail)} for a detail. This method will be removed in openHAB 6.0.0.
     */
    @Deprecated(since = "5.3.0", forRemoval = true)
    protected void updateStatus(ThingStatus status, ThingStatusDetail statusDetail) {
        updateStatusInternal(status, statusDetail, null);
    }

    /**
     * Updates the status of the thing. The detail of the status will be 'NONE'.
     *
     * @param status the status
     * @param description the description of the status
     */
    protected void updateStatus(ThingStatus status, @Nullable String description) {
        updateStatusInternal(status, ThingStatusDetail.NONE, description);
    }

    /**
     * Updates the status of the thing. The detail of the status will be 'NONE'.
     *
     * @param status the status
     */
    protected void updateStatus(ThingStatus status) {
        updateStatusInternal(status, ThingStatusDetail.NONE, null);
    }

    /**
     * Creates a thing builder, which allows to modify the thing. The method
     * {@link BaseThingHandler#updateThing(Thing)} must be called to persist the changes.
     *
     * @return {@link ThingBuilder} which builds an exact copy of the thing (not null)
     */
    protected ThingBuilder editThing() {
        return ThingBuilder.create(this.thing.getThingTypeUID(), this.thing.getUID())
                .withBridge(this.thing.getBridgeUID()).withChannels(this.thing.getChannels())
                .withConfiguration(this.thing.getConfiguration()).withLabel(this.thing.getLabel())
                .withLocation(this.thing.getLocation()).withProperties(this.thing.getProperties())
                .withSemanticEquipmentTag(this.thing.getSemanticEquipmentTag());
    }

    /**
     * Informs the framework, that a thing was updated. This method must be called after the configuration or channels
     * was changed.
     *
     * Any method overriding this method has to make sure that only things with valid configurations are passed to the
     * callback. This can be achieved by calling
     * {@link ThingHandlerCallback#validateConfigurationParameters(Thing, Map)}. It is also necessary to ensure that all
     * channel configurations are valid by calling
     * {@link ThingHandlerCallback#validateConfigurationParameters(Channel, Map)}.
     *
     * @param thing thing, that was updated and should be persisted
     */
    @SuppressWarnings("PMD.CompareObjectsWithEquals")
    protected void updateThing(Thing thing) {
        if (thing == this.thing) {
            throw new IllegalArgumentException(
                    "Changes must not be done on the current thing - create a copy, e.g. via editThing()");
        }
        ThingHandlerCallback callback = this.callback;
        if (callback == null) {
            logger.warn("Handler {} tried updating thing {} although the handler was already disposed.",
                    this.getClass().getSimpleName(), thing.getUID());
            return;
        }
        Configuration resolvedConfiguration;
        try {
            resolvedConfiguration = ConfigUtil.resolveVariables(thing.getConfiguration());
        } catch (IllegalArgumentException e) {
            logger.warn(
                    "Attempt to update thing '{}' with a thing containing invalid configuration (keys {}) blocked: {}",
                    thing.getUID(), thing.getConfiguration().keySet(), e.getMessage());
            return;
        }
        try {
            callback.validateConfigurationParameters(thing, resolvedConfiguration.getProperties());
        } catch (ConfigValidationException e) {
            logger.warn(
                    "Attempt to update thing '{}' with a thing containing invalid configuration blocked. This is most likely a bug. Invalid parameters: {}",
                    thing.getUID(), e.getValidationMessageKeys());
            return;
        }
        for (Channel channel : thing.getChannels()) {
            try {
                callback.validateConfigurationParameters(channel, channel.getConfiguration().getProperties());
            } catch (ConfigValidationException e) {
                logger.warn(
                        "Attempt to update thing '{}' with channel '{}' containing invalid configuration blocked. This is most likely a bug. Invalid parameters: {}",
                        thing.getUID(), channel.getUID(), e.getValidationMessageKeys());
                return;
            }
        }
        synchronized (this) {
            this.resolvedConfig = resolvedConfiguration;
            this.thing = thing;
            callback.thingUpdated(thing);
        }
    }

    /**
     * Returns a copy of the configuration, that can be modified. The method
     * {@link BaseThingHandler#updateConfiguration(Configuration)} must be called to persist the configuration.
     *
     * @return copy of the thing configuration (not null)
     */
    protected Configuration editConfiguration() {
        Map<String, Object> properties = getRawConfig().getProperties();
        return new Configuration(new HashMap<>(properties));
    }

    /**
     * Updates the configuration of the thing and informs the framework about it.
     *
     * Any method overriding this method has to make sure that only valid configurations are passed to the callback.
     * This can be achieved by calling {@link ThingHandlerCallback#validateConfigurationParameters(Thing, Map)}.
     *
     * @param configuration configuration, that was updated and should be persisted
     */
    protected void updateConfiguration(Configuration configuration) {
        Map<String, Object> old = getRawConfig().getProperties();
        Configuration oldResolved = getConfig();
        ThingHandlerCallback callback = this.callback;
        if (callback == null) {
            logger.warn("Handler {} tried updating its configuration although the handler was already disposed.",
                    this.getClass().getSimpleName());
            return;
        }
        Configuration resolvedConfiguration;
        try {
            resolvedConfiguration = ConfigUtil.resolveVariables(configuration);
        } catch (IllegalArgumentException e) {
            logger.warn("Attempt to apply configuration (keys {}) on thing '{}' blocked: {}", configuration.keySet(),
                    thing.getUID(), e.getMessage());
            return;
        }
        try {
            callback.validateConfigurationParameters(this.thing, resolvedConfiguration.getProperties());
        } catch (ConfigValidationException e) {
            logger.warn(
                    "Attempt to apply invalid configuration on thing '{}' blocked. This is most likely a bug. Invalid parameters: {}",
                    thing.getUID(), e.getValidationMessageKeys());
            return;
        }
        try {
            synchronized (this) {
                this.resolvedConfig = resolvedConfiguration;
                this.thing.getConfiguration().setProperties(configuration.getProperties());
                callback.thingUpdated(thing);
            }
        } catch (RuntimeException e) {
            logger.warn(
                    "Error while applying configuration changes: '{}: {}' - reverting configuration changes on thing '{}'.",
                    e.getClass().getSimpleName(), e.getMessage(), this.thing.getUID().getAsString());
            synchronized (this) {
                this.thing.getConfiguration().setProperties(old);
                this.resolvedConfig = oldResolved;
            }
            throw e;
        }
    }

    /**
     * Returns a copy of the properties map, that can be modified. The method {@link
     * BaseThingHandler#updateProperties(Map)} must be called to persist the properties.
     *
     * @return copy of the thing properties (not null)
     */
    protected Map<String, String> editProperties() {
        Map<String, String> properties = this.thing.getProperties();
        return new HashMap<>(properties);
    }

    /**
     * Informs the framework, that the given properties map of the thing was updated. This method performs a check, if
     * the properties were updated. If the properties did not change, the framework is not informed about changes.
     *
     * @param properties properties map, that was updated and should be persisted (all properties cleared if null)
     */
    protected void updateProperties(@Nullable Map<String, String> properties) {
        if (properties == null) {
            updatePropertiesInternal(null);
        } else {
            Map<String, @Nullable String> updatedPropertiesMap = new HashMap<>(properties);
            updatePropertiesInternal(updatedPropertiesMap);
        }
    }

    /**
     * Informs the framework, that the given properties map of the thing was updated. This method performs a check, if
     * the properties were updated. If the properties did not change, the framework is not informed about changes.
     *
     * @param properties properties map, that was updated and should be persisted (all properties cleared if null)
     */
    private void updatePropertiesInternal(@Nullable Map<String, @Nullable String> properties) {
        boolean propertiesUpdated = false;
        if (properties == null && !this.thing.getProperties().isEmpty()) {
            this.thing.setProperties(Map.of());
            propertiesUpdated = true;
        } else if (properties != null) {
            for (Entry<String, @Nullable String> property : properties.entrySet()) {
                String propertyName = property.getKey();
                String propertyValue = property.getValue();
                String existingPropertyValue = thing.getProperties().get(propertyName);
                if (existingPropertyValue == null || !existingPropertyValue.equals(propertyValue)) {
                    this.thing.setProperty(propertyName, propertyValue);
                    propertiesUpdated = true;
                }
            }
        }
        if (propertiesUpdated) {
            synchronized (this) {
                if (this.callback != null) {
                    this.callback.thingUpdated(thing);
                } else {
                    logger.warn(
                            "Handler {} tried updating its thing's properties although the handler was already disposed.",
                            this.getClass().getSimpleName());
                }
            }
        }
    }

    /**
     * <p>
     * Updates the given property value for the thing that is handled by this thing handler instance. The value is only
     * set for the given property name if there has not been set any value yet or if the value has been changed. If the
     * value of the property to be set is null then the property is removed.
     *
     * This method also informs the framework about the updated thing, which in fact will persists the changes. So, if
     * multiple properties should be changed at the same time, the {@link BaseThingHandler#editProperties()} method
     * should be used.
     *
     * @param name the name of the property to be set
     * @param value the value of the property
     */
    protected void updateProperty(String name, @Nullable String value) {
        updatePropertiesInternal(Collections.singletonMap(name, value));
    }

    /**
     * Returns the bridge of the thing.
     *
     * @return returns the bridge of the thing or null if the thing has no bridge
     */
    protected @Nullable Bridge getBridge() {
        ThingUID bridgeUID = thing.getBridgeUID();
        synchronized (this) {
            if (callback != null) {
                return bridgeUID != null ? callback.getBridge(bridgeUID) : null;
            } else {
                logger.warn(
                        "Handler {} of thing {} tried accessing its bridge although the handler was already disposed.",
                        getClass().getSimpleName(), thing.getUID());
                return null;
            }
        }
    }

    /**
     * Returns whether at least one item is linked for the given channel ID.
     * Will use the thing UID to infer the unique channel UID from the given ID.
     *
     * @param channelId channel ID (must not be null)
     * @return true if at least one item is linked, false otherwise
     */
    protected boolean isLinked(String channelId) {
        ChannelUID channelUID = new ChannelUID(this.getThing().getUID(), channelId);
        return isLinked(channelUID);
    }

    /**
     * Returns whether at least one item is linked for the given UID of the channel.
     *
     * @param channelUID UID of the channel (must not be null)
     * @return true if at least one item is linked, false otherwise
     */
    protected boolean isLinked(ChannelUID channelUID) {
        if (callback != null) {
            return callback.isChannelLinked(channelUID);
        } else {
            logger.warn(
                    "Handler {} of thing {} tried checking if channel {} is linked although the handler was already disposed.",
                    this.getClass().getSimpleName(), channelUID.getThingUID(), channelUID.getId());
            return false;
        }
    }

    /**
     * Returns whether the handler has already been initialized.
     *
     * @return true if handler is initialized, false otherwise
     */
    protected boolean isInitialized() {
        return ThingHandlerHelper.isHandlerInitialized(this);
    }

    @Override
    public void bridgeStatusChanged(ThingStatusInfo bridgeStatusInfo) {
        if (bridgeStatusInfo.getStatus() == ThingStatus.ONLINE
                && getThing().getStatusInfo().getStatusDetail() == ThingStatusDetail.BRIDGE_OFFLINE) {
            updateStatus(ThingStatus.ONLINE);
        } else if (bridgeStatusInfo.getStatus() == ThingStatus.OFFLINE) {
            updateStatus(ThingStatusDetail.BRIDGE_OFFLINE);
        }
    }

    protected void changeThingType(ThingTypeUID thingTypeUID, Configuration configuration) {
        if (this.callback != null) {
            this.callback.migrateThingType(getThing(), thingTypeUID, configuration);
        } else {
            logger.warn("Handler {} tried migrating the thing type although the handler was already disposed.",
                    this.getClass().getSimpleName());
        }
    }
}
