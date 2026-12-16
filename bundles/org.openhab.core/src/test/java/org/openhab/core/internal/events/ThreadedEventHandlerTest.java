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
package org.openhab.core.internal.events;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openhab.core.events.Event;
import org.openhab.core.events.EventFactory;
import org.openhab.core.events.EventFilter;
import org.openhab.core.events.EventSubscriber;

/**
 * Tests that the {@link ThreadedEventHandler} keeps dispatching events after handling one event failed.
 *
 * @author Florian Hotze - Initial contribution
 */
@NonNullByDefault
public class ThreadedEventHandlerTest {

    private static final String TYPE = "TestEvent";
    private static final String TOPIC = "openhab/test";
    private static final String BAD_PAYLOAD = "bad";
    private static final String GOOD_PAYLOAD = "good";
    private static final long TIMEOUT_SECONDS = 10;

    private final Event badEvent = mock(Event.class);
    private final Event goodEvent = mock(Event.class);
    private final EventFactory eventFactory = mock(EventFactory.class);
    private final TestSubscriber subscriber = new TestSubscriber();
    private final ThreadedEventHandler eventHandler = new ThreadedEventHandler(Map.of(TYPE, Set.of(subscriber)),
            Map.of(TYPE, eventFactory));

    static Stream<Supplier<Throwable>> failures() {
        return Stream.of(OutOfMemoryError::new, StackOverflowError::new, NoClassDefFoundError::new, InternalError::new,
                AssertionError::new, IllegalStateException::new);
    }

    @BeforeEach
    public void setUp() throws Exception {
        when(eventFactory.createEvent(eq(TYPE), eq(TOPIC), eq(BAD_PAYLOAD), isNull())).thenReturn(badEvent);
        when(eventFactory.createEvent(eq(TYPE), eq(TOPIC), eq(GOOD_PAYLOAD), isNull())).thenReturn(goodEvent);
        eventHandler.open();
    }

    @AfterEach
    public void tearDown() {
        assertTimeoutPreemptively(Duration.ofSeconds(TIMEOUT_SECONDS), eventHandler::close);
    }

    @ParameterizedTest
    @MethodSource("failures")
    public void eventsAreDispatchedAfterEventFactoryFailed(Supplier<Throwable> failure) throws Exception {
        when(eventFactory.createEvent(eq(TYPE), eq(TOPIC), eq(BAD_PAYLOAD), isNull())).thenThrow(failure.get());

        assertGoodEventIsDispatchedAfterBadEvent();
    }

    @ParameterizedTest
    @MethodSource("failures")
    public void eventsAreDispatchedAfterEventFilterFailed(Supplier<Throwable> failure) throws Exception {
        subscriber.filter = event -> {
            if (badEvent.equals(event)) {
                throwUnchecked(failure.get());
            }
            return true;
        };

        assertGoodEventIsDispatchedAfterBadEvent();
    }

    @ParameterizedTest
    @MethodSource("failures")
    public void eventsAreDispatchedAfterEventSubscriberFailed(Supplier<Throwable> failure) throws Exception {
        subscriber.failure = failure.get();

        assertGoodEventIsDispatchedAfterBadEvent();
    }

    @Test
    public void eventsAreDispatchedAfterRepeatedFailures() throws Exception {
        when(eventFactory.createEvent(eq(TYPE), eq(TOPIC), eq(BAD_PAYLOAD), isNull()))
                .thenThrow(new OutOfMemoryError());

        for (int i = 0; i < 3; i++) {
            assertGoodEventIsDispatchedAfterBadEvent();
        }
    }

    private void assertGoodEventIsDispatchedAfterBadEvent() throws InterruptedException {
        eventHandler.handleEvent(osgiEvent(BAD_PAYLOAD));
        eventHandler.handleEvent(osgiEvent(GOOD_PAYLOAD));

        // events are dispatched in order, so receiving the good event means that the bad one has been handled
        Event received;
        do {
            received = subscriber.received.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            assertNotNull(received, "Event was not dispatched");
        } while (!goodEvent.equals(received));
    }

    private static org.osgi.service.event.Event osgiEvent(String payload) {
        return new org.osgi.service.event.Event(TOPIC, Map.of(OSGiEventPublisher.TYPE, TYPE, OSGiEventPublisher.TOPIC,
                TOPIC, OSGiEventPublisher.PAYLOAD, payload));
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void throwUnchecked(Throwable t) throws T {
        throw (T) t;
    }

    private class TestSubscriber implements EventSubscriber {
        private final BlockingQueue<Event> received = new LinkedBlockingQueue<>();
        private volatile @Nullable EventFilter filter;
        private volatile @Nullable Throwable failure;

        @Override
        public Set<String> getSubscribedEventTypes() {
            return Set.of(TYPE);
        }

        @Override
        public @Nullable EventFilter getEventFilter() {
            return filter;
        }

        @Override
        public void receive(Event event) {
            Throwable failure = this.failure;
            if (badEvent.equals(event) && failure != null) {
                throwUnchecked(failure);
            }
            received.add(event);
        }
    }
}
