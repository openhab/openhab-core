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
package org.openhab.core.model.lsp.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.xtext.service.OperationCanceledManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Tests for {@link ReleasingRequestManager}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
@Timeout(value = 30, unit = TimeUnit.SECONDS)
public class ReleasingRequestManagerTest {

    private static final int MAX_QUEUED_REQUESTS = 20;
    private static final int MAX_QUEUED_BYTES = 1000;

    private final OperationCanceledManager operationCanceledManager = new OperationCanceledManager();
    private final AtomicBoolean disconnected = new AtomicBoolean();
    private final ClientSession session = new ClientSession(new ClientLimits(Duration.ofMinutes(1),
            Duration.ofMinutes(1), 2, MAX_QUEUED_REQUESTS, MAX_QUEUED_BYTES, 500, 1000), "test",
            () -> disconnected.set(true));
    private final ReleasingRequestManager requestManager = new ReleasingRequestManager(Executors.newCachedThreadPool(),
            operationCanceledManager, session);

    @AfterEach
    public void afterEach() {
        requestManager.shutdown();
    }

    @Test
    public void resultsOfFinishedReadRequestsAreReleased() throws Exception {
        WeakReference<@Nullable Object> result = new WeakReference<>(
                requestManager.runRead(cancelIndicator -> new Object()).get());

        for (int i = 0; i < 100 && result.get() != null; i++) {
            System.gc();
            Thread.sleep(10);
        }

        assertNull(result.get());
    }

    @Test
    public void writeRequestsCancelRunningReadRequests() throws Exception {
        CompletableFuture<Object> readRequest = startEndlessReadRequest();

        CompletableFuture<String> writeRequest = requestManager.runWrite(() -> "written",
                (cancelIndicator, value) -> value);

        assertEquals("written", writeRequest.get());
        assertTrue(readRequest.isCancelled());
    }

    @Test
    public void shutdownCancelsRunningReadRequests() throws Exception {
        CompletableFuture<Object> readRequest = startEndlessReadRequest();

        requestManager.shutdown();

        assertThrows(CancellationException.class, readRequest::join);
    }

    @Test
    public void disconnectsAClientWithTooManyRequestsInProgress() throws Exception {
        startEndlessReadRequest();
        startEndlessReadRequest();
        assertFalse(disconnected.get());

        CompletableFuture<Object> refused = requestManager.runRead(cancelIndicator -> new Object());

        assertTrue(disconnected.get());
        ExecutionException exception = assertThrows(ExecutionException.class, refused::get);
        assertInstanceOf(ResponseErrorException.class, exception.getCause());
    }

    @Test
    public void countsOnlyReadRequestsTowardsTheLimit() {
        CountDownLatch release = new CountDownLatch(1);
        try {
            requestManager.runWrite(() -> awaitRelease(release), (cancelIndicator, value) -> value);
            for (int i = 0; i < 10; i++) {
                requestManager.runWrite(() -> "change", (cancelIndicator, value) -> value);
            }
            requestManager.runRead(cancelIndicator -> "read");
            requestManager.runRead(cancelIndicator -> "read");
            assertFalse(disconnected.get());

            requestManager.runRead(cancelIndicator -> "read");

            assertTrue(disconnected.get());
        } finally {
            release.countDown();
        }
    }

    @Test
    public void disconnectsAClientWithTooManyRequestsWaiting() throws InterruptedException {
        CountDownLatch release = new CountDownLatch(1);
        try {
            blockQueue(release);
            for (int i = 0; i < MAX_QUEUED_REQUESTS; i++) {
                requestManager.runWrite(() -> "change", (cancelIndicator, value) -> value);
            }
            assertFalse(disconnected.get());

            CompletableFuture<String> refused = requestManager.runWrite(() -> "change",
                    (cancelIndicator, value) -> value);

            assertTrue(disconnected.get());
            ExecutionException exception = assertThrows(ExecutionException.class, refused::get);
            assertInstanceOf(ResponseErrorException.class, exception.getCause());
        } finally {
            release.countDown();
        }
    }

    @Test
    public void disconnectsAClientWithTooLargeRequestsWaiting() throws InterruptedException {
        CountDownLatch release = new CountDownLatch(1);
        try {
            blockQueue(release);
            session.setMessageSize(MAX_QUEUED_BYTES / 2);
            requestManager.runWrite(() -> "change", (cancelIndicator, value) -> value);
            requestManager.runRead(cancelIndicator -> "read");
            assertFalse(disconnected.get());

            session.setMessageSize(1);
            requestManager.runWrite(() -> "change", (cancelIndicator, value) -> value);

            assertTrue(disconnected.get());
        } finally {
            release.countDown();
        }
    }

    @Test
    public void countsCancelledRequestsUntilTheQueueTakesThem() throws InterruptedException {
        CountDownLatch release = new CountDownLatch(1);
        try {
            blockQueue(release);
            for (int i = 0; i < MAX_QUEUED_REQUESTS; i++) {
                assertTrue(requestManager.runRead(cancelIndicator -> "read").cancel(true));
            }
            assertFalse(disconnected.get());

            requestManager.runRead(cancelIndicator -> "read");

            assertTrue(disconnected.get());
        } finally {
            release.countDown();
        }
    }

    @Test
    public void countsTheMessageOfAReadRequestUntilItIsDone() throws InterruptedException {
        session.setMessageSize(MAX_QUEUED_BYTES);
        startEndlessReadRequest();
        assertFalse(disconnected.get());

        session.setMessageSize(1);
        requestManager.runRead(cancelIndicator -> "read");

        assertTrue(disconnected.get());
    }

    @Test
    public void acceptsRequestsAgainOnceAReadRequestIsDone() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        ReleasingRequestManager singleWorkerManager = new ReleasingRequestManager(worker, operationCanceledManager,
                session);
        try {
            session.setMessageSize(MAX_QUEUED_BYTES);
            singleWorkerManager.runRead(cancelIndicator -> "read").get();
            // The worker releases a read request before it takes the next task.
            worker.submit(() -> {
            }).get();

            assertEquals("read", singleWorkerManager.runRead(cancelIndicator -> "read").get());
            assertFalse(disconnected.get());
        } finally {
            singleWorkerManager.shutdown();
        }
    }

    @Test
    public void acceptsRequestsAgainOnceTheQueueHasTakenThem() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        List<Integer> order = Collections.synchronizedList(new ArrayList<>());
        CompletableFuture<Boolean> lastWrite = CompletableFuture.completedFuture(true);
        try {
            blockQueue(release);
            for (int i = 0; i < MAX_QUEUED_REQUESTS; i++) {
                int index = i;
                lastWrite = requestManager.runWrite(() -> order.add(index), (cancelIndicator, value) -> value);
            }
        } finally {
            release.countDown();
        }
        lastWrite.get();
        assertEquals(IntStream.range(0, MAX_QUEUED_REQUESTS).boxed().toList(), order);

        CountDownLatch secondRelease = new CountDownLatch(1);
        try {
            blockQueue(secondRelease);
            for (int i = 0; i < MAX_QUEUED_REQUESTS; i++) {
                requestManager.runWrite(() -> "change", (cancelIndicator, value) -> value);
            }
            assertFalse(disconnected.get());
        } finally {
            secondRelease.countDown();
        }
    }

    @Test
    public void writeRequestsOnlyWaitForTheRequestsSinceThePreviousWrite() throws InterruptedException {
        CountDownLatch release = new CountDownLatch(1);
        try {
            blockQueue(release);
            CompletableFuture<String> firstWrite = requestManager.runWrite(() -> "change",
                    (cancelIndicator, value) -> value);
            for (int i = 0; i < MAX_QUEUED_REQUESTS - 1; i++) {
                requestManager.runWrite(() -> "change", (cancelIndicator, value) -> value);
            }

            // When each write waited for all earlier requests, every write queued behind a long build cost more than
            // the one before. Now only the next write waits for the first one.
            assertTrue(firstWrite.getNumberOfDependents() < 5);
        } finally {
            release.countDown();
        }
    }

    @Test
    public void aRefusedWriteCancelsNothing() throws InterruptedException {
        CountDownLatch release = new CountDownLatch(1);
        try {
            blockQueue(release);
            for (int i = 0; i < MAX_QUEUED_REQUESTS - 1; i++) {
                requestManager.runWrite(() -> "change", (cancelIndicator, value) -> value);
            }
            CompletableFuture<String> read = requestManager.runRead(cancelIndicator -> "read");

            requestManager.runWrite(() -> "change", (cancelIndicator, value) -> value);

            assertTrue(disconnected.get());
            assertFalse(read.isCancelled());
        } finally {
            release.countDown();
        }
    }

    @Test
    public void refusesDocumentsOutsideTheConfigFolderAsCancelled() {
        CompletableFuture<Object> readRequest = requestManager.runRead(cancelIndicator -> {
            throw new MappingUriExtensions.UnmappableUriException("outside");
        });

        assertThrows(CancellationException.class, readRequest::join);
    }

    @Test
    public void waitsForQueuedRequestsAfterShutdown() throws InterruptedException {
        CountDownLatch release = new CountDownLatch(1);
        try {
            requestManager.runWrite(() -> awaitRelease(release), (cancelIndicator, value) -> value);
            requestManager.shutdown();

            assertFalse(requestManager.awaitTermination(Duration.ofMillis(100)));
        } finally {
            release.countDown();
        }
        assertTrue(requestManager.awaitTermination(Duration.ofSeconds(20)));
    }

    /**
     * Keeps the queue thread busy with a write request until the latch is released.
     */
    private void blockQueue(CountDownLatch release) throws InterruptedException {
        CountDownLatch running = new CountDownLatch(1);
        requestManager.runWrite(() -> {
            running.countDown();
            return awaitRelease(release);
        }, (cancelIndicator, value) -> value);
        running.await();
    }

    private static String awaitRelease(CountDownLatch release) {
        try {
            release.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return "released";
    }

    private CompletableFuture<Object> startEndlessReadRequest() throws InterruptedException {
        CountDownLatch readRequestIsRunning = new CountDownLatch(1);
        CompletableFuture<Object> readRequest = requestManager.runRead(cancelIndicator -> {
            readRequestIsRunning.countDown();
            while (true) {
                operationCanceledManager.checkCanceled(cancelIndicator);
                Thread.onSpinWait();
            }
        });
        readRequestIsRunning.await();
        return readRequest;
    }
}
