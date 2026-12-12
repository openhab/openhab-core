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
package org.openhab.core.automation.rest.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.auth.Role;
import org.openhab.core.automation.ManagedRuleProvider;
import org.openhab.core.automation.Rule;
import org.openhab.core.automation.RuleManager;
import org.openhab.core.automation.RuleRegistry;
import org.openhab.core.automation.RuleStatus;
import org.openhab.core.automation.RuleStatusDetail;
import org.openhab.core.automation.RuleStatusInfo;
import org.openhab.core.automation.util.RuleBuilder;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.io.rest.internal.DTOMapperImpl;

import jakarta.ws.rs.core.Request;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;

/**
 * Tests for {@link RuleResource}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
public class RuleResourceTest {

    private static final String RULE_SOURCE = "val String GATE_PASSWORD = \"gate-secret\"";
    private static final String ERROR_MESSAGE = "'time' parameter 'error-secret' is not in valid format 'hh:mm'";

    private @Mock @NonNullByDefault({}) RuleManager ruleManagerMock;
    private @Mock @NonNullByDefault({}) RuleRegistry ruleRegistryMock;
    private @Mock @NonNullByDefault({}) ManagedRuleProvider managedRuleProviderMock;
    private @Mock @NonNullByDefault({}) TimeZoneProvider timeZoneProviderMock;
    private @Mock @NonNullByDefault({}) SecurityContext securityContextMock;
    private @Mock @NonNullByDefault({}) Request requestMock;

    private @NonNullByDefault({}) RuleResource ruleResource;

    @BeforeEach
    public void setup() {
        Rule rule = RuleBuilder.create("garage").withName("Open the gate")
                .withConfiguration(new Configuration(Map.of(Rule.SOURCE, RULE_SOURCE))).build();
        when(ruleRegistryMock.stream()).thenAnswer(invocation -> Stream.of(rule));
        when(ruleManagerMock.getStatusInfo("garage")).thenReturn(new RuleStatusInfo(RuleStatus.UNINITIALIZED,
                RuleStatusDetail.HANDLER_INITIALIZING_ERROR, ERROR_MESSAGE));

        ruleResource = new RuleResource(new DTOMapperImpl(), ruleManagerMock, ruleRegistryMock, managedRuleProviderMock,
                timeZoneProviderMock);
    }

    @Test
    public void summaryForUserHasNoConfiguration() throws IOException {
        String summary = getSummary();

        assertThat(summary, containsString("Open the gate"));
        assertThat(summary, containsString("HANDLER_INITIALIZING_ERROR"));
        assertThat(summary, not(containsString("configuration")));
        assertThat(summary, not(containsString("gate-secret")));
        assertThat(summary, not(containsString("error-secret")));
    }

    @Test
    public void summaryForAdminHasConfiguration() throws IOException {
        when(securityContextMock.isUserInRole(Role.ADMIN)).thenReturn(true);

        String summary = getSummary();
        assertThat(summary, containsString("gate-secret"));
        assertThat(summary, containsString("error-secret"));
    }

    private String getSummary() throws IOException {
        Response response = ruleResource.get(securityContextMock, requestMock, null, null, true, false);
        assertThat(response.getStatus(), is(200));
        try (InputStream entity = (InputStream) response.getEntity()) {
            return new String(entity.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
