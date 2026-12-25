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

import java.io.IOException;
import java.net.MalformedURLException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import org.apache.maven.plugin.logging.Log;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.addon.internal.xml.AddonInfoReader;
import org.openhab.core.addon.internal.xml.AddonInfoXmlResult;
import org.openhab.core.config.core.ConfigDescription;
import org.openhab.core.config.core.xml.internal.ConfigDescriptionReader;
import org.openhab.core.thing.xml.internal.ChannelGroupTypeXmlResult;
import org.openhab.core.thing.xml.internal.ChannelTypeXmlResult;
import org.openhab.core.thing.xml.internal.ThingDescriptionReader;
import org.openhab.core.thing.xml.internal.ThingTypeXmlResult;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.thoughtworks.xstream.converters.ConversionException;

/**
 * Reads all the bundle information provided by XML files in the <code>OH-INF</code> directory to {@link BundleInfo}.
 *
 * @author Wouter Born - Initial contribution
 */
@NonNullByDefault
public class BundleInfoReader {

    private final Log log;

    private final Predicate<Path> isJsonFile = path -> Files.isRegularFile(path) && path.toString().endsWith(".json");

    public BundleInfoReader(Log log) {
        this.log = log;
    }

    public BundleInfo readBundleInfo(Path ohinfPath) throws IOException {
        BundleInfo bundleInfo = new BundleInfo();
        readAddonInfo(ohinfPath, bundleInfo);
        readConfigInfo(ohinfPath, bundleInfo);
        readThingInfo(ohinfPath, bundleInfo);
        readModuleTypeInfo(ohinfPath, bundleInfo);
        readRuleTemplateInfo(ohinfPath, bundleInfo);
        return bundleInfo;
    }

    private Stream<Path> xmlPathStream(Path ohinfPath, String directory) throws IOException {
        Path path = ohinfPath.resolve(directory);
        return Files.exists(path)
                ? Files.find(path, Integer.MAX_VALUE, (filePath, fileAttr) -> fileAttr.isRegularFile())
                : Stream.of();
    }

    private void readAddonInfo(Path ohinfPath, BundleInfo bundleInfo) throws IOException {
        AddonInfoReader reader = new AddonInfoReader();
        try (Stream<Path> xmlPathStream = xmlPathStream(ohinfPath, "addon")) {
            xmlPathStream.forEach(path -> {
                log.info("Reading: " + path);
                try {
                    AddonInfoXmlResult bindingInfoXml = reader.readFromXML(path.toUri().toURL());
                    if (bindingInfoXml != null) {
                        bundleInfo.setAddonId(bindingInfoXml.addonInfo().getId());
                        bundleInfo.setAddonInfoXml(bindingInfoXml);
                    }
                } catch (ConversionException | MalformedURLException e) {
                    log.warn("Exception while reading binding info from: " + path, e);
                }
            });
        }
    }

    private void readConfigInfo(Path ohinfPath, BundleInfo bundleInfo) throws IOException {
        ConfigDescriptionReader reader = new ConfigDescriptionReader();
        xmlPathStream(ohinfPath, "config").forEach(path -> {
            log.info("Reading: " + path);
            try {
                List<ConfigDescription> configDescriptions = reader.readFromXML(path.toUri().toURL());
                if (configDescriptions != null) {
                    bundleInfo.getConfigDescriptions().addAll(configDescriptions);
                }
            } catch (ConversionException | MalformedURLException e) {
                log.warn("Exception while reading config info from: " + path, e);
            }
        });
    }

    private void readThingInfo(Path ohinfPath, BundleInfo bundleInfo) throws IOException {
        ThingDescriptionReader reader = new ThingDescriptionReader();
        xmlPathStream(ohinfPath, "thing").forEach(path -> {
            log.info("Reading: " + path);
            try {
                List<?> types = reader.readFromXML(path.toUri().toURL());
                if (types == null) {
                    return;
                }
                for (Object type : types) {
                    if (type instanceof ThingTypeXmlResult result) {
                        bundleInfo.getThingTypesXml().add(result);
                        if (bundleInfo.getAddonId().isBlank()) {
                            bundleInfo.setAddonId(result.getUID().getBindingId());
                        }
                    } else if (type instanceof ChannelGroupTypeXmlResult result) {
                        bundleInfo.getChannelGroupTypesXml().add(result);
                        if (bundleInfo.getAddonId().isBlank()) {
                            bundleInfo.setAddonId(result.getUID().getBindingId());
                        }
                    } else if (type instanceof ChannelTypeXmlResult result) {
                        bundleInfo.getChannelTypesXml().add(result);
                        if (bundleInfo.getAddonId().isBlank()) {
                            bundleInfo.setAddonId(result.toChannelType().getUID().getBindingId());
                        }
                    }
                }
            } catch (ConversionException | MalformedURLException e) {
                log.warn("Exception while reading thing info from: " + path, e);
            }
        });
    }

    private void readModuleTypeInfo(Path ohinfPath, BundleInfo bundleInfo) throws IOException {
        Path modulePath = ohinfPath.resolve("automation").resolve("moduletypes");
        if (Files.exists(modulePath)) {
            try (Stream<Path> files = Files.walk(modulePath)) {
                List<JsonObject> moduleTypes = files.filter(isJsonFile).flatMap(this::readModuleTypesFromFile).toList();
                if (!moduleTypes.isEmpty()) {
                    bundleInfo.setModuleTypesJson(moduleTypes);
                }
            }
        }
    }

    private void readRuleTemplateInfo(Path ohinfPath, BundleInfo bundleInfo) throws IOException {
        Path template = ohinfPath.resolve("automation").resolve("templates");
        if (Files.exists(template)) {
            try (Stream<Path> files = Files.walk(template)) {
                List<JsonObject> ruleTemplates = files.filter(isJsonFile).flatMap(this::readRuleTemplatesFromFile)
                        .toList();
                if (!ruleTemplates.isEmpty()) {
                    bundleInfo.setRuleTemplateJson(ruleTemplates);
                }
            }
        }
    }

    private Stream<JsonObject> readModuleTypesFromFile(Path path) {
        JsonElement element = readJsonFile(path);
        if (element.isJsonObject()) {
            return element.getAsJsonObject().entrySet().stream().map(Map.Entry::getValue)
                    .filter(JsonElement::isJsonArray).flatMap(array -> streamObjects(array, path));
        }
        log.warn("Expected a JSON object with module types in: " + path);
        return Stream.of();
    }

    /**
     * Rule template files contain either a single template or an array of templates.
     */
    private Stream<JsonObject> readRuleTemplatesFromFile(Path path) {
        JsonElement element = readJsonFile(path);
        if (element.isJsonArray()) {
            return streamObjects(element, path);
        } else if (element.isJsonObject()) {
            return Stream.of(element.getAsJsonObject());
        }
        log.warn("Expected a JSON object or array with rule templates in: " + path);
        return Stream.of();
    }

    private Stream<JsonObject> streamObjects(JsonElement array, Path path) {
        return StreamSupport.stream(array.getAsJsonArray().spliterator(), false).filter(element -> {
            if (!element.isJsonObject()) {
                log.warn("Ignoring array element that is not a JSON object in: " + path);
                return false;
            }
            return true;
        }).map(JsonElement::getAsJsonObject);
    }

    private JsonElement readJsonFile(Path path) {
        log.info("Reading: " + path);
        try {
            return JsonParser.parseString(Files.readString(path));
        } catch (IOException | JsonParseException e) {
            log.warn("Exception while reading JSON from: " + path, e);
            return JsonNull.INSTANCE;
        }
    }
}
