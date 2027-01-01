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

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.awt.image.BufferedImage;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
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
 * Tests that the {@link ChartServlet} only serves charts to requests with the user role and limits the size and number
 * of the charts it renders.
 *
 * @author Dan Cunningham - Initial contribution
 * @author Holger Friedrich - Add tests for chart size and concurrent requests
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

    @ParameterizedTest
    @CsvSource({ "3840, 2160", "7680, 4320", "8192, 4320", "4320, 8192" })
    public void chartForUpToFour4kScreensIsServed(String width, String height) throws Exception {
        when(requestMock.getParameter("w")).thenReturn(width);
        when(requestMock.getParameter("h")).thenReturn(height);

        servlet.doGet(requestMock, responseMock);

        verify(chartProviderMock).createChart(any(), any(), any(), any(), eq(Integer.parseInt(height)),
                eq(Integer.parseInt(width)), any(), any(), any(), any(), any(), any());
        verify(responseMock, never()).sendError(anyInt(), anyString());
    }

    @ParameterizedTest
    @CsvSource({ "30000, 30000", "8192, 4321", "8193, 1", "1, 8193", "65536, 65536", "1, 1e300", "0, 240",
            "-30000, -30000" })
    public void chartWithInvalidSizeIsRefused(String width, String height) throws Exception {
        when(requestMock.getParameter("w")).thenReturn(width);
        when(requestMock.getParameter("h")).thenReturn(height);

        servlet.doGet(requestMock, responseMock);

        verify(responseMock).sendError(eq(HttpServletResponse.SC_BAD_REQUEST), anyString());
        verifyNoChart();
    }

    @Test
    public void maxWidthDoesNotDisableTheHeightLimit() throws Exception {
        servlet.activate(Map.of("maxWidth", "1000"));
        when(requestMock.getParameter("w")).thenReturn("1");
        when(requestMock.getParameter("h")).thenReturn("600000000");

        servlet.doGet(requestMock, responseMock);

        verify(responseMock).sendError(eq(HttpServletResponse.SC_BAD_REQUEST), anyString());
        verifyNoChart();
    }

    @Test
    public void chartWithTooLargeDpiIsRefused() throws Exception {
        when(requestMock.getParameter("dpi")).thenReturn(Integer.toString(ChartServlet.MAX_DPI + 1));

        servlet.doGet(requestMock, responseMock);

        verify(responseMock).sendError(eq(HttpServletResponse.SC_BAD_REQUEST), anyString());
        verifyNoChart();
    }

    @ParameterizedTest
    @ValueSource(strings = { "Y", "10Y", "99Y", "50Y-49Y" })
    public void chartForLongPeriodIsServed(String period) throws Exception {
        when(requestMock.getParameter("period")).thenReturn(period);

        servlet.doGet(requestMock, responseMock);

        verify(chartProviderMock).createChart(any(), any(), any(), any(), anyInt(), anyInt(), any(), any(), any(),
                any(), any(), any());
        verify(responseMock, never()).sendError(anyInt(), anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = { "100Y", "1000000Y", "60Y-60Y", "-1000000Y", "P1200M" })
    public void chartForTooLongPeriodIsRefused(String period) throws Exception {
        when(requestMock.getParameter("period")).thenReturn(period);

        servlet.doGet(requestMock, responseMock);

        verify(responseMock).sendError(eq(HttpServletResponse.SC_BAD_REQUEST), anyString());
        verifyNoChart();
    }

    @Test
    public void chartForTooLongTimeRangeIsRefused() throws Exception {
        when(requestMock.getParameter("begin")).thenReturn("000101010000");
        when(requestMock.getParameter("end")).thenReturn("999912312359");

        servlet.doGet(requestMock, responseMock);

        verify(responseMock).sendError(eq(HttpServletResponse.SC_BAD_REQUEST), anyString());
        verifyNoChart();
    }

    @Test
    public void requestAboveThePixelBudgetIsRefused() throws Exception {
        whileRendering(1, "8192", "4320", () -> {
            servlet.doGet(requestMock, responseMock);
            verify(responseMock).sendError(eq(ChartServlet.SC_TOO_MANY_REQUESTS), anyString());
        });

        // The budget is available again, although the blocked request has failed
        servlet.doGet(requestMock, responseMock);
        verify(responseMock).sendError(eq(HttpServletResponse.SC_BAD_REQUEST), anyString());
    }

    @Test
    public void manySmallChartsAreRenderedAtTheSameTime() throws Exception {
        // As many as there are threads in the HTTP server of the distribution
        whileRendering(50, "480", "240", () -> {
        });
    }

    @Test
    public void clientThatReadsSlowlyDoesNotBlockOtherRequests() throws Exception {
        when(requestMock.getParameter("w")).thenReturn("8192");
        when(requestMock.getParameter("h")).thenReturn("4320");
        HttpServletResponse slowResponseMock = mock(HttpServletResponse.class);
        when(slowResponseMock.getOutputStream()).thenAnswer(invocation -> {
            servlet.doGet(requestMock, responseMock);
            return outputStreamMock;
        });

        servlet.doGet(requestMock, slowResponseMock);

        verify(responseMock, never()).sendError(anyInt(), anyString());
        verify(responseMock).setContentType("image/png");
    }

    private interface Action {
        void run() throws Exception;
    }

    /**
     * Runs an action while the given number of requests is being rendered. These requests fail afterwards.
     */
    private void whileRendering(int requestCount, String width, String height, Action action) throws Exception {
        when(requestMock.getParameter("w")).thenReturn(width);
        when(requestMock.getParameter("h")).thenReturn(height);
        CountDownLatch rendering = new CountDownLatch(requestCount);
        CountDownLatch finish = new CountDownLatch(1);
        when(chartProviderMock.createChart(any(), any(), any(), any(), anyInt(), anyInt(), any(), any(), any(), any(),
                any(), any())).thenAnswer(invocation -> {
                    rendering.countDown();
                    finish.await(60, TimeUnit.SECONDS);
                    throw new IllegalArgumentException("test");
                });

        ExecutorService executor = Executors.newFixedThreadPool(requestCount);
        try {
            List<Future<?>> requests = new ArrayList<>();
            for (int i = 0; i < requestCount; i++) {
                requests.add(executor.submit(() -> {
                    servlet.doGet(requestMock, mock(HttpServletResponse.class));
                    return null;
                }));
            }
            assertTrue(rendering.await(30, TimeUnit.SECONDS), "requests did not start to render");

            action.run();

            finish.countDown();
            for (Future<?> future : requests) {
                future.get(30, TimeUnit.SECONDS);
            }
        } finally {
            finish.countDown();
            executor.shutdownNow();
        }
    }

    private void verifyNoChart() throws Exception {
        verify(chartProviderMock, never()).createChart(any(), any(), any(), any(), anyInt(), anyInt(), any(), any(),
                any(), any(), any(), any());
        verify(chartProviderMock, never()).createChart(any(), any(), any(), any(), anyInt(), anyInt(), any(), any(),
                any(), any(), any());
    }
}
