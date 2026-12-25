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
package org.openhab.core.config.core;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openhab.core.test.java.JavaTest;

/**
 * The {@link ConfigParserTest} contains tests for the {@link ConfigParser}
 *
 * @author Jan N. Klug - Initial contribution
 */
@NonNullByDefault
public class ConfigParserTest extends JavaTest {

    private static final List<TestParameter<?>> TEST_PARAMETERS = List.of( //
            // float/Float
            new TestParameter<>("7.5", float.class, 7.5f), //
            new TestParameter<>("-7.5", Float.class, -7.5f), //
            new TestParameter<>(-7.5, float.class, -7.5f), //
            new TestParameter<>(7.5, Float.class, 7.5f), //
            // double/Double
            new TestParameter<>("7.5", double.class, 7.5), //
            new TestParameter<>("-7.5", Double.class, -7.5), //
            new TestParameter<>(-7.5, double.class, -7.5), //
            new TestParameter<>(7.5, Double.class, 7.5), //
            // long/Long
            new TestParameter<>("1", long.class, 1L), //
            new TestParameter<>("-1", Long.class, -1L), //
            new TestParameter<>(-1, long.class, -1L), //
            new TestParameter<>(1, Long.class, 1L), //
            // int/Integer
            new TestParameter<>("1", int.class, 1), //
            new TestParameter<>("-1", Integer.class, -1), //
            new TestParameter<>(-1, int.class, -1), //
            new TestParameter<>(1, Integer.class, 1), //
            // short/Short
            new TestParameter<>("1", short.class, (short) 1), //
            new TestParameter<>("-1", Short.class, (short) -1), //
            new TestParameter<>(-1, short.class, (short) -1), //
            new TestParameter<>(1, Short.class, (short) 1), //
            // byte/Byte
            new TestParameter<>("1", byte.class, (byte) 1), //
            new TestParameter<>("-1", Byte.class, (byte) -1), //
            new TestParameter<>(-1, byte.class, (byte) -1), //
            new TestParameter<>(1, Byte.class, (byte) 1), //
            // boolean/Boolean
            new TestParameter<>("true", boolean.class, true), //
            new TestParameter<>("true", Boolean.class, true), //
            new TestParameter<>(false, boolean.class, false), //
            new TestParameter<>(false, Boolean.class, false), //
            // BigDecimal
            new TestParameter<>("7.5", BigDecimal.class, BigDecimal.valueOf(7.5)), //
            new TestParameter<>(BigDecimal.valueOf(-7.5), BigDecimal.class, BigDecimal.valueOf(-7.5)), //
            new TestParameter<>(1, BigDecimal.class, BigDecimal.ONE), //
            // String
            new TestParameter<>("foo", String.class, "foo"), //
            // Enum
            new TestParameter<>("ENUM1", TestEnum.class, TestEnum.ENUM1), //
            // List
            new TestParameter<>("1", List.class, List.of("1")), //
            new TestParameter<>(List.of(1, 2, 3), List.class, List.of(1, 2, 3)),
            // Set
            new TestParameter<>("1", Set.class, Set.of("1")), //
            new TestParameter<>(Set.of(1, 2, 3), Set.class, Set.of(1, 2, 3)), //
            // illegal conversion
            new TestParameter<>(1, Boolean.class, null), //
            // null input
            new TestParameter<>(null, Object.class, null) //
    );

    @SuppressWarnings("unused")
    private static Stream<TestParameter<?>> valueAsTest() {
        return TEST_PARAMETERS.stream();
    }

    @ParameterizedTest
    @MethodSource
    public void valueAsTest(TestParameter<?> parameter) {
        Object result = ConfigParser.valueAs(parameter.input, parameter.type);
        Assertions.assertEquals(parameter.result, result, "Failed equals: " + parameter);
    }

    @Test
    public void valueAsDefaultTest() {
        Object result = ConfigParser.valueAsOrElse(null, String.class, "foo");
        Assertions.assertEquals("foo", result);
    }

    @Test
    public void configurationAsRecordWithMissingFieldsTest() {
        Map<String, @Nullable Object> properties = Map.of("first", "one");

        TestRecord result = ConfigParser.configurationAs(properties, TestRecord.class);

        Assertions.assertNotNull(result);
        Assertions.assertEquals("one", result.first());
        Assertions.assertNull(result.second());
        Assertions.assertNull(result.third());
    }

    @Test
    public void configurationAsRecordWithAllFieldsOutOfOrderTest() {
        Map<String, @Nullable Object> properties = Map.of("third", "three", "second", "two", "first", "one");

        TestRecord result = ConfigParser.configurationAs(properties, TestRecord.class);

        Assertions.assertNotNull(result);
        Assertions.assertEquals("one", result.first());
        Assertions.assertEquals("two", result.second());
        Assertions.assertEquals("three", result.third());
    }

    /**
     * Note: This test does not guarantee failure without proper constructor resolution,
     * as JVM constructor ordering is unspecified but often stable in practice.
     * The implementation must explicitly resolve the canonical constructor.
     */
    @Test
    public void configurationAsRecordUsesCanonicalConstructorTest() {
        Map<String, @Nullable Object> properties = Map.of("a", "a", "b", "b");

        TestCustomConstructorRecord result = ConfigParser.configurationAs(properties,
                TestCustomConstructorRecord.class);

        Assertions.assertNotNull(result);
        Assertions.assertEquals("a", result.a());
        Assertions.assertEquals("b", result.b());
    }

    @Test
    public void configurationAsRecordWithCollectionConversionTest() {
        Map<String, @Nullable Object> properties = Map.of("listField", List.of("1", "2", "3"), "setField",
                List.of("4", "5", "6"));

        TestCollectionRecord result = ConfigParser.configurationAs(properties, TestCollectionRecord.class);

        Assertions.assertNotNull(result);

        Assertions.assertEquals(List.of(1, 2, 3), result.listField());
        Assertions.assertEquals(Set.of(4, 5, 6), result.setField());
    }

    @Test
    public void configurationAsRecordWithPrimitiveDefaultsTest() {
        Map<String, @Nullable Object> properties = Map.of();

        TestPrimitiveRecord result = ConfigParser.configurationAs(properties, TestPrimitiveRecord.class);

        Assertions.assertNotNull(result);
        Assertions.assertFalse(result.booleanField());
        Assertions.assertEquals(0, result.byteField());
        Assertions.assertEquals(0, result.shortField());
        Assertions.assertEquals(0, result.intField());
        Assertions.assertEquals(0L, result.longField());
        Assertions.assertEquals(0f, result.floatField());
        Assertions.assertEquals(0d, result.doubleField());
        Assertions.assertEquals('\u0000', result.charField());
    }

    @Test
    public void configurationAsRecordWithInvalidPrimitiveValueFallsBackToDefaultTest() {
        Map<String, @Nullable Object> properties = Map.of("intField", "not-a-number");

        TestPrimitiveRecord result = ConfigParser.configurationAs(properties, TestPrimitiveRecord.class);

        // Expected: fallback to default
        Assertions.assertNotNull(result);
        Assertions.assertEquals(0, result.intField());
    }

    @Test
    public void configurationAsRecordWithNestedListTest() {
        Map<String, @Nullable Object> properties = Map.of("nested", List.of(List.of("a", "b"), List.of("c", "d")));

        TestNestedListRecord result = ConfigParser.configurationAs(properties, TestNestedListRecord.class);

        Assertions.assertNotNull(result);
        Assertions.assertNull(result.nested(), "Nested lists should result in null when inner type is not supported");
    }

    @Test
    public void configurationAsClassDoesNotLogValueTest() {
        setupInterceptedLogger(ConfigParser.class, LogLevel.TRACE);

        ConfigParser.configurationAs(Map.of("password", "secret"), TestClass.class);

        assertLogMessage(ConfigParser.class, LogLevel.TRACE,
                "Setting value (String) to field 'password' in configuration class " + TestClass.class.getName());
    }

    @Test
    public void configurationAsRecordDoesNotLogValueTest() {
        setupInterceptedLogger(ConfigParser.class, LogLevel.TRACE);

        ConfigParser.configurationAs(Map.of("first", "secret"), TestRecord.class);

        assertLogMessage(ConfigParser.class, LogLevel.TRACE,
                "Setting value (String) to component 'first' in configuration class " + TestRecord.class.getName());
    }

    @Test
    public void valueAsDoesNotLogUnparsableValueTest() {
        setupInterceptedLogger(ConfigParser.class, LogLevel.WARN);

        Assertions.assertNull(ConfigParser.valueAs("secret", Integer.class));

        assertLogMessage(ConfigParser.class, LogLevel.WARN,
                "Conversion of value with type 'class java.lang.String' to 'class java.lang.Integer' failed: NumberFormatException. Returning null");
    }

    @Test
    public void valueAsDoesNotLogUnsupportedValueTest() {
        setupInterceptedLogger(ConfigParser.class, LogLevel.WARN);

        Assertions.assertNull(ConfigParser.valueAs(1234, String.class));

        assertLogMessage(ConfigParser.class, LogLevel.WARN,
                "Conversion of value with type 'class java.lang.Integer' to 'class java.lang.String' failed. Returning null");
    }

    @Test
    public void unparsableListElementIsLoggedWithFieldNameTest() {
        setupInterceptedLogger(ConfigParser.class, LogLevel.WARN);

        TestClass result = Objects
                .requireNonNull(ConfigParser.configurationAs(Map.of("codes", List.of("1", "secret")), TestClass.class));

        Assertions.assertEquals(List.of(1), result.codes);
        assertLogMessage(ConfigParser.class, LogLevel.WARN,
                "Could not set value for field 'codes' because conversion failed. Check your configuration value.");
    }

    public static class TestClass {
        public String password = "";
        public List<Integer> codes = List.of();
    }

    private record TestRecord(String first, String second, String third) {
    }

    private record TestCustomConstructorRecord(String a, String b) {
        @SuppressWarnings("unused")
        public TestCustomConstructorRecord(String a) {
            this(a, "not b");
        }
    }

    private record TestCollectionRecord(List<Integer> listField, Set<Integer> setField) {
    }

    private record TestPrimitiveRecord(boolean booleanField, byte byteField, short shortField, int intField,
            long longField, float floatField, double doubleField, char charField) {
    }

    private record TestNestedListRecord(List<List<String>> nested) {
    }

    private enum TestEnum {
        ENUM1
    }

    private static class TestParameter<T> {
        public final @Nullable Object input;
        public final Class<T> type;
        public final @Nullable T result;

        public TestParameter(@Nullable Object input, Class<T> type, @Nullable T result) {
            this.input = input;
            this.type = type;
            this.result = result;
        }

        @Override
        public String toString() {
            return "TestParameter{input=" + input + ", type=" + type + ", result=" + result + "}";
        }
    }
}
