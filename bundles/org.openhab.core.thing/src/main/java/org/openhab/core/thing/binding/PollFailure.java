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

import java.time.Duration;
import java.util.EnumSet;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.thing.ThingStatusDetail;

/**
 * {@link PollFailure} describes how a polling handler reacts to a failed poll: the detail and the description of the
 * {@code OFFLINE} status, and whether and when to poll again. It is returned by
 * {@link PollingThingHandler#mapFailure(Exception)} and {@link PollingBridgeHandler#mapFailure(Exception)}.
 * <p>
 * The status detail must be one that belongs to {@code OFFLINE}: {@code COMMUNICATION_ERROR},
 * {@code CONFIGURATION_ERROR}, {@code AUTHORIZATION_PENDING}, {@code DUTY_CYCLE}, {@code FIRMWARE_UPDATING} or
 * {@code GONE}. {@code BRIDGE_OFFLINE} is set by the base class and not allowed here. The description is visible to
 * users and must not contain credentials or tokens. It may refer to a translation with {@code @text/}.
 *
 * @author Christian Schreiner - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public final class PollFailure {

    private static final Set<ThingStatusDetail> ALLOWED_DETAILS = EnumSet.of(ThingStatusDetail.COMMUNICATION_ERROR,
            ThingStatusDetail.CONFIGURATION_ERROR, ThingStatusDetail.AUTHORIZATION_PENDING,
            ThingStatusDetail.DUTY_CYCLE, ThingStatusDetail.FIRMWARE_UPDATING, ThingStatusDetail.GONE);

    private final ThingStatusDetail statusDetail;
    private final @Nullable String description;
    private final @Nullable Duration requestedDelay;
    private final boolean stopsPolling;
    private final boolean defect;

    private PollFailure(ThingStatusDetail statusDetail, @Nullable String description, @Nullable Duration requestedDelay,
            boolean stopsPolling, boolean defect) {
        if (!ALLOWED_DETAILS.contains(statusDetail)) {
            throw new IllegalArgumentException("Not a status detail of a failed poll: " + statusDetail);
        }
        this.statusDetail = statusDetail;
        this.description = description;
        this.requestedDelay = requestedDelay;
        this.stopsPolling = stopsPolling;
        this.defect = defect;
    }

    /**
     * Polls again after the normal retry delay, which increases with each consecutive failure.
     *
     * @param statusDetail the detail of the {@code OFFLINE} status
     * @param description the description of the status
     * @return the reaction to the failure
     * @throws IllegalArgumentException if the status detail is not allowed
     */
    public static PollFailure retry(ThingStatusDetail statusDetail, @Nullable String description) {
        return new PollFailure(statusDetail, description, null, false, false);
    }

    /**
     * Polls again after the given delay, for example if a service has answered with {@code Retry-After}. The delay may
     * be longer than the maximum retry delay. Requests to poll earlier, such as a {@code REFRESH} command, are served
     * by that poll. The delay ends early, however, if the Thing is initialized again or its bridge comes back
     * online.
     *
     * @param statusDetail the detail of the {@code OFFLINE} status
     * @param description the description of the status
     * @param delay the delay until the next poll; the normal retry delay is used if it is not positive
     * @return the reaction to the failure
     * @throws IllegalArgumentException if the status detail is not allowed
     */
    public static PollFailure retryAfter(ThingStatusDetail statusDetail, @Nullable String description, Duration delay) {
        return new PollFailure(statusDetail, description, delay.isPositive() ? delay : null, false, false);
    }

    /**
     * Stops polling until the Thing is initialized again, for example after its configuration has been changed. Use
     * this only if polling again cannot succeed before that.
     *
     * @param statusDetail the detail of the {@code OFFLINE} status
     * @param description the description of the status
     * @return the reaction to the failure
     * @throws IllegalArgumentException if the status detail is not allowed
     */
    public static PollFailure stop(ThingStatusDetail statusDetail, @Nullable String description) {
        return new PollFailure(statusDetail, description, null, true, false);
    }

    /** As {@link #retry(ThingStatusDetail, String)}, for an exception that is logged as a defect of the binding. */
    static PollFailure defect(@Nullable String description) {
        return new PollFailure(ThingStatusDetail.COMMUNICATION_ERROR, description, null, false, true);
    }

    ThingStatusDetail statusDetail() {
        return statusDetail;
    }

    @Nullable
    String description() {
        return description;
    }

    /** Returns the delay requested with {@code retryAfter()}, or {@code null} for the normal retry delay. */
    @Nullable
    Duration requestedDelay() {
        return requestedDelay;
    }

    boolean stopsPolling() {
        return stopsPolling;
    }

    boolean isDefect() {
        return defect;
    }
}
