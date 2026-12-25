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
package org.openhab.core.tools.i18n.plugin;

import static org.hamcrest.CoreMatchers.*;
import static org.hamcrest.MatcherAssert.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.apache.maven.plugin.logging.SystemStreamLog;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openhab.core.addon.internal.xml.AddonInfoXmlResult;

/**
 * Tests {@link BundleInfoReader}.
 *
 * @author Wouter Born - Initial contribution
 */
@NonNullByDefault
public class BundleInfoReaderTest {

    @Test
    public void readBindingInfo() throws IOException {
        BundleInfoReader reader = new BundleInfoReader(new SystemStreamLog());
        BundleInfo bundleInfo = reader.readBundleInfo(Path.of("src/test/resources/acmeweather.bundle/OH-INF"));

        AddonInfoXmlResult addonInfoXml = bundleInfo.getAddonInfoXml();
        assertThat(addonInfoXml, is(notNullValue()));
        if (addonInfoXml != null) {
            assertThat(addonInfoXml.addonInfo().getName(), is("ACME Weather Binding"));
            assertThat(addonInfoXml.addonInfo().getDescription(),
                    is("ACME Weather - Current weather and forecasts in your city."));
        }

        assertThat(bundleInfo.getAddonId(), is("acmeweather"));
        assertThat(bundleInfo.getChannelGroupTypesXml().size(), is(1));
        assertThat(bundleInfo.getChannelTypesXml().size(), is(2));
        assertThat(bundleInfo.getConfigDescriptions().size(), is(1));
        assertThat(bundleInfo.getThingTypesXml().size(), is(2));
        assertThat(bundleInfo.getModuleTypesJson().size(), is(2));
        assertThat(bundleInfo.getRuleTemplateJson().size(), is(0));
    }

    @Test
    public void readGenericBundleInfo() throws IOException {
        BundleInfoReader reader = new BundleInfoReader(new SystemStreamLog());
        BundleInfo bundleInfo = reader.readBundleInfo(Path.of("src/test/resources/acmetts.bundle/OH-INF"));

        assertThat(bundleInfo.getAddonInfoXml(), is(nullValue()));
        assertThat(bundleInfo.getAddonId(), is(""));
        assertThat(bundleInfo.getChannelGroupTypesXml().size(), is(0));
        assertThat(bundleInfo.getChannelTypesXml().size(), is(0));
        assertThat(bundleInfo.getConfigDescriptions().size(), is(1));
        assertThat(bundleInfo.getThingTypesXml().size(), is(0));
        assertThat(bundleInfo.getModuleTypesJson().size(), is(0));
        assertThat(bundleInfo.getRuleTemplateJson().size(), is(0));
    }

    @Test
    public void readPathWithoutAnyInfo() throws IOException {
        BundleInfoReader reader = new BundleInfoReader(new SystemStreamLog());
        BundleInfo bundleInfo = reader.readBundleInfo(Path.of("src/test/resources/infoless.bundle/OH-INF"));

        assertThat(bundleInfo.getAddonInfoXml(), is(nullValue()));
        assertThat(bundleInfo.getAddonId(), is(""));
        assertThat(bundleInfo.getChannelGroupTypesXml().size(), is(0));
        assertThat(bundleInfo.getChannelTypesXml().size(), is(0));
        assertThat(bundleInfo.getConfigDescriptions().size(), is(0));
        assertThat(bundleInfo.getThingTypesXml().size(), is(0));
        assertThat(bundleInfo.getModuleTypesJson().size(), is(0));
        assertThat(bundleInfo.getRuleTemplateJson().size(), is(0));
    }

    @Test
    public void readRuleTemplateArray(@TempDir Path ohinfPath) throws IOException {
        assertThat(readRuleTemplateUids(ohinfPath, """
                [
                    { "uid": "template1", "tags": ["tag"], "triggers": [{ "id": "1" }] },
                    { "uid": "template2" }
                ]
                """), is(List.of("template1", "template2")));
    }

    @Test
    public void readSingleRuleTemplate(@TempDir Path ohinfPath) throws IOException {
        assertThat(readRuleTemplateUids(ohinfPath, """
                { "uid": "template1", "tags": ["tag"], "triggers": [{ "id": "1" }] }
                """), is(List.of("template1")));
    }

    @Test
    public void ignoreRuleTemplatesThatAreNoObjects(@TempDir Path ohinfPath) throws IOException {
        assertThat(readRuleTemplateUids(ohinfPath, """
                [null, "text", { "uid": "template1" }]
                """), is(List.of("template1")));
    }

    @Test
    public void ignoreModuleTypesThatAreNoObjects(@TempDir Path ohinfPath) throws IOException {
        Path moduleTypes = Files.createDirectories(ohinfPath.resolve("automation").resolve("moduletypes"));
        Files.writeString(moduleTypes.resolve("moduletypes.json"), """
                { "actions": [null, { "uid": "action1" }] }
                """);

        BundleInfo bundleInfo = new BundleInfoReader(new SystemStreamLog()).readBundleInfo(ohinfPath);
        assertThat(bundleInfo.getModuleTypesJson().stream().map(type -> type.get("uid").getAsString()).toList(),
                is(List.of("action1")));
    }

    @Test
    public void ignoreMalformedJsonFile(@TempDir Path ohinfPath) throws IOException {
        Path templates = Files.createDirectories(ohinfPath.resolve("automation").resolve("templates"));
        Files.writeString(templates.resolve("malformed.json"), "[{ \"uid\": ");

        assertThat(readRuleTemplateUids(ohinfPath, """
                { "uid": "template1" }
                """), is(List.of("template1")));
    }

    private List<String> readRuleTemplateUids(Path ohinfPath, String json) throws IOException {
        Path templates = Files.createDirectories(ohinfPath.resolve("automation").resolve("templates"));
        Files.writeString(templates.resolve("templates.json"), json);

        BundleInfo bundleInfo = new BundleInfoReader(new SystemStreamLog()).readBundleInfo(ohinfPath);
        return bundleInfo.getRuleTemplateJson().stream().map(template -> template.get("uid").getAsString()).toList();
    }
}
