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
package org.openhab.core.thing.status;

import java.time.Instant;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.thing.ThingStatusInfo;

/**
 * A recorded change of a thing's status.
 * <p>
 * When the tracker first sees a thing, or sees it in a state that differs from the last recorded one (for example
 * after a restart), it records an observation. For an observation {@code from} may equal {@code to}.
 *
 * @param timestamp when the change was observed
 * @param from the status before the change
 * @param to the status after the change
 *
 * @author Arne Seime - Initial contribution
 * @since 5.3
 */
@NonNullByDefault
public record ThingStatusTransition(Instant timestamp, ThingStatusInfo from, ThingStatusInfo to) {
}
