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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.core.automation.Module;
import org.openhab.core.config.core.Configuration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * @author Vasil Ilchev - Initial contribution
 */
@NonNullByDefault
public class ReferenceResolverUtilTest {
    private static final String CONTEXT_PROPERTY1 = "contextProperty1";
    private static final String CONTEXT_PROPERTY2 = "contextProperty2";
    private static final String CONTEXT_PROPERTY3 = "contextProperty3";
    private static final String CONTEXT_PROPERTY4 = "contextProperty4";

    private static final Map<String, Object> CONTEXT = new HashMap<>();
    private static final Map<String, Object> MODULE_CONFIGURATION = new HashMap<>();
    private static final Map<String, @Nullable Object> EXPECTED_MODULE_CONFIGURATION = new HashMap<>();
    private static final Map<String, String> COMPOSITE_CHILD_MODULE_INPUTS_REFERENCES = new HashMap<>();
    private static final Map<String, @Nullable Object> EXPECTED_COMPOSITE_CHILD_MODULE_CONTEXT = new HashMap<>();

    private final Logger logger = LoggerFactory.getLogger(ReferenceResolverUtilTest.class);

    static {
        // context from where references will be taken
        CONTEXT.put(CONTEXT_PROPERTY1, "value1");
        CONTEXT.put(CONTEXT_PROPERTY2, "value2");
        CONTEXT.put(CONTEXT_PROPERTY3, "value3");
        CONTEXT.put(CONTEXT_PROPERTY4, new BigDecimal(12345));

        // module configuration with references
        MODULE_CONFIGURATION.put("simpleReference", String.format("{{%s}}", CONTEXT_PROPERTY4));
        MODULE_CONFIGURATION.put("complexReference",
                String.format("Hello {{%s}} {{%s}}", CONTEXT_PROPERTY1, CONTEXT_PROPERTY4));
        MODULE_CONFIGURATION.put("complexReferenceWithMissing",
                String.format("Testing {{UNKNOWN}}, {{%s}}", CONTEXT_PROPERTY4));
        MODULE_CONFIGURATION.put("complexReferenceArray",
                String.format("[{{%s}}, {{%s}}, staticText]", CONTEXT_PROPERTY2, CONTEXT_PROPERTY3));
        MODULE_CONFIGURATION.put("complexReferenceArrayWithMissing",
                String.format("[{{UNKNOWN}}, {{%s}}, staticText]", CONTEXT_PROPERTY3));
        MODULE_CONFIGURATION.put("complexReferenceObj",
                String.format("{key1: {{%s}}, key2: staticText, key3: {{%s}}}", CONTEXT_PROPERTY1, CONTEXT_PROPERTY4));
        MODULE_CONFIGURATION.put("complexReferenceObjWithMissing",
                String.format("{key1: {{UNKNOWN}}, key2: {{%s}}, key3: {{UNKNOWN2}}}", CONTEXT_PROPERTY2));

        // expected resolved module configuration
        EXPECTED_MODULE_CONFIGURATION.put("simpleReference", CONTEXT.get(CONTEXT_PROPERTY4));
        EXPECTED_MODULE_CONFIGURATION.put("complexReference",
                String.format("Hello %s %s", CONTEXT.get(CONTEXT_PROPERTY1), CONTEXT.get(CONTEXT_PROPERTY4)));
        EXPECTED_MODULE_CONFIGURATION.put("complexReferenceWithMissing",
                String.format("Testing {{UNKNOWN}}, %s", CONTEXT.get(CONTEXT_PROPERTY4)));
        EXPECTED_MODULE_CONFIGURATION.put("complexReferenceArray",
                String.format("[%s, %s, staticText]", CONTEXT.get(CONTEXT_PROPERTY2), CONTEXT.get(CONTEXT_PROPERTY3)));
        EXPECTED_MODULE_CONFIGURATION.put("complexReferenceArrayWithMissing",
                String.format("[{{UNKNOWN}}, %s, staticText]", CONTEXT.get(CONTEXT_PROPERTY3)));
        EXPECTED_MODULE_CONFIGURATION.put("complexReferenceObj", String.format("{key1: %s, key2: staticText, key3: %s}",
                CONTEXT.get(CONTEXT_PROPERTY1), CONTEXT.get(CONTEXT_PROPERTY4)));
        EXPECTED_MODULE_CONFIGURATION.put("complexReferenceObjWithMissing",
                String.format("{key1: {{UNKNOWN}}, key2: %s, key3: {{UNKNOWN2}}}", CONTEXT.get(CONTEXT_PROPERTY2)));

        // composite child module input with references
        COMPOSITE_CHILD_MODULE_INPUTS_REFERENCES.put("moduleInput", String.format("{{%s}}", CONTEXT_PROPERTY1));
        COMPOSITE_CHILD_MODULE_INPUTS_REFERENCES.put("moduleInputMissing", "{{UNKNOWN}}");
        COMPOSITE_CHILD_MODULE_INPUTS_REFERENCES.put("moduleInput2", String.format("{{%s}}", CONTEXT_PROPERTY2));
        // expected resolved child module context
        EXPECTED_COMPOSITE_CHILD_MODULE_CONTEXT.put("moduleInput", CONTEXT.get(CONTEXT_PROPERTY1));
        EXPECTED_COMPOSITE_CHILD_MODULE_CONTEXT.put("moduleInputMissing", CONTEXT.get("UNKNOWN"));
        EXPECTED_COMPOSITE_CHILD_MODULE_CONTEXT.put("moduleInput2", CONTEXT.get(CONTEXT_PROPERTY2));
    }

    @Test
    public void testModuleConfigurationResolving() {
        // test trigger configuration.
        Module trigger = ModuleBuilder.createTrigger().withId("id1").withTypeUID("typeUID1")
                .withConfiguration(new Configuration(MODULE_CONFIGURATION)).build();
        ReferenceResolver.updateConfiguration(trigger.getConfiguration(), CONTEXT, logger);
        assertEquals(new Configuration(EXPECTED_MODULE_CONFIGURATION), trigger.getConfiguration());
        // test condition configuration.
        Module condition = ModuleBuilder.createCondition().withId("id2").withTypeUID("typeUID2")
                .withConfiguration(new Configuration(MODULE_CONFIGURATION)).build();
        ReferenceResolver.updateConfiguration(condition.getConfiguration(), CONTEXT, logger);
        assertEquals(new Configuration(EXPECTED_MODULE_CONFIGURATION), condition.getConfiguration());
        // test action configuration.
        Module action = ModuleBuilder.createAction().withId("id3").withTypeUID("typeUID3")
                .withConfiguration(new Configuration(MODULE_CONFIGURATION)).build();
        ReferenceResolver.updateConfiguration(action.getConfiguration(), CONTEXT, logger);
        assertEquals(new Configuration(EXPECTED_MODULE_CONFIGURATION), action.getConfiguration());
    }

    // Blockly XML with random block IDs that contain '{{' and '}}', as found in a rule's blockSource
    private static final String BLOCKLY_XML = "<xml><block type=\"variables_set\" id=\"Qw{{\"><field name=\"VAR\" "
            + "id=\"p]}}7(k\">counter</field><value name=\"VALUE\"><block type=\"math_number\" id=\"{{Z!x:9\">"
            + "<field name=\"NUM\">0</field></block></value></block></xml>";

    private Object resolveSingleValue(Object value, Map<String, ?> context, Logger logger) {
        Configuration config = new Configuration(Map.of("key", value));
        ReferenceResolver.updateConfiguration(config, context, logger);
        return config.get("key");
    }

    @Test
    public void testTextWithBogusOpeningBracesRemainsUnchanged() {
        Logger mockLogger = mock(Logger.class);
        assertEquals(BLOCKLY_XML, resolveSingleValue(BLOCKLY_XML, CONTEXT, mockLogger));
        verify(mockLogger, never()).warn(anyString(), anyString());
    }

    @Test
    public void testReferenceAfterBogusOpeningBracesIsResolved() {
        Logger mockLogger = mock(Logger.class);
        String source = BLOCKLY_XML.replace(">0<", ">{{" + CONTEXT_PROPERTY1 + "}}<");
        String expected = BLOCKLY_XML.replace(">0<", ">" + CONTEXT.get(CONTEXT_PROPERTY1) + "<");
        assertEquals(expected, resolveSingleValue(source, CONTEXT, mockLogger));
        verify(mockLogger, never()).warn(anyString(), anyString());
    }

    @Test
    public void testReferenceAfterBogusClosingBracesIsResolved() {
        Logger mockLogger = mock(Logger.class);
        assertEquals("a}}b " + CONTEXT.get(CONTEXT_PROPERTY2),
                resolveSingleValue("a}}b {{" + CONTEXT_PROPERTY2 + "}}", CONTEXT, mockLogger));
        verifyNoInteractions(mockLogger);
    }

    @Test
    public void testUnmatchedOpeningBracesAfterReferenceIsPlainText() {
        Logger mockLogger = mock(Logger.class);
        String value = "Hello {{" + CONTEXT_PROPERTY1 + "}}, id=\"{{x7\" and more {{ text";
        String expected = "Hello " + CONTEXT.get(CONTEXT_PROPERTY1) + ", id=\"{{x7\" and more {{ text";
        assertEquals(expected, assertDoesNotThrow(() -> resolveSingleValue(value, CONTEXT, mockLogger)));
        verifyNoInteractions(mockLogger);
    }

    @Test
    public void testMissingWellFormedReferenceRemainsAndWarns() {
        Logger mockLogger = mock(Logger.class);
        String value = "Hello {{missingParam}} {{" + CONTEXT_PROPERTY1 + "}}";
        assertEquals("Hello {{missingParam}} " + CONTEXT.get(CONTEXT_PROPERTY1),
                resolveSingleValue(value, CONTEXT, mockLogger));
        verify(mockLogger).warn(anyString(), eq("missingParam"));
        verifyNoMoreInteractions(mockLogger);
    }

    @Test
    public void testSingleReferenceReturnsTypedValue() {
        Logger mockLogger = mock(Logger.class);
        assertEquals(CONTEXT.get(CONTEXT_PROPERTY4),
                resolveSingleValue("  {{" + CONTEXT_PROPERTY4 + "}} ", CONTEXT, mockLogger));
        verifyNoInteractions(mockLogger);
    }

    @Test
    public void testSingleReferenceWithInvalidKeyIsNotResolved() {
        Logger mockLogger = mock(Logger.class);
        assertEquals("{{\"><x}}", resolveSingleValue("{{\"><x}}", CONTEXT, mockLogger));
        assertEquals("{{}}", resolveSingleValue("{{}}", CONTEXT, mockLogger));
        verify(mockLogger, never()).warn(anyString(), anyString());
    }

    @Test
    public void testReferenceIsPairedWithNearestOpeningBraces() {
        Logger mockLogger = mock(Logger.class);
        assertEquals("{{a " + CONTEXT.get(CONTEXT_PROPERTY1),
                resolveSingleValue("{{a {{" + CONTEXT_PROPERTY1 + "}}", CONTEXT, mockLogger));
        assertEquals("{" + CONTEXT.get(CONTEXT_PROPERTY1) + "}",
                resolveSingleValue("{{{" + CONTEXT_PROPERTY1 + "}}}", CONTEXT, mockLogger));
        verifyNoInteractions(mockLogger);
    }

    @Test
    public void testMissingKeyThatIsNoPlausibleNameDoesNotWarn() {
        Logger mockLogger = mock(Logger.class);
        String value = "x {{a b}} {{'q'}} {{<y>}} {{field:X}}";
        assertEquals(value, resolveSingleValue(value, CONTEXT, mockLogger));
        verify(mockLogger, times(4)).debug(anyString(), anyString());
        verify(mockLogger, never()).warn(anyString(), anyString());
    }

    @Test
    public void testContextKeyThatIsNoValidNameIsStillResolved() {
        Map<String, Object> context = Map.of("my param", "v", "p<1>", "w");
        assertEquals("v", resolveSingleValue("{{my param}}", context, logger));
        assertEquals("x v w", resolveSingleValue("x {{my param}} {{p<1>}}", context, logger));
    }

    @Test
    public void testListValuesAreResolved() {
        List<String> list = List.of("{{" + CONTEXT_PROPERTY1 + "}}", BLOCKLY_XML);
        Object property = CONTEXT.get(CONTEXT_PROPERTY1);
        assertNotNull(property);
        assertEquals(List.of(property, BLOCKLY_XML), resolveSingleValue(list, CONTEXT, logger));
    }

    @Test
    public void testNonStringListElementsAreKept() {
        List<BigDecimal> list = List.of(BigDecimal.ONE, BigDecimal.TEN);
        assertEquals(list, resolveSingleValue(list, CONTEXT, logger));
    }

    @Test
    public void testModuleInputResolving() {
        // test Composite child ModuleImpl(condition) context
        Module condition = ModuleBuilder.createCondition().withId("id1").withTypeUID("typeUID1")
                .withInputs(COMPOSITE_CHILD_MODULE_INPUTS_REFERENCES).build();
        Map<String, Object> conditionContext = ReferenceResolver.getCompositeChildContext(condition, CONTEXT);
        assertEquals(EXPECTED_COMPOSITE_CHILD_MODULE_CONTEXT, conditionContext);
        // test Composite child ModuleImpl(action) context
        Module action = ModuleBuilder.createAction().withId("id2").withTypeUID("typeUID2")
                .withInputs(COMPOSITE_CHILD_MODULE_INPUTS_REFERENCES).build();
        assertEquals(EXPECTED_COMPOSITE_CHILD_MODULE_CONTEXT, conditionContext);
        Map<String, Object> actionContext = ReferenceResolver.getCompositeChildContext(action, CONTEXT);
        assertEquals(EXPECTED_COMPOSITE_CHILD_MODULE_CONTEXT, actionContext);
    }

    @Test
    public void testSplitReferenceToTokens() {
        assertNull(ReferenceResolver.splitReferenceToTokens(null));
        assertEquals(0, ReferenceResolver.splitReferenceToTokens("").length);
        final String[] referenceTokens = ReferenceResolver
                .splitReferenceToTokens(".module.array[\".na[m}.\"e\"][1].values1");
        assertEquals("module", referenceTokens[0]);
        assertEquals("array", referenceTokens[1]);
        assertEquals(".na[m}.\"e", referenceTokens[2]);
        assertEquals("1", referenceTokens[3]);
        assertEquals("values1", referenceTokens[4]);
    }

    @Test
    public void testResolvingFromNull() {
        String ken = "Ken";
        assertEquals(ken,
                ReferenceResolver.resolveComplexDataReference(ken, ReferenceResolver.splitReferenceToTokens(null)));
    }

    @Test
    public void testResolvingFromEmptyString() {
        String ken = "Ken";
        assertEquals(ken,
                ReferenceResolver.resolveComplexDataReference(ken, ReferenceResolver.splitReferenceToTokens("")));
    }

    @Test
    public void testGetFromList() {
        String ken = "Ken";
        List<String> names = List.of("John", ken, "Sue");
        assertEquals(ken,
                ReferenceResolver.resolveComplexDataReference(names, ReferenceResolver.splitReferenceToTokens("[1]")));
    }

    @Test
    public void testGetFromListInvalidIndexFormat() {
        List<String> names = List.of("John", "Ken", "Sue");
        assertThrows(NumberFormatException.class, () -> ReferenceResolver.resolveComplexDataReference(names,
                ReferenceResolver.splitReferenceToTokens("[Ten]")));
    }

    @Test
    public void getFromMap() {
        String phone = "0331 1387 121";
        Map<String, String> phones = Map.of("John", phone, "Sue", "0222 2184 121", "Mark", "0222 5641 121");
        assertEquals(phone, ReferenceResolver.resolveComplexDataReference(phones,
                ReferenceResolver.splitReferenceToTokens("[\"John\"]")));
    }

    @Test
    public void getFromMapWithKeyThatContainsSpecialCharacters() {
        String phone = "0331 1387 121";
        Map<String, String> phones = Map.of("John[].Smi\"th].", phone, "Sue", "0222 2184 121", "Mark", "0222 5641 121");
        assertEquals(phone, ReferenceResolver.resolveComplexDataReference(phones,
                ReferenceResolver.splitReferenceToTokens("[\"John[].Smi\"th].\"]")));
    }

    @Test
    public void getFromMapUnExistingKey() {
        Map<String, String> phones = Map.of("Sue", "0222 2184 121", "Mark", "0222 5641 121");
        assertNull(ReferenceResolver.resolveComplexDataReference(phones,
                ReferenceResolver.splitReferenceToTokens("[\"John\"]")));
    }

    @Test
    public void getFromList() {
        String ken = "Ken";
        List<String> names = List.of("John", ken, "Sue");
        assertEquals(ken,
                ReferenceResolver.resolveComplexDataReference(names, ReferenceResolver.splitReferenceToTokens("[1]")));
    }

    @Test
    public void testGetFromListInvalidIndex() {
        List<String> names = List.of("John", "Ken", "Sue");
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> ReferenceResolver.resolveComplexDataReference(names,
                ReferenceResolver.splitReferenceToTokens("[10]")));
    }

    @Test
    public void testGetFromInvalidIndexFormat() {
        List<String> names = List.of("John", "Ken", "Sue");
        assertThrows(NumberFormatException.class, () -> ReferenceResolver.resolveComplexDataReference(names,
                ReferenceResolver.splitReferenceToTokens("[Ten]")));
    }

    @Test
    public void testGetFromBean() {
        String name = "John";
        B1<String> b3 = new B1<>(name);
        assertEquals(name,
                ReferenceResolver.resolveComplexDataReference(b3, ReferenceResolver.splitReferenceToTokens("value")));
    }

    @Test
    public void testGetFromBeanWithPrivateField() {
        String name = "John";
        B2<String> b4 = new B2<>(name);
        assertEquals(name,
                ReferenceResolver.resolveComplexDataReference(b4, ReferenceResolver.splitReferenceToTokens("value")));
    }

    @Test
    public void testBeanFromBean() {
        String phone = "0331 1387 121";
        Map<String, String> phones = Map.of("John", phone);
        B1<Map<String, String>> b3 = new B1<>(phones);
        B2<B1<Map<String, String>>> b4 = new B2<>(b3);
        assertEquals(phone, ReferenceResolver.resolveComplexDataReference(b4,
                ReferenceResolver.splitReferenceToTokens("value.value[\"John\"]")));
    }

    @Test()
    public void testGetBeanFieldFromList() {
        String name = "John";
        B1<String> b31 = new B1<>("Ken");
        B1<String> b32 = new B1<>("Sue");
        B1<String> b33 = new B1<>(name);
        List<B1<String>> b = List.of(b31, b32, b33);
        assertEquals(name, ReferenceResolver.resolveComplexDataReference(b,
                ReferenceResolver.splitReferenceToTokens("[2].value")));
    }

    public static class B1<T> {
        @SuppressWarnings("unused")
        private final T value;

        public B1(T value) {
            this.value = value;
        }
    }

    public static class B2<T> {
        public T value;

        public B2(T value) {
            this.value = value;
        }
    }
}
