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

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Tests for {@link ClientExecutorServiceProvider}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
@Timeout(value = 30, unit = TimeUnit.SECONDS)
public class ClientExecutorServiceProviderTest {

    @Test
    public void runsRequestsOnAFewThreads() throws InterruptedException {
        ExecutorService executor = new ClientExecutorServiceProvider().get();
        CountDownLatch release = new CountDownLatch(1);
        try {
            for (int i = 0; i < 3 * ClientExecutorServiceProvider.THREADS; i++) {
                executor.execute(() -> {
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
            }

            ThreadPoolExecutor pool = (ThreadPoolExecutor) executor;
            assertEquals(ClientExecutorServiceProvider.THREADS, pool.getPoolSize());
            assertEquals(2 * ClientExecutorServiceProvider.THREADS, pool.getQueue().size());
        } finally {
            release.countDown();
            executor.shutdown();
        }
    }
}
