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
package org.openhab.core.automation.util;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.openhab.core.automation.Action;
import org.openhab.core.automation.Condition;
import org.openhab.core.automation.Module;
import org.openhab.core.config.core.Configuration;
import org.slf4j.Logger;

/**
 * Resolves Module references. They can be
 * <ul>
 * <li>Module configuration property to Rule Configuration property</li>
 * <li>Module configuration property to Composite Module configuration property</li>
 * <li>Module inputs to Composite Module inputs</li>
 * <li>Module inputs to Composite Module Configuration</li>
 * </ul>
 *
 * Module 'A' Configuration properties can have references to either CompositeModule Configuration properties or Rule
 * Configuration properties depending where Module 'A' is placed. <br/>
 * Note. If Module 'A' is child of CompositeModule - it cannot have direct configuration references to the Rule that is
 * holding the CompositeModule.
 * <ul>
 * <li>Single reference configuration value where whole configuration property value is replaced(if found) with the
 * referenced value <br/>
 * 'configurationProperty': '{{singleReference}}'</li>
 * <li>Complex reference configuration value where only reference parts are replaced in the whole configuration property
 * value. <br/>
 * 'configurationProperty': '{key1: {{complexReference1}}, key2: {{complexReference2}}}'</li>
 * </ul>
 *
 * Given Module 'A' is child of CompositeModule then its inputs can have '${singleReferences}' to CompositeModule.
 * <ul>
 * <li>Single reference to CompositeModule inputs where whole input value is replaced with the referenced value <br/>
 * 'childInput' : '{{compositeModuleInput}}'</li>
 * <li>Single reference to CompositeModule configuration where whole input value is replaced with the referenced value
 * <br/>
 * 'childInput' : '{{compositeModuleConfiguration}}'</li>
 * </ul>
 *
 * @author Vasil Ilchev - Initial contribution
 * @author Ana Dimova - new reference syntax: list[index], map["key"], bean.field
 */
public class ReferenceResolver {

    /**
     * Updates (changes) configuration properties of module base on given context (it can be CompositeModule
     * Configuration or Rule Configuration).
     * For example: 1) If a module configuration property has a value '{{name}}' the method looks for such key in
     * context
     * and if found - replace the module's configuration value as it is.
     *
     * 2) If a module configuration property has complex value 'Hello {{firstName}} {{lastName}}' the method tries to
     * parse it and replace (if values are found) referenced parts in module's configuration value. Will
     * try to find values for {{firstName}} and {{lastName}} in the given context and replace them. References that are
     * not found in the context - are not replaced.
     *
     * @param context containing Rule configuration or Composite configuration values.
     */
    public static void updateConfiguration(Configuration config, Map<String, ?> context, Logger logger) {
        for (String configKey : config.keySet()) {
            Object o = config.get(configKey);
            if (o instanceof String string) {
                Object result = resolveProperty(config, context, logger, configKey, string);
                config.put(configKey, result);
            } else if (o instanceof List list) {
                List<Object> resultList = new ArrayList<>();
                for (Object obj : list) {
                    if (obj instanceof String string) {
                        resultList.add(resolveProperty(config, context, logger, configKey, string));
                    } else {
                        resultList.add(obj);
                    }
                }
                config.put(configKey, resultList);
            }
        }
    }

    private static Object resolveProperty(Configuration config, Map<String, ?> context, Logger logger, String configKey,
            String childConfigPropertyValue) {
        if (isReference(childConfigPropertyValue)) {
            Object result = resolveReference(childConfigPropertyValue, context);
            if (result != null) {
                return result;
            }
        } else if (containsPattern(childConfigPropertyValue)) {
            Object result = resolvePattern(childConfigPropertyValue, context, logger);
            if (result != null) {
                return result;
            }
        }
        return childConfigPropertyValue;
    }

    /**
     * Resolves Composite child module's references to CompositeModule context (inputs and configuration).
     *
     * @param module Composite Module's child module.
     * @param compositeContext Composite Module's context
     * @return context for given module ready for execution.
     */
    public static Map<String, Object> getCompositeChildContext(Module module, Map<String, ?> compositeContext) {
        Map<String, Object> resultContext = new HashMap<>();
        Map<String, String> inputs = null;

        if (module instanceof Condition condition) {
            inputs = condition.getInputs();
        } else if (module instanceof Action action) {
            inputs = action.getInputs();
        }

        if (inputs != null) {
            for (Entry<String, String> input : inputs.entrySet()) {
                final String inputName = input.getKey();
                final String inputValue = input.getValue();
                if (isReference(inputValue)) {
                    final Object result = resolveReference(inputValue, compositeContext);
                    resultContext.put(inputName, result);
                }
            }
        }
        return resultContext;
    }

    /**
     * Resolves single reference '{{singleReference}}' from given context.
     *
     * @param reference single reference expression for resolving
     * @param context contains the values that will be used for reference resolving
     * @return resolved value.
     */
    public static Object resolveReference(String reference, Map<String, ?> context) {
        Object result = reference;
        if (isReference(reference)) {
            final String trimmedVal = reference.trim();
            String key = trimmedVal.substring(2, trimmedVal.length() - 2);
            result = context.get(key);// {{substring}}
        }
        return result;
    }

    /**
     * Tries to resolve complex references e.g. 'Hello {{firstName}} {{lastName}}'..'{key1: {{reference1}}, key2:
     * {{reference2}}}'..etc.
     *
     * References are keys in the context map (without the '{{' prefix and '}}' suffix).
     *
     * If value is found in the given context it overrides the reference part in the configuration value. For example:
     *
     * <pre>
     * configuration {
     * ..
     *   configProperty: 'Hello {{firstName}} {{lastName}}'
     * ..
     * }
     * </pre>
     *
     * And context that has value for '{{lastName}}':
     *
     * <pre>
     * ..
     *   firstName: MyFirstName
     * ..
     *   lastName: MyLastName
     * ..
     * </pre>
     *
     * Result will be:
     *
     * <pre>
     * configuration {
     * ..
     * configProperty: 'Hello MyFirstName MyLastName'
     * ..
     * }
     * </pre>
     *
     * References for which values are not found in the context - remain as they are in the configuration property. (It
     * will not stop resolving the remaining references(if there are) in the configuration property value)
     *
     * Each '}}' is paired with the nearest preceding '{{', so text that merely contains '{{' or '}}' (e.g. random
     * Blockly block IDs in a script's source) can never swallow a following reference. An unmatched '{{' or '}}' is
     * plain text. Only the context decides what is substituted; a warning for a missing reference is only logged if
     * the key looks like a parameter name (see {@link #isPlausibleKey(String)}).
     *
     * @param reference a pattern expression for resolving
     * @param context contains the values that will be used for reference resolving
     * @return the resolved reference.
     */
    private static String resolvePattern(String reference, Map<String, ?> context, Logger logger) {
        final StringBuilder sb = new StringBuilder();
        int previous = 0;
        int end;
        while ((end = reference.indexOf("}}", previous)) != -1) {
            final int start = reference.lastIndexOf("{{", end - 2);
            if (start < previous) {
                // '}}' without a preceding '{{' in the unprocessed part: plain text
                sb.append(reference, previous, end + 2);
                previous = end + 2;
                continue;
            }
            sb.append(reference, previous, start);
            final String referencedKey = reference.substring(start + 2, end);
            final Object referencedValue = context.get(referencedKey);
            if (referencedValue != null) {
                sb.append(referencedValue);
            } else {
                if (isPlausibleKey(referencedKey)) {
                    logger.warn("Cannot find reference for {{{}}} , it will remain the same.", referencedKey);
                } else {
                    logger.debug("Cannot find reference for {{{}}} , it will remain the same.", referencedKey);
                }
                sb.append(reference, start, end + 2);
            }
            previous = end + 2;
        }
        sb.append(reference.substring(previous));
        return sb.toString();
    }

    /**
     * Determines whether given Text is '{{reference}}'.
     *
     * @param value the value for evaluation
     * @return True if this value is a '{{reference}}', false otherwise.
     */
    private static boolean isReference(String value) {
        String trimmedVal = value == null ? null : value.trim();
        // starts with '{{' and contains it only once contains '}}' only once - last char reference is not empty '{{}}'
        return trimmedVal != null && trimmedVal.lastIndexOf("{{") == 0
                && trimmedVal.indexOf("}}") == trimmedVal.length() - 2 && trimmedVal.length() > 4;
    }

    /**
     * Determines whether a missing reference key looks like a parameter name, i.e. whether it is worth a warning. Text
     * between an unrelated '{{' and '}}' (e.g. Blockly XML between two random block IDs) typically contains
     * whitespace, quotes, angle brackets or braces and is silently left as it is.
     *
     * @param key the text between '{{' and '}}'
     * @return true if a missing value for this key should be logged
     */
    private static boolean isPlausibleKey(String key) {
        final String trimmedKey = key.trim();
        if (trimmedKey.isEmpty()) {
            return false;
        }
        for (int i = 0; i < trimmedKey.length(); i++) {
            final char c = trimmedKey.charAt(i);
            if (Character.isWhitespace(c) || "<>\"'{}:".indexOf(c) != -1) {
                return false;
            }
        }
        return true;
    }

    /**
     * Determines whether given Text possibly contains '...{{reference}}...', i.e. there is a '}}' after a '{{'.
     *
     * @param value the value for evaluation
     * @return True if this value may contain a '...{{reference}}...', false otherwise.
     */
    private static boolean containsPattern(String value) {
        if (value == null) {
            return false;
        }
        final int start = value.indexOf("{{");
        return start != -1 && value.indexOf("}}", start + 2) != -1;
    }

    /**
     * Gets the end of current token of reference path.
     *
     * @param ref reference path used to access value in bean or map objects
     * @param startIndex starting point to check for next tokens
     * @return end of current token.
     */
    public static int getNextRefToken(String ref, int startIndex) {
        int idx1 = ref.indexOf('[', startIndex);
        int idx2 = ref.indexOf('.', startIndex);
        if ((idx1 != -1) && ((idx2 == -1) || (idx1 < idx2))) {
            return idx1;
        } else if ((idx2 != -1) && ((idx1 == -1) || (idx2 < idx1))) {
            return idx2;
        }
        return -1;
    }

    /**
     * Splits a given reference to tokens.<br>
     * The reference must have the following syntax: list[index], map["key"], bean.field.<br>
     * It is possible to chain references in one bigger expression. For example: {@code list[1].name.values}.
     *
     * @param reference the reference that should be split
     * @return array of the tokens in the reference
     */
    public static String[] splitReferenceToTokens(String reference) throws IllegalArgumentException {
        if (reference == null) {
            return null;
        }
        final String regex = "\\[{1}\\\"{1}.+\\\"{1}\\]{1}|\\[{1}\\d+\\]{1}|[^\\[\\]\\.][A-Za-z0-9_-]+[^\\]\\[\\.]";
        final Pattern pattern = Pattern.compile(regex);
        final List<String> result = new ArrayList<>();
        final Matcher matcher = pattern.matcher(reference);
        while (matcher.find()) {
            String token = matcher.group();
            if (token.startsWith("[\"")) {
                token = token.substring(2, token.length() - 2);
            } else if (token.startsWith("[")) {
                token = token.substring(1, token.length() - 1);
            }
            if (token.isEmpty()) {
                throw new IllegalArgumentException("Invalid reference syntax in reference: " + reference);
            }
            result.add(token);
        }
        return result.stream().toArray(String[]::new);
    }

    /**
     * Gets an object by given hierarchical path of tokens.
     *
     * @param object bean, map or list
     * @param tokens a sequence of field names, indexes, or keys that represent the hierarchical path to the required
     *            object
     * @return the value of the object to witch the hierarchical path is pointing.
     * @throws IllegalArgumentException if one of the tokens point to field that is not existing or the object is null
     * @throws SecurityException If a security manager, <i>s</i>, is present and any of the following
     *             conditions is met:
     *             <ul>
     *             <li>the caller's class loader is not the same as the class loader of this
     *             class and invocation of {@link SecurityManager#checkPermission
     *             s.checkPermission} method with
     *             {@code RuntimePermission("accessDeclaredMembers")} denies access to the
     *             declared field</li>
     *             <li>the caller's class loader is not the same as or an ancestor of the
     *             class loader for the current class and invocation of
     *             {@link SecurityManager#checkPackageAccess s.checkPackageAccess()} denies
     *             access to the package of this class</li>
     *             </ul>
     * @throws ArrayIndexOutOfBoundsException if one of the tokens represent an invalid index in the list.
     * @throws NullPointerException if the path references something in a non existing map entry.
     * @throws NumberFormatException if one of the tokens is accessing a list and the token that represent the
     *             index can't be converted to integer.
     */
    public static Object resolveComplexDataReference(Object object, String... tokens)
            throws IllegalArgumentException, SecurityException {
        if (object == null) {
            throw new IllegalArgumentException("Object is null.");
        }
        if (tokens == null) {
            return object;
        }
        try {
            Object obj = object;
            for (String token : tokens) {
                if (obj instanceof Map map) {
                    obj = getValueFromMap(map, token);
                } else if (obj instanceof List list) {
                    obj = getValueFromList(list, Integer.parseInt(token));
                } else {
                    final Class<?> objClass = obj.getClass();
                    obj = getValueFromBean(objClass, obj, token);
                }
            }
            return obj;
        } catch (NoSuchFieldException e) {
            throw new IllegalArgumentException("Invalid reference path. A field from the reference path doesn't exist",
                    e);
        }
    }

    private static Object getValueFromMap(Map<?, ?> map, String key) {
        return map.get(key);
    }

    private static Object getValueFromList(List<?> list, int index) {
        return list.get(index);
    }

    private static Object getValueFromBean(Class<?> objClass, Object bean, String fieldName)
            throws NoSuchFieldException, SecurityException {
        try {
            Field f = objClass.getDeclaredField(fieldName);
            if (!f.canAccess(bean)) {
                f.setAccessible(true);
            }
            return f.get(bean);
        } catch (IllegalAccessException e) {
            // Should never happen because we set the field to accessible.
            return null;
        }
    }
}
