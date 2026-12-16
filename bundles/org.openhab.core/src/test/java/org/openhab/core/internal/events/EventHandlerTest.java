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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openhab.core.events.Event;
import org.openhab.core.events.EventFactory;
import org.openhab.core.events.EventSubscriber;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * Tests that the {@link EventHandler} keeps track of events whose subscriber failed.
 *
 * @author Florian Hotze - Initial contribution
 */
@NonNullByDefault
public class EventHandlerTest {

    private static final String TYPE = "TestEvent";
    private static final String TOPIC = "openhab/test";
    private static final String BAD_PAYLOAD = "bad";
    private static final String GOOD_PAYLOAD = "good";
    private static final long TIMEOUT_SECONDS = 10;
    // more than the number of queued events above which EventHandler warns
    private static final int FAILED_EVENTS = 5_100;
    private static final int BATCH_SIZE = 1_000;

    private final Event badEvent = mock(Event.class);
    private final Event goodEvent = mock(Event.class);
    private final EventFactory eventFactory = mock(EventFactory.class);
    private final TestSubscriber subscriber = new TestSubscriber();
    private final EventHandler eventHandler = new EventHandler(Map.of(TYPE, Set.of(subscriber)),
            Map.of(TYPE, eventFactory));
    private final Logger logger = (Logger) LoggerFactory.getLogger(EventHandler.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    static Stream<Supplier<Throwable>> failures() {
        return Stream.of(OutOfMemoryError::new, StackOverflowError::new, IllegalStateException::new,
                // logging the failure fails as well
                EventHandlerTest::errorWhoseMessageFails);
    }

    @BeforeEach
    public void setUp() throws Exception {
        when(eventFactory.createEvent(eq(TYPE), eq(TOPIC), eq(BAD_PAYLOAD), isNull())).thenReturn(badEvent);
        when(eventFactory.createEvent(eq(TYPE), eq(TOPIC), eq(GOOD_PAYLOAD), isNull())).thenReturn(goodEvent);
        appender.start();
        logger.addAppender(appender);
        // keep the expected failures out of the build output
        logger.setAdditive(false);
    }

    @AfterEach
    public void tearDown() {
        logger.detachAppender(appender);
        logger.setAdditive(true);
        assertTimeoutPreemptively(Duration.ofSeconds(TIMEOUT_SECONDS), eventHandler::close);
    }

    @ParameterizedTest
    @MethodSource("failures")
    public void failedEventsDoNotRemainQueued(Supplier<Throwable> failure) throws Exception {
        subscriber.failure = failure;

        int sent = 0;
        while (sent < FAILED_EVENTS) {
            assertTimeoutPreemptively(Duration.ofSeconds(TIMEOUT_SECONDS), () -> {
                for (int i = 0; i < BATCH_SIZE; i++) {
                    eventHandler.handleEvent(osgiEvent(BAD_PAYLOAD));
                }
                eventHandler.handleEvent(osgiEvent(GOOD_PAYLOAD));
                // events are dispatched in order, so receiving the good event means that the bad ones were handled
                assertEquals(goodEvent, subscriber.received.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS),
                        "Event was not dispatched");
            });
            sent += BATCH_SIZE;
        }

        // a failed event that is still counted as queued would make the queue appear to exceed its limit
        List<String> warnings = appender.list.stream().filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage).filter(message -> message.contains("exceeds")).toList();
        assertEquals(List.of(), warnings);
        assertEquals(sent, subscriber.failed.get());
    }

    private static org.osgi.service.event.Event osgiEvent(String payload) {
        return new org.osgi.service.event.Event(TOPIC, Map.of(OSGiEventPublisher.TYPE, TYPE, OSGiEventPublisher.TOPIC,
                TOPIC, OSGiEventPublisher.PAYLOAD, payload));
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void throwUnchecked(Throwable t) throws T {
        throw (T) t;
    }

    private static Error errorWhoseMessageFails() {
        Error error = mock(Error.class);
        when(error.getMessage()).thenThrow(new OutOfMemoryError());
        return error;
    }

    private class TestSubscriber implements EventSubscriber {
        private final BlockingQueue<Event> received = new LinkedBlockingQueue<>();
        private volatile @Nullable Supplier<Throwable> failure;
        private final AtomicInteger failed = new AtomicInteger();

        @Override
        public Set<String> getSubscribedEventTypes() {
            return Set.of(TYPE);
        }

        @Override
        public void receive(Event event) {
            Supplier<Throwable> failure = this.failure;
            if (badEvent.equals(event) && failure != null) {
                failed.incrementAndGet();
                throwUnchecked(failure.get());
            }
            received.add(event);
        }
    }
}
