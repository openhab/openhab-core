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
package org.openhab.core.io.rest.sitemap.internal;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.events.EventFilter;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.items.ItemNotFoundException;
import org.openhab.core.items.events.ItemEventFactory;
import org.openhab.core.library.items.SwitchItem;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.sitemap.Widget;
import org.openhab.core.ui.items.ItemUIRegistry;

/**
 * Test cases for the event filter of {@link WidgetsChangeListener}
 *
 * @author Thomas Leber - Initial contribution
 */
@NonNullByDefault
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
public class WidgetsChangeListenerTest {

    private @Mock @NonNullByDefault({}) ItemUIRegistry itemUIRegistryMock;
    private @Mock @NonNullByDefault({}) TimeZoneProvider timeZoneProviderMock;

    @Test
    public void filterAcceptsOnlyItemsOnThePage() throws ItemNotFoundException {
        WidgetsChangeListener listener = new WidgetsChangeListener("sitemap", "page", itemUIRegistryMock,
                timeZoneProviderMock, List.of(widget("OnPage")));
        EventFilter filter = Objects.requireNonNull(listener.getEventFilter());

        assertTrue(filter.apply(changed("OnPage")));
        assertFalse(filter.apply(changed("Elsewhere")));
    }

    @Test
    public void filterFollowsSitemapContentChange() throws ItemNotFoundException {
        WidgetsChangeListener listener = new WidgetsChangeListener("sitemap", "page", itemUIRegistryMock,
                timeZoneProviderMock, List.of(widget("Old")));
        EventFilter filter = Objects.requireNonNull(listener.getEventFilter());

        listener.sitemapContentChanged(List.of(widget("New")));

        assertTrue(filter.apply(changed("New")));
        assertFalse(filter.apply(changed("Old")));
    }

    private Widget widget(String itemName) throws ItemNotFoundException {
        Widget widget = mock(Widget.class);
        when(widget.getItem()).thenReturn(itemName);
        when(itemUIRegistryMock.getItem(itemName)).thenReturn(new SwitchItem(itemName));
        return widget;
    }

    private static org.openhab.core.events.Event changed(String itemName) {
        return ItemEventFactory.createStateChangedEvent(itemName, OnOffType.ON, OnOffType.OFF, null, null, null);
    }
}
