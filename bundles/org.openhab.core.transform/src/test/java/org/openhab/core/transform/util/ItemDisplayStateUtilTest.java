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
package org.openhab.core.transform.util;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThan;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.ZoneId;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.items.Item;
import org.openhab.core.library.types.DateTimeType;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.HSBType;
import org.openhab.core.library.types.PercentType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.test.java.JavaTest;
import org.openhab.core.transform.TransformationException;
import org.openhab.core.transform.TransformationHelper;
import org.openhab.core.transform.TransformationService;
import org.openhab.core.types.State;
import org.openhab.core.types.StateDescription;
import org.openhab.core.types.StateOption;
import org.openhab.core.types.UnDefType;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;

/**
 * Unit tests for {@link ItemDisplayStateUtil}.
 *
 * @author Florian Hotze - Initial contribution
 * @author Dan Cunningham - Tests for removing the transformation from a pattern
 * @author Kai Kreuzer - Tests for the bound on width and precision
 */
public class ItemDisplayStateUtilTest extends JavaTest {

    private Item item;
    private StateDescription stateDescription;
    private final Locale locale = Locale.ENGLISH;
    private final ZoneId zoneId = ZoneId.of("Europe/Berlin");

    private TransformationHelper transformationHelper;
    private TransformationService mapTransformationService;

    @BeforeEach
    public void setUp() {
        item = mock(Item.class);
        stateDescription = mock(StateDescription.class);
        when(item.getStateDescription(locale)).thenReturn(stateDescription);

        // Setup TransformationHelper
        BundleContext bundleContext = mock(BundleContext.class);
        transformationHelper = new TransformationHelper(bundleContext);

        mapTransformationService = mock(TransformationService.class);
        @SuppressWarnings("unchecked")
        ServiceReference<TransformationService> serviceRef = mock(ServiceReference.class);
        when(serviceRef.getProperty(TransformationService.SERVICE_PROPERTY_NAME)).thenReturn("MAP");
        when(bundleContext.getService(serviceRef)).thenReturn(mapTransformationService);

        transformationHelper.setTransformationService(serviceRef);
    }

    @AfterEach
    public void tearDown() {
        transformationHelper.deactivate();
    }

    @Test
    public void getDisplayStateReturnsRawStateWhenNoStateDescription() {
        when(item.getStateDescription(locale)).thenReturn(null);
        State state = new StringType("someState");

        String result = ItemDisplayStateUtil.getDisplayState(item, state, locale, zoneId);

        assertThat(result, is("someState"));
    }

    @Test
    public void getDisplayStateCallsFormatState() throws Exception {
        State state = new StringType("ON");
        when(item.getName()).thenReturn("testItem");
        when(stateDescription.getPattern()).thenReturn("MAP(test.map):%s");
        when(stateDescription.getOptions()).thenReturn(Collections.emptyList());
        when(mapTransformationService.transform("test.map", "ON")).thenReturn("Active");

        String result = ItemDisplayStateUtil.getDisplayState(item, state, locale, zoneId);

        assertThat(result, is("Active"));
    }

    @Test
    public void formatStateReturnsUnDefStateAsString() {
        State state = UnDefType.NULL;
        String result = ItemDisplayStateUtil.formatState("item", "%s", Collections.emptyList(), state, zoneId);
        assertThat(result, is("NULL"));
    }

    @Test
    public void formatStateAppliesTransformation() throws Exception {
        State state = new StringType("ON");
        when(mapTransformationService.transform("test.map", "ON")).thenReturn("Active");

        String result = ItemDisplayStateUtil.formatState("item", "MAP(test.map):%s", Collections.emptyList(), state,
                zoneId);

        assertThat(result, is("Active"));
    }

    @Test
    public void withoutTransformationKeepsOnlyTheFormatPart() {
        assertThat(ItemDisplayStateUtil.withoutTransformation("MAP(en.map):%s"), is("%s"));
        assertThat(ItemDisplayStateUtil.withoutTransformation("JS(|input * 'secret'.length):%.1f kg"), is("%.1f kg"));
        assertThat(ItemDisplayStateUtil.withoutTransformation("JS(|'secret' + input):%s\n"), is("%s"));
        assertThat(ItemDisplayStateUtil.withoutTransformation("JS(|'secret' + input):%s\r\n"), is("%s"));
        assertThat(ItemDisplayStateUtil.withoutTransformation("JS(|'secret'):"), is(""));
        assertThat(ItemDisplayStateUtil.withoutTransformation("%.1f °C"), is("%.1f °C"));
        // The match is on the second line, so the first line can be part of a script.
        assertThat(ItemDisplayStateUtil
                .withoutTransformation("JS(|var token='secret';\ninput > 0?send(input):fail(token)\n):%s"), is(""));
        // The match is on the last line, whose end is part of the script.
        assertThat(ItemDisplayStateUtil.withoutTransformation("JS(|var t = input;\nreturn f(t):'secret'"), is(""));
        // The match starts the pattern, but the script goes on over the following lines.
        assertThat(ItemDisplayStateUtil
                .withoutTransformation("JS(|var t = input > 0 ? f(input):'secret';\nreturn t;\n):%s"), is(""));
    }

    @Test
    public void formatStateFindsTransformationOnLaterLineWithClosingDelimiterInArgument() throws Exception {
        State state = new StringType("ON");
        when(mapTransformationService.transform("nested(test):example", "ON")).thenReturn("Active");

        String result = ItemDisplayStateUtil.formatState("item", "Header\r\nMAP(nested(test):example):%s",
                Collections.emptyList(), state, zoneId);

        assertThat(result, is("Active"));
    }

    @Test
    public void formatStateReturnsRawStateWhenTransformationReturnsNull() throws Exception {
        State state = new StringType("ON");
        when(mapTransformationService.transform("test.map", "ON")).thenReturn(null);

        String result = ItemDisplayStateUtil.formatState("item", "MAP(test.map):%s", Collections.emptyList(), state,
                zoneId);

        assertThat(result, is("ON"));
    }

    @Test
    public void formatStateReturnsRawStateWhenTransformationServiceNotAvailable() {
        State state = new StringType("ON");

        String result = ItemDisplayStateUtil.formatState("item", "UNKNOWN(test.map):%s", Collections.emptyList(), state,
                zoneId);

        assertThat(result, is("ON"));
    }

    @Test
    public void formatStateAppliesStateOptionLabel() {
        State state = new StringType("1");
        StateOption option = new StateOption("1", "Option Label");

        String result = ItemDisplayStateUtil.formatState("item", "Prefix: %s", List.of(option), state, zoneId);

        assertThat(result, is("Prefix: Option Label"));
    }

    @Test
    public void formatStateAppliesStateOptionLabelWithoutPattern() {
        State state = new StringType("1");
        StateOption option = new StateOption("1", "Option Label");

        String result = ItemDisplayStateUtil.formatState("item", null, List.of(option), state, zoneId);

        assertThat(result, is("Option Label"));
    }

    @Test
    public void formatStateReturnsLabelWhenOptionPatternIsInvalid() {
        State state = new StringType("1");
        StateOption option = new StateOption("1", "Option Label");

        String result = ItemDisplayStateUtil.formatState("item", "%d", List.of(option), state, zoneId);

        assertThat(result, is("Option Label"));
    }

    @Test
    public void formatStateAppliesStateOptionLabelForDecimalTypeWithDifferentScale() {
        State state = new DecimalType("0.0");
        StateOption option = new StateOption("0", "Option Label");

        String result = ItemDisplayStateUtil.formatState("item", "%s", List.of(option), state, zoneId);

        assertThat(result, is("Option Label"));
    }

    @Test
    public void formatStateAppliesStateOptionLabelForIntegerStateAndDecimalOption() {
        State state = new DecimalType("0");
        StateOption option = new StateOption("0.0", "Option Label");

        String result = ItemDisplayStateUtil.formatState("item", null, List.of(option), state, zoneId);

        assertThat(result, is("Option Label"));
    }

    @Test
    public void formatStateAppliesStateOptionLabelForNegativeValues() {
        State state = new DecimalType("-2.00");
        StateOption option = new StateOption("-2", "Option Label");

        String result = ItemDisplayStateUtil.formatState("item", "%s", List.of(option), state, zoneId);

        assertThat(result, is("Option Label"));
    }

    @Test
    public void formatStateDoesNotApplyNumericOptionForDifferentValues() {
        State state = new DecimalType("2");
        StateOption option = new StateOption("-2", "Option Label");

        String result = ItemDisplayStateUtil.formatState("item", null, List.of(option), state, zoneId);

        assertThat(result, is("2"));
    }

    @Test
    public void formatStateDoesNotMatchNumericOptionOnStringState() {
        State state = new StringType("0.0");
        StateOption option = new StateOption("0", "Option Label");

        String result = ItemDisplayStateUtil.formatState("item", null, List.of(option), state, zoneId);

        assertThat(result, is("0.0"));
    }

    @Test
    public void formatStateDoesNotMatchUnitlessNumericOptionOnQuantityState() {
        State state = new QuantityType<>("20.0 kWh");
        StateOption option = new StateOption("20", "Option Label");

        String result = ItemDisplayStateUtil.formatState("item", null, List.of(option), state, zoneId);

        assertThat(result, is("20 kWh"));
    }

    @Test
    public void formatStateAppliesStateOptionLabelForPercentTypeWithDifferentScale() {
        State state = new PercentType("50.0");
        StateOption option = new StateOption("50", "Option Label");

        String result = ItemDisplayStateUtil.formatState("item", "%s", List.of(option), state, zoneId);

        assertThat(result, is("Option Label"));
    }

    @Test
    public void formatStatePrefersExactOptionMatchOverNumericFallback() {
        State state = new DecimalType("1.0");
        List<StateOption> options = List.of(new StateOption("1", "one"), new StateOption("1.0", "one point zero"));

        String result = ItemDisplayStateUtil.formatState("item", null, options, state, zoneId);

        assertThat(result, is("one point zero"));
    }

    @Test
    public void formatStatePrefersExactOptionMatchRegardlessOfOptionOrder() {
        State state = new DecimalType("1.0");
        List<StateOption> options = List.of(new StateOption("1.0", "one point zero"), new StateOption("1", "one"));

        String result = ItemDisplayStateUtil.formatState("item", null, options, state, zoneId);

        assertThat(result, is("one point zero"));
    }

    @Test
    public void formatStateAppliesFirstMatchingNumericOptionWithoutExactMatch() {
        State state = new DecimalType("1.00");
        List<StateOption> options = List.of(new StateOption("1", "one"), new StateOption("1.0", "one point zero"));

        String result = ItemDisplayStateUtil.formatState("item", null, options, state, zoneId);

        assertThat(result, is("one"));
    }

    @Test
    public void formatStateSkipsUnlabelledOptionsForNumericFallback() {
        State state = new DecimalType("1.00");
        List<StateOption> options = List.of(new StateOption("1", null), new StateOption("1.0", "one point zero"));

        String result = ItemDisplayStateUtil.formatState("item", null, options, state, zoneId);

        assertThat(result, is("one point zero"));
    }

    @Test
    @SuppressWarnings("PMD.SetDefaultLocale")
    public void formatStateConvertsQuantityTypeToPatternUnit() {
        QuantityType<?> state = new QuantityType<>("20 °C");
        Locale defaultLocale = Locale.getDefault();
        try {
            Locale.setDefault(Locale.ENGLISH);

            String result = ItemDisplayStateUtil.formatState("item", "%.1f °F", Collections.emptyList(), state, zoneId);

            // 20°C = 68°F
            assertThat(result, is("68.0 °F"));
        } finally {
            Locale.setDefault(defaultLocale);
        }
    }

    @Test
    public void formatStateFormatsDateTimeTypeWithZoneId() {
        DateTimeType state = new DateTimeType("2023-01-01T10:00:00Z");

        // UTC 10:00 is 11:00 in Europe/Berlin (CET)
        String result = ItemDisplayStateUtil.formatState("item", "%1$tH:%1$tM", Collections.emptyList(), state, zoneId);

        assertThat(result, is("11:00"));
    }

    @Test
    public void formatStateFormatsStateWithRegularPattern() {
        State state = new StringType("test");

        String result = ItemDisplayStateUtil.formatState("item", "Result: %s", Collections.emptyList(), state, zoneId);

        assertThat(result, is("Result: test"));
    }

    @Test
    public void formatStateReturnsRawStateWhenPatternIsInvalid() {
        State state = new StringType("test");

        String result = ItemDisplayStateUtil.formatState("item", "%d", Collections.emptyList(), state, zoneId);

        assertThat(result, is("test"));
    }

    @Test
    public void transformValueSucceeds() throws Exception {
        when(mapTransformationService.transform("test.map", "input")).thenReturn("output");
        String result = ItemDisplayStateUtil.transform("MAP", "test.map", "input");
        assertThat(result, is("output"));
    }

    @Test
    public void transformValueThrowsWhenServiceNotFound() {
        TransformationException exception = assertThrows(TransformationException.class, () -> {
            ItemDisplayStateUtil.transform("UNKNOWN", "test.map", "input");
        });
        assertThat(exception.getMessage(), is("Transformation service of type 'UNKNOWN' is not available."));
    }

    @Test
    public void transformValueThrowsWhenServiceFails() throws Exception {
        when(mapTransformationService.transform("test.map", "input")).thenThrow(new RuntimeException("error"));
        TransformationException exception = assertThrows(TransformationException.class, () -> {
            ItemDisplayStateUtil.transform("MAP", "test.map", "input");
        });
        assertThat(exception.getMessage(), is("Transformation service of type 'MAP' threw an exception: error"));
    }

    @Test
    public void transformStateSucceeds() throws Exception {
        State state = new StringType("ON");
        when(mapTransformationService.transform("test.map", "ON")).thenReturn("Active");
        String result = ItemDisplayStateUtil.transform("MAP", "test.map", "%s", state, zoneId);
        assertThat(result, is("Active"));
    }

    @Test
    public void transformStateFormatsDateTimeWithZone() throws Exception {
        DateTimeType state = new DateTimeType("2023-01-01T10:00:00Z");
        // UTC 10:00 is 11:00 in Europe/Berlin
        when(mapTransformationService.transform("test.map", "11:00")).thenReturn("Eleven");
        String result = ItemDisplayStateUtil.transform("MAP", "test.map", "%1$tH:%1$tM", state, zoneId);
        assertThat(result, is("Eleven"));
    }

    @Test
    public void transformStateUsesDefaultFormatForUnDef() throws Exception {
        State state = UnDefType.NULL;
        when(mapTransformationService.transform("test.map", "NULL")).thenReturn("Missing");
        String result = ItemDisplayStateUtil.transform("MAP", "test.map", "invalid-format", state, zoneId);
        assertThat(result, is("Missing"));
    }

    @Test
    public void transformStateThrowsOnInvalidFormat() {
        State state = new StringType("ON");
        TransformationException exception = assertThrows(TransformationException.class, () -> {
            ItemDisplayStateUtil.transform("MAP", "test.map", "%d", state, zoneId);
        });
        assertThat(exception.getMessage(), is("Cannot format state 'ON' to format '%d'"));
    }

    @Test
    public void formatStateDoesNotApplyHugeWidth() {
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            assertThat(ItemDisplayStateUtil.formatState("item", "%999999999s", List.of(), new StringType("x"), zoneId),
                    is("x"));
            assertThat(ItemDisplayStateUtil.formatState("item", "%-0101d", List.of(), new DecimalType(5), zoneId),
                    is("5"));
            assertThat(ItemDisplayStateUtil.formatState("item", "%1$99999999999999999999s", List.of(),
                    new StringType("x"), zoneId), is("x"));
        });
    }

    @Test
    public void formatStateDoesNotApplyHugePrecision() {
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            assertThat(ItemDisplayStateUtil.formatState("item", "%.99999999f", List.of(), new DecimalType(1.5), zoneId),
                    is("1.5"));
        });
    }

    @Test
    public void formatStateDoesNotApplyHugeWidthAfterPaddedPercentSign() {
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            // %1% pads a percent sign, so the % after it starts a conversion of its own
            assertThat(
                    ItemDisplayStateUtil.formatState("item", "%1%%999999999s", List.of(), new StringType("x"), zoneId),
                    is("x"));
            assertThat(ItemDisplayStateUtil.formatState("item", "%999999999%", List.of(), new StringType("x"), zoneId),
                    is("x"));
        });
    }

    @Test
    public void formatStateDoesNotApplyHugeWidthAfterUnitPlaceholder() {
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            // %unit% is replaced before the value is formatted, so the % after it starts a conversion
            assertThat(ItemDisplayStateUtil.formatState("item", "%unit%%999999999s", List.of(),
                    new QuantityType<>("20 °C"), zoneId), is("20 °C"));
            assertThat(ItemDisplayStateUtil.formatState("item", "%unit%%999999999s", List.of(),
                    new QuantityType<>("20 %"), zoneId), is("20 %"));
        });
    }

    @Test
    public void formatStateDoesNotApplyHugeWidthFromUnitSymbol() {
        QuantityType<?> state = new QuantityType<>("50 %");
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            // the state is converted to the unit at the end of the pattern, and the symbol of this unit is %+99999
            for (String pattern : List.of("%unit%100f one/100+99999", "%%unit%100f one/100+99999",
                    "%%%unit%100f one/100+99999", "%1$%unit%100f one/100+99999")) {
                String result = ItemDisplayStateUtil.formatState("item", pattern, List.of(), state, zoneId);
                assertThat(pattern, Objects.requireNonNull(result).length(), is(lessThan(200)));
            }
        });
    }

    @Test
    public void formatStateDoesNotApplyHugeWidthAfterColorPlaceholder() {
        HSBType state = new HSBType("1,2,3");
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            assertThat(ItemDisplayStateUtil.formatState("item", "%hsb%%1$999999999s", List.of(), state, zoneId),
                    is(state.toString()));
            assertThat(ItemDisplayStateUtil.formatState("item", "%rgb%%1$999999999s", List.of(), state, zoneId),
                    is(state.toString()));
        });
    }

    @Test
    public void exceedsFormatLimitsFindsConversionsAboveTheLimit() {
        for (String pattern : List.of("%101s", "%.101f", "%-101%", "%1%%101s", "%1$101s", "%<101s", "%0101d", "%101tY",
                "%unit%%101s", "%hsb%%1$101s", "%rgb%%1$101s", "%1$99999999999999999999s")) {
            assertThat(pattern, ItemDisplayStateUtil.exceedsFormatLimits(pattern), is(true));
        }
        for (String pattern : List.of("%100s", "%.100f", "%%101s", "%.1f %unit%", "%d %%", "%1$tY-%1$tm-%1$td", "%hsb%",
                "MAP(x.map):%s", "100%")) {
            assertThat(pattern, ItemDisplayStateUtil.exceedsFormatLimits(pattern), is(false));
        }
    }

    @Test
    public void exceedsFormatLimitsFindsMoreThanTwentyConversions() {
        for (String pattern : List.of("%s".repeat(21), "%1$s".repeat(21), "%<s".repeat(21), "%%".repeat(21),
                "%n".repeat(21), "%s".repeat(20) + "%unit%", "%s".repeat(20) + "%hsb%")) {
            assertThat(pattern, ItemDisplayStateUtil.exceedsFormatLimits(pattern), is(true));
        }
        for (String pattern : List.of("%1$s".repeat(20), "%%".repeat(20), "%s".repeat(19) + "%unit%",
                "%1$tA, %1$td.%1$tm.%1$tY %1$tH:%1$tM:%1$tS %1$tZ")) {
            assertThat(pattern, ItemDisplayStateUtil.exceedsFormatLimits(pattern), is(false));
        }
    }

    @Test
    public void exceedsFormatLimitsFindsTooLongPatterns() {
        assertThat(ItemDisplayStateUtil.exceedsFormatLimits("x".repeat(500)), is(false));
        assertThat(ItemDisplayStateUtil.exceedsFormatLimits("x".repeat(501)), is(true));
    }

    @Test
    public void formatStateDoesNotApplyTooLongPattern() {
        // Formatter needs minutes for this pattern, as a zero can be a flag as well as a digit of the width
        String pattern = "%" + "0".repeat(100_000);
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            assertThat(ItemDisplayStateUtil.formatState("item", pattern, List.of(), new StringType("ON"), zoneId),
                    is("ON"));
            assertThat(ItemDisplayStateUtil.formatState("item", "MAP(test.map):" + pattern, List.of(),
                    new StringType("ON"), zoneId), is("ON"));
        });
        verifyNoInteractions(mapTransformationService);
    }

    @Test
    public void formatStateAppliesTransformationWithLongFunction() throws Exception {
        // only the format part is limited, as the function can be an inline script
        String function = "|" + "x".repeat(5000);
        when(mapTransformationService.transform(function, "ON")).thenReturn("On");
        assertThat(ItemDisplayStateUtil.formatState("item", "MAP(" + function + "):%s", List.of(), new StringType("ON"),
                zoneId), is("On"));
    }

    @Test
    public void formatStateDoesNotApplyMoreThanTwentyConversions() {
        State state = new StringType("value");
        assertThat(ItemDisplayStateUtil.formatState("item", "%1$s".repeat(20), List.of(), state, zoneId),
                is("value".repeat(20)));
        assertThat(ItemDisplayStateUtil.formatState("item", "%1$s".repeat(21), List.of(), state, zoneId), is("value"));
        assertThat(ItemDisplayStateUtil.formatState("item", "MAP(test.map):" + "%1$s".repeat(21), List.of(), state,
                zoneId), is("value"));
        verifyNoInteractions(mapTransformationService);
    }

    @Test
    public void formatStateDoesNotLogTransformationPatternAboveTheLimits() {
        setupInterceptedLogger(ItemDisplayStateUtil.class, LogLevel.WARN);
        try {
            assertThat(ItemDisplayStateUtil.formatState("item", "MAP(test.map):%999999999s", List.of(),
                    new StringType("ON"), zoneId), is("ON"));
            assertLogMessage(ItemDisplayStateUtil.class, LogLevel.WARN,
                    "Unable to format the state of item item: its format pattern has more than 500 characters, more than 20 conversions or a width or precision above 100, displaying raw state");
        } finally {
            stopInterceptedLogger(ItemDisplayStateUtil.class);
        }
    }

    @Test
    public void formatStateDoesNotApplyHugeWidthToStateOptionLabel() {
        State state = new StringType("ON");
        String result = ItemDisplayStateUtil.formatState("item", "%999999999s", List.of(new StateOption("ON", "On")),
                state, zoneId);
        assertThat(result, is("ON"));
    }

    @Test
    public void formatStateAppliesWidthAndPrecisionUpToTheLimit() {
        assertThat(ItemDisplayStateUtil.formatState("item", "%100s", List.of(), new StringType("x"), zoneId),
                is(" ".repeat(99) + "x"));
        assertThat(ItemDisplayStateUtil.formatState("item", "%.100f", List.of(), new DecimalType(1.5), zoneId),
                is(String.format("%.100f", new BigDecimal("1.5"))));
        assertThat(ItemDisplayStateUtil.formatState("item", "%05.1f %%", List.of(), new DecimalType(1.25), zoneId),
                is(String.format("%05.1f %%", new BigDecimal("1.25"))));
        // the digits after an escaped percent sign are text, not a width
        assertThat(ItemDisplayStateUtil.formatState("item", "%%5000s %s", List.of(), new StringType("x"), zoneId),
                is("%5000s x"));
    }

    @Test
    public void formatStateDoesNotTransformWithHugeWidth() throws Exception {
        State state = new StringType("ON");
        String result = ItemDisplayStateUtil.formatState("item", "MAP(test.map):%999999999s", List.of(), state, zoneId);
        assertThat(result, is("ON"));
        verifyNoInteractions(mapTransformationService);
    }

    @Test
    public void transformStateThrowsOnHugeWidth() {
        State state = new StringType("ON");
        assertThrows(TransformationException.class,
                () -> ItemDisplayStateUtil.transform("MAP", "test.map", "%999999999s", state, zoneId));
        verifyNoInteractions(mapTransformationService);
    }
}
