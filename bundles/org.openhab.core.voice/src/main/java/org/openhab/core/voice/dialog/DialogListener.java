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
package org.openhab.core.voice.dialog;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * The listener interface for receiving dialog events, e.g. so a client can display the dialog state.
 * <p>
 * The methods may run on the thread of the dialog trigger or the speech-to-text service, so they must return quickly
 * and must not trigger the dialog. They may still be called just after the dialog was stopped.
 *
 * @author Florian Hotze - Initial contribution
 */
@NonNullByDefault
public interface DialogListener {

    /**
     * Called each time the dialog finishes an interaction, even one without a reply, and when it ignores a trigger
     * because its dialog group is busy. The reply may still be playing.
     */
    default void onIdle() {
    }
}
