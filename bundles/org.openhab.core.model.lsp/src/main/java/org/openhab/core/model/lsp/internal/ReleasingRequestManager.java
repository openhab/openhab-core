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

import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.eclipse.xtext.ide.server.concurrent.AbstractRequest;
import org.eclipse.xtext.ide.server.concurrent.ReadRequest;
import org.eclipse.xtext.ide.server.concurrent.RequestManager;
import org.eclipse.xtext.ide.server.concurrent.WriteRequest;
import org.eclipse.xtext.service.OperationCanceledManager;
import org.eclipse.xtext.util.CancelIndicator;
import org.eclipse.xtext.xbase.lib.Functions.Function0;
import org.eclipse.xtext.xbase.lib.Functions.Function1;
import org.eclipse.xtext.xbase.lib.Functions.Function2;
import org.openhab.core.model.lsp.internal.MappingUriExtensions.UnmappableUriException;

import com.google.inject.Inject;
import com.google.inject.Singleton;

/**
 * Request manager that forgets requests once they are done, and disconnects a client with too many read requests in
 * progress or too many requests waiting in its queue. Xtext's {@link RequestManager} keeps every request and its
 * result until the next write request, so a client that only reads could fill the heap.
 *
 * @author Dan Cunningham - Initial contribution
 */
@Singleton
@NonNullByDefault
public class ReleasingRequestManager extends RequestManager {

    private final Set<AbstractRequest<?>> pendingRequests = ConcurrentHashMap.newKeySet();
    private final AtomicInteger pendingReads = new AtomicInteger();
    private final AtomicInteger queuedRequests = new AtomicInteger();
    private final AtomicLong queuedBytes = new AtomicLong();
    private final CountDownLatch queueEnd = new CountDownLatch(1);
    private final ClientSession session;
    private boolean shutDown;

    @Inject
    public ReleasingRequestManager(ExecutorService parallel, OperationCanceledManager operationCanceledManager,
            ClientSession session) {
        super(parallel, operationCanceledManager);
        this.session = session;
    }

    @Override
    public synchronized <V> CompletableFuture<V> runRead(
            @NonNullByDefault({}) Function1<? super CancelIndicator, ? extends V> cancellable) {
        // Writes are not counted here, since an editor sends one for each change while a long build holds up the queue.
        if (pendingReads.get() >= session.limits().maxRequests()) {
            return refuse("it has too many requests in progress");
        }
        int size = session.messageSize();
        if (!enqueue(size)) {
            return refuse("it has too many requests waiting");
        }
        return submit(new ReadRequest<V>(this, cancellable, getParallelExecutorService()) {
            @Override
            public void run() {
                // The queue thread only hands the request over to the parallel executor, where it waits for a free
                // thread. A request that was cancelled while it waited in the queue is done already.
                get().whenComplete((result, throwable) -> dequeue(size));
                super.run();
            }
        });
    }

    @Override
    public synchronized <U, V> CompletableFuture<V> runWrite(
            @NonNullByDefault({}) Function0<? extends U> nonCancellable,
            @NonNullByDefault({}) Function2<? super CancelIndicator, ? super U, ? extends V> cancellable) {
        int size = session.messageSize();
        // Checked before cancel(), so a refused write cancels nothing.
        if (!enqueue(size)) {
            return refuse("it has too many requests waiting");
        }
        return submit(new WriteRequest<U, V>(this, nonCancellable, cancellable, cancel()) {
            @Override
            public void run() {
                dequeue(size);
                super.run();
            }
        });
    }

    /**
     * Counts a request for as long as it keeps the parameters of its message, also when it has been cancelled. A write
     * request is counted until the queue thread takes it, and a read request until it is done.
     *
     * @param size the size of the message the request was created for
     * @return false if the client has too many requests waiting
     */
    private boolean enqueue(int size) {
        ClientLimits limits = session.limits();
        if (queuedRequests.get() >= limits.maxQueuedRequests() || queuedBytes.get() + size > limits.maxQueuedBytes()) {
            return false;
        }
        queuedRequests.incrementAndGet();
        queuedBytes.addAndGet(size);
        return true;
    }

    private void dequeue(int size) {
        queuedRequests.decrementAndGet();
        queuedBytes.addAndGet(-size);
    }

    private <V> CompletableFuture<V> refuse(String reason) {
        session.disconnect(reason);
        return CompletableFuture.failedFuture(new ResponseErrorException(
                new ResponseError(ResponseErrorCode.RequestFailed, "Too many requests", null)));
    }

    @Override
    protected void addRequest(@NonNullByDefault({}) AbstractRequest<?> request) {
        boolean read = request instanceof ReadRequest;
        pendingRequests.add(request);
        if (read) {
            pendingReads.incrementAndGet();
        }
        request.get().whenComplete((result, throwable) -> {
            pendingRequests.remove(request);
            if (read) {
                pendingReads.decrementAndGet();
            }
        });
    }

    /**
     * Cancels the requests since the last write request, as Xtext does. Earlier requests were cancelled by that write
     * request, which waits for them and runs before the next one.
     */
    @Override
    protected @NonNullByDefault({}) CompletableFuture<Void> cancel() {
        List<CompletableFuture<?>> cancelled = new ArrayList<>();
        for (Iterator<AbstractRequest<?>> iterator = pendingRequests.iterator(); iterator.hasNext();) {
            AbstractRequest<?> request = iterator.next();
            iterator.remove();
            request.cancel();
            cancelled.add(request.get());
        }
        return CompletableFuture.allOf(cancelled.toArray(CompletableFuture<?>[]::new));
    }

    @Override
    protected boolean isCancelException(@NonNullByDefault({}) Throwable t) {
        Throwable cause = t instanceof CompletionException ? t.getCause() : t;
        // An editor sends requests for every document it has open, so a document outside the config folder must not
        // log an error each time.
        return cause instanceof UnmappableUriException || super.isCancelException(t);
    }

    @Override
    public synchronized void shutdown() {
        if (!shutDown) {
            shutDown = true;
            // Xtext keeps running the queued requests after shutdown, and this one runs after all of them.
            submitRequest(new WriteRequest<@Nullable Void, @Nullable Void>(this, () -> {
                queueEnd.countDown();
                return null;
            }, (cancelIndicator, nothing) -> null, CompletableFuture.completedFuture(null)));
        }
        super.shutdown();
    }

    /**
     * Waits until the requests that were queued or running at {@link #shutdown()} are done.
     *
     * @return false if some are still running after the timeout
     */
    boolean awaitTermination(Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        return queueEnd.await(timeout.toNanos(), TimeUnit.NANOSECONDS)
                && getParallelExecutorService().awaitTermination(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
    }
}
