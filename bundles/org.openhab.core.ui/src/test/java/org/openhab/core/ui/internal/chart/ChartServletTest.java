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
package org.openhab.core.ui.internal.chart;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.awt.image.BufferedImage;
import java.time.ZoneId;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.auth.AuthenticationException;
import org.openhab.core.auth.Role;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.io.rest.auth.AuthFilter;
import org.openhab.core.ui.chart.ChartProvider;
import org.openhab.core.ui.chart.ChartProvider.ImageType;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.ws.rs.core.SecurityContext;

/**
 * Tests that the {@link ChartServlet} only serves charts to requests with the user role.
 *
 * @author Dan Cunningham - Initial contribution
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@NonNullByDefault
public class ChartServletTest {

    private static final String ITEM_NAME = "FrontDoor";

    private @NonNullByDefault({}) ChartServlet servlet;

    private @Mock @NonNullByDefault({}) TimeZoneProvider timeZoneProviderMock;
    private @Mock @NonNullByDefault({}) AuthFilter authFilterMock;
    private @Mock @NonNullByDefault({}) SecurityContext securityContextMock;
    private @Mock @NonNullByDefault({}) ChartProvider chartProviderMock;
    private @Mock @NonNullByDefault({}) HttpServletRequest requestMock;
    private @Mock @NonNullByDefault({}) HttpServletResponse responseMock;
    private @Mock @NonNullByDefault({}) ServletOutputStream outputStreamMock;

    @BeforeEach
    public void setUp() throws Exception {
        when(timeZoneProviderMock.getTimeZone()).thenReturn(ZoneId.of("UTC"));
        when(chartProviderMock.getName()).thenReturn("default");
        when(chartProviderMock.getChartType()).thenReturn(ImageType.png);
        when(chartProviderMock.createChart(any(), any(), any(), any(), anyInt(), anyInt(), any(), any(), any(), any(),
                any(), any())).thenReturn(new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB));
        when(requestMock.getParameter("items")).thenReturn(ITEM_NAME);
        when(responseMock.getOutputStream()).thenReturn(outputStreamMock);
        when(securityContextMock.isUserInRole(Role.USER)).thenReturn(true);
        when(authFilterMock.getSecurityContext(any(HttpServletRequest.class), anyBoolean()))
                .thenReturn(securityContextMock);

        servlet = new ChartServlet(timeZoneProviderMock, authFilterMock);
        servlet.addChartProvider(chartProviderMock);
    }

    @AfterEach
    public void tearDown() {
        servlet.removeChartProvider(chartProviderMock);
    }

    @Test
    public void chartIsServedToRequestWithUserRole() throws Exception {
        servlet.doGet(requestMock, responseMock);

        verify(chartProviderMock).createChart(any(), any(), any(), any(), anyInt(), anyInt(), eq(ITEM_NAME), any(),
                any(), any(), any(), any());
        verify(responseMock, never()).sendError(anyInt());
        verify(responseMock, never()).sendError(anyInt(), anyString());
    }

    @Test
    public void chartIsServedToRequestWithAdminRole() throws Exception {
        when(securityContextMock.isUserInRole(Role.USER)).thenReturn(false);
        when(securityContextMock.isUserInRole(Role.ADMIN)).thenReturn(true);

        servlet.doGet(requestMock, responseMock);

        verify(chartProviderMock).createChart(any(), any(), any(), any(), anyInt(), anyInt(), eq(ITEM_NAME), any(),
                any(), any(), any(), any());
    }

    @Test
    public void tokenMayBePassedInQuery() throws Exception {
        servlet.doGet(requestMock, responseMock);

        verify(authFilterMock).getSecurityContext(requestMock, true);
    }

    @Test
    public void chartIsRefusedToRequestWithoutUserRole() throws Exception {
        when(authFilterMock.getSecurityContext(any(HttpServletRequest.class), anyBoolean())).thenReturn(null);

        servlet.doGet(requestMock, responseMock);

        verify(responseMock).sendError(HttpServletResponse.SC_UNAUTHORIZED);
        verifyNoChart();
    }

    @Test
    public void chartIsRefusedToRequestWithInvalidCredentials() throws Exception {
        when(authFilterMock.getSecurityContext(any(HttpServletRequest.class), anyBoolean()))
                .thenThrow(new AuthenticationException("invalid token"));

        servlet.doGet(requestMock, responseMock);

        verify(responseMock).sendError(HttpServletResponse.SC_UNAUTHORIZED);
        verifyNoChart();
    }

    @Test
    public void unknownItemIsNotTestedWithoutUserRole() throws Exception {
        when(authFilterMock.getSecurityContext(any(HttpServletRequest.class), anyBoolean())).thenReturn(null);
        when(requestMock.getParameter("items")).thenReturn("Unknown");

        servlet.doGet(requestMock, responseMock);

        verify(responseMock).sendError(HttpServletResponse.SC_UNAUTHORIZED);
        verify(responseMock, never()).sendError(eq(HttpServletResponse.SC_BAD_REQUEST), anyString());
        verifyNoChart();
    }

    private void verifyNoChart() throws Exception {
        verify(chartProviderMock, never()).createChart(any(), any(), any(), any(), anyInt(), anyInt(), any(), any(),
                any(), any(), any(), any());
        verify(chartProviderMock, never()).createChart(any(), any(), any(), any(), anyInt(), anyInt(), any(), any(),
                any(), any(), any());
    }
}
