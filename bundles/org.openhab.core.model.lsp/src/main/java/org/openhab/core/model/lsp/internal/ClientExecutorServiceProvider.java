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

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.xtext.ide.ExecutorServiceProvider;
import org.openhab.core.common.NamedThreadFactory;

import com.google.inject.Singleton;

/**
 * Provides the executor that runs the read requests of one client. Xtext's default starts a thread for every request,
 * and a client that reads its responses slowly would make those threads pile up.
 *
 * @author Dan Cunningham - Initial contribution
 */
@Singleton
@NonNullByDefault
public class ClientExecutorServiceProvider extends ExecutorServiceProvider {

    static final int THREADS = 4;

    @Override
    protected ExecutorService createInstance(@NonNullByDefault({}) String key) {
        return Executors.newFixedThreadPool(THREADS, new NamedThreadFactory("lsp-request", true));
    }
}
