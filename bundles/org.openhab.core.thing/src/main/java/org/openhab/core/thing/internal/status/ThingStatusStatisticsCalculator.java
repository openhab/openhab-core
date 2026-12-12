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
package org.openhab.core.thing.internal.status;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.status.ThingStatusOutage;
import org.openhab.core.thing.status.ThingStatusOutage.Cause;
import org.openhab.core.thing.status.ThingStatusTransition;

/**
 * Derives online periods and outages from recorded transitions.
 * <p>
 * Leaving ONLINE starts an outage unless the new status is an intentional lifecycle state. Those are REMOVING,
 * REMOVED, and UNINITIALIZED for any reason other than an uninitialized bridge, which covers disabling,
 * handler disposal on shutdown or binding reload, and re-initialization after a configuration change.
 * Online periods and outages are closed at the end of each openHAB session, so time in which openHAB was not running
 * is never counted. An outage that starts in a maintenance window is not counted if it ends within the window;
 * otherwise it is counted from the end of the window.
 *
 * @author Arne Seime - Initial contribution
 */
@NonNullByDefault
final class ThingStatusStatisticsCalculator {

    record Interval(Instant start, Instant end) {
    }

    /**
     * An outage as reported, together with the time the Thing actually left ONLINE. The reported start may be later
     * when the outage began in a maintenance window.
     */
    record CountedOutage(ThingStatusOutage outage, Instant departure) {
    }

    record Result(List<CountedOutage> countedOutages, Duration onlineDuration, int onlinePeriods) {
        List<ThingStatusOutage> outages() {
            return countedOutages.stream().map(CountedOutage::outage).toList();
        }
    }

    private ThingStatusStatisticsCalculator() {
    }

    static boolean isLifecycle(ThingStatusInfo info) {
        return switch (info.getStatus()) {
            case REMOVING, REMOVED -> true;
            case UNINITIALIZED -> info.getStatusDetail() != ThingStatusDetail.BRIDGE_UNINITIALIZED;
            default -> false;
        };
    }

    /**
     * @return the cause of an outage when a thing leaves ONLINE for the given status, or {@code null} if leaving
     *         ONLINE for this status is not an outage
     */
    static @Nullable Cause classifyDeparture(ThingStatusInfo to) {
        if (to.getStatus() == ThingStatus.ONLINE || isLifecycle(to)) {
            return null;
        }
        ThingStatusDetail detail = to.getStatusDetail();
        return detail == ThingStatusDetail.BRIDGE_OFFLINE || detail == ThingStatusDetail.BRIDGE_UNINITIALIZED
                ? Cause.BRIDGE
                : Cause.OWN;
    }

    /**
     * A thing needs attention when it is not silenced and either is not online, or has outages that were not
     * dismissed. Disabled things are intentionally offline, and problems caused by a silenced bridge are not reported.
     */
    static boolean needsAttention(ThingStatusInfo current, boolean silenced, boolean bridgeSilenced,
            int unacknowledgedOwnOutages, int unacknowledgedBridgeOutages) {
        if (silenced) {
            return false;
        }
        ThingStatusDetail detail = current.getStatusDetail();
        boolean bridgeCaused = detail == ThingStatusDetail.BRIDGE_OFFLINE
                || detail == ThingStatusDetail.BRIDGE_UNINITIALIZED;
        boolean notOnline = current.getStatus() != ThingStatus.ONLINE && detail != ThingStatusDetail.DISABLED
                && !(bridgeCaused && bridgeSilenced);
        boolean unstable = unacknowledgedOwnOutages > 0 || (unacknowledgedBridgeOutages > 0 && !bridgeSilenced);
        return notOnline || unstable;
    }

    /**
     * @param transitions recorded transitions, oldest first
     * @param sessions periods in which openHAB was running, oldest first; the last one is the running session, whose
     *            end is ignored. If empty, openHAB is assumed to have been running all the time.
     * @param maintenance maintenance windows, ordered by start; they should cover all transitions, as an outage that
     *            started before {@code windowStart} is returned when a maintenance window moves its start into it
     * @param windowStart only outages (re)starting at or after this instant are returned, and online time before it is
     *            not counted
     * @param now the current time
     */
    static Result calculate(List<ThingStatusTransition> transitions, List<Interval> sessions,
            List<Interval> maintenance, Instant windowStart, Instant now) {
        // older transitions may have been pruned, so the status before the first retained one is its from status
        State state = new State(windowStart, transitions.isEmpty() ? null : transitions.getFirst().from());
        int index = 0;
        if (sessions.isEmpty()) {
            state.startSession(transitions.isEmpty() ? now : transitions.getFirst().timestamp());
        } else {
            // transitions before the first known session only establish the initial status
            Instant firstStart = sessions.getFirst().start();
            while (index < transitions.size() && transitions.get(index).timestamp().isBefore(firstStart)) {
                state.apply(transitions.get(index++));
            }
        }
        for (int i = 0; i < sessions.size(); i++) {
            Interval session = sessions.get(i);
            boolean last = i == sessions.size() - 1;
            Instant nextStart = last ? Instant.MAX : sessions.get(i + 1).start();
            state.startSession(session.start());
            Instant end = session.end();
            while (index < transitions.size() && transitions.get(index).timestamp().isBefore(nextStart)) {
                ThingStatusTransition transition = transitions.get(index++);
                // a session closed after a crash ends at its last heartbeat, but may have recorded transitions after it
                if (transition.timestamp().isAfter(end)) {
                    end = transition.timestamp();
                }
                state.apply(transition);
            }
            if (!last) {
                state.endSession(end);
            }
        }
        while (index < transitions.size()) {
            state.apply(transitions.get(index++));
        }
        state.finish(now);
        // maintenance windows can move the start of an outage, so the retention window is applied afterwards
        List<CountedOutage> counted = excludeMaintenance(state.outages, maintenance, now).stream()
                .filter(c -> !c.outage().start().isBefore(windowStart)).toList();
        return new Result(counted, state.online, state.onlinePeriods);
    }

    /**
     * Drops outages that start in a maintenance window and end within it, and moves the start of outages that last
     * beyond the window to its end.
     */
    static List<CountedOutage> excludeMaintenance(List<ThingStatusOutage> outages, List<Interval> maintenance,
            Instant now) {
        List<CountedOutage> result = new ArrayList<>(outages.size());
        for (ThingStatusOutage outage : outages) {
            Instant start = outage.start();
            // windows may overlap or follow each other, so keep moving the start until it is outside all of them
            Interval window;
            while ((window = containing(maintenance, start)) != null) {
                start = window.end();
            }
            if (start.equals(outage.start())) {
                result.add(new CountedOutage(outage, outage.start()));
                continue;
            }
            Instant outageEnd = outage.end();
            Instant end = outageEnd != null ? outageEnd : now;
            if (start.isBefore(end)) {
                result.add(new CountedOutage(
                        new ThingStatusOutage(start, outageEnd, outage.cause(), Duration.between(start, end)),
                        outage.start()));
            }
        }
        return List.copyOf(result);
    }

    static @Nullable Interval containing(List<Interval> intervals, Instant instant) {
        for (Interval interval : intervals) {
            if (!instant.isBefore(interval.start()) && instant.isBefore(interval.end())) {
                return interval;
            }
        }
        return null;
    }

    static @Nullable ThingStatusOutage longest(List<ThingStatusOutage> outages) {
        return outages.stream().max(Comparator.comparing(ThingStatusOutage::duration)).orElse(null);
    }

    private static class State {
        private final Instant windowStart;
        private final List<ThingStatusOutage> outages = new ArrayList<>();
        private boolean running;
        private @Nullable ThingStatusInfo current;
        private @Nullable Instant onlineStart;
        private @Nullable Instant outageStart;
        private Cause outageCause = Cause.OWN;
        private Duration online = Duration.ZERO;
        private int onlinePeriods;

        State(Instant windowStart, @Nullable ThingStatusInfo initial) {
            this.windowStart = windowStart;
            this.current = initial;
        }

        void startSession(Instant start) {
            running = true;
            ThingStatusInfo info = current;
            if (info != null && info.getStatus() == ThingStatus.ONLINE) {
                onlineStart = start;
            }
        }

        void endSession(Instant end) {
            closeOnline(end);
            closeOutage(end);
            running = false;
        }

        void apply(ThingStatusTransition transition) {
            Instant at = transition.timestamp();
            ThingStatusInfo to = transition.to();
            current = to;
            if (!running) {
                return;
            }
            if (to.getStatus() == ThingStatus.ONLINE) {
                closeOutage(at);
                if (onlineStart == null) {
                    onlineStart = at;
                }
                return;
            }
            boolean wasOnline = onlineStart != null;
            closeOnline(at);
            Cause cause = classifyDeparture(to);
            if (wasOnline && cause != null) {
                outageStart = at;
                outageCause = cause;
            } else if (isLifecycle(to)) {
                closeOutage(at);
            }
        }

        void finish(Instant now) {
            closeOnline(now);
            Instant outage = outageStart;
            if (outage != null) {
                outages.add(new ThingStatusOutage(outage, null, outageCause, Duration.between(outage, now)));
            }
            outageStart = null;
        }

        private void closeOnline(Instant at) {
            Instant start = onlineStart;
            if (start != null) {
                Duration period = clipped(start, at);
                online = online.plus(period);
                if (!period.isZero()) {
                    onlinePeriods++;
                }
                onlineStart = null;
            }
        }

        private void closeOutage(Instant at) {
            Instant start = outageStart;
            if (start != null) {
                outages.add(new ThingStatusOutage(start, at, outageCause, Duration.between(start, at)));
                outageStart = null;
            }
        }

        private Duration clipped(Instant start, Instant end) {
            Instant from = start.isBefore(windowStart) ? windowStart : start;
            return end.isAfter(from) ? Duration.between(from, end) : Duration.ZERO;
        }
    }
}
