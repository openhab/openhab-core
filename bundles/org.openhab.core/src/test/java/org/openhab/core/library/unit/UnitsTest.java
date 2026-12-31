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
package org.openhab.core.library.unit;

import static java.util.Objects.requireNonNull;
import static org.hamcrest.CoreMatchers.anyOf;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.hamcrest.number.IsCloseTo.closeTo;
import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;

import javax.measure.Quantity;
import javax.measure.quantity.Area;
import javax.measure.quantity.Dimensionless;
import javax.measure.quantity.Energy;
import javax.measure.quantity.Length;
import javax.measure.quantity.Mass;
import javax.measure.quantity.Power;
import javax.measure.quantity.Pressure;
import javax.measure.quantity.Speed;
import javax.measure.quantity.Temperature;
import javax.measure.quantity.Volume;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.hamcrest.Matcher;
import org.hamcrest.core.IsEqual;
import org.junit.jupiter.api.Test;
import org.openhab.core.library.dimension.ArealDensity;
import org.openhab.core.library.dimension.CalorificValue;
import org.openhab.core.library.dimension.Density;
import org.openhab.core.library.dimension.Intensity;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.types.util.UnitUtils;

import tech.units.indriya.quantity.Quantities;

/**
 * Test for the framework defined {@link Units}.
 *
 * @author Henning Treu - Initial contribution
 */
@NonNullByDefault
public class UnitsTest {

    private static final double DEFAULT_ERROR = 0.000000000000001d;

    private static <Q extends Quantity<?>> Matcher<? super Q> isQuantityEquals(Q quantity) {
        return new QuantityEquals(quantity);
    }

    @Test
    public void pound2KilogramConversion() {
        Quantity<Mass> lb = Quantities.getQuantity(BigDecimal.ONE, ImperialUnits.POUND);

        assertThat(lb.to(SIUnits.GRAM),
                isQuantityEquals(Quantities.getQuantity(new BigDecimal("453.59237"), SIUnits.GRAM)));
    }

    @Test
    public void testInHg2PascalConversion() {
        Quantity<Pressure> inHg = Quantities.getQuantity(BigDecimal.ONE, ImperialUnits.INCH_OF_MERCURY);

        assertThat(inHg.to(SIUnits.PASCAL),
                isQuantityEquals(Quantities.getQuantity(new BigDecimal("3386.388"), SIUnits.PASCAL)));
        assertThat(inHg.to(MetricPrefix.HECTO(SIUnits.PASCAL)), isQuantityEquals(
                Quantities.getQuantity(new BigDecimal("33.86388"), MetricPrefix.HECTO(SIUnits.PASCAL))));
    }

    @Test
    public void testInHgUnitSymbol() {
        assertThat(ImperialUnits.INCH_OF_MERCURY.getSymbol(), is("inHg"));
        assertThat(ImperialUnits.INCH_OF_MERCURY.toString(), is("inHg"));
    }

    @Test
    public void testPascal2inHgConversion() {
        Quantity<Pressure> pascal = Quantities.getQuantity(new BigDecimal("3386.388"), SIUnits.PASCAL);

        assertThat(pascal.to(ImperialUnits.INCH_OF_MERCURY),
                isQuantityEquals(Quantities.getQuantity(BigDecimal.ONE, ImperialUnits.INCH_OF_MERCURY)));
    }

    @Test
    public void testPascal2psiConversion() {
        Quantity<Pressure> pascal = Quantities.getQuantity(new BigDecimal("6894.757"), SIUnits.PASCAL);

        assertThat(pascal.to(ImperialUnits.POUND_FORCE_SQUARE_INCH),
                isQuantityEquals(Quantities.getQuantity(BigDecimal.ONE, ImperialUnits.POUND_FORCE_SQUARE_INCH)));
    }

    @Test
    public void testmmHg2PascalConversion() {
        Quantity<Pressure> mmHg = Quantities.getQuantity(BigDecimal.ONE, Units.MILLIMETRE_OF_MERCURY);

        assertThat(mmHg.to(SIUnits.PASCAL),
                isQuantityEquals(Quantities.getQuantity(new BigDecimal("133.322368"), SIUnits.PASCAL)));
        assertThat(mmHg.to(MetricPrefix.HECTO(SIUnits.PASCAL)), isQuantityEquals(
                Quantities.getQuantity(new BigDecimal("1.33322368"), MetricPrefix.HECTO(SIUnits.PASCAL))));
    }

    @Test
    public void testMmHgUnitSymbol() {
        assertThat(Units.MILLIMETRE_OF_MERCURY.getSymbol(), is("mmHg"));
        assertThat(Units.MILLIMETRE_OF_MERCURY.toString(), is("mmHg"));
    }

    @Test
    public void testKiloWattHourPerCubicMetreUnitSymbolAndConversion() {
        assertThat(Units.KILOWATT_HOUR_PER_CUBICMETRE.toString(), is("kWh/m³"));

        Quantity<CalorificValue> calorificValue = Quantities.getQuantity(new BigDecimal("10.183"),
                Units.KILOWATT_HOUR_PER_CUBICMETRE);
        Quantity<Volume> volume = Quantities.getQuantity(new BigDecimal("100"), SIUnits.CUBIC_METRE);
        Quantity<?> energy = volume.multiply(calorificValue);
        assertThat(energy.getUnit(), is(Units.KILOWATT_HOUR));
    }

    @Test
    public void testGramPerKiloWattHourUnitSymbol() {
        assertThat(Units.GRAM_PER_KILOWATT_HOUR.toString(), is("g/kWh"));
    }

    @Test
    public void testPascal2mmHgConversion() {
        Quantity<Pressure> pascal = Quantities.getQuantity(new BigDecimal("133.322368"), SIUnits.PASCAL);

        assertThat(pascal.to(Units.MILLIMETRE_OF_MERCURY),
                isQuantityEquals(Quantities.getQuantity(BigDecimal.ONE, Units.MILLIMETRE_OF_MERCURY)));
    }

    @Test
    public void testHectoPascal2Pascal() {
        Quantity<Pressure> pascal = Quantities.getQuantity(BigDecimal.valueOf(100), SIUnits.PASCAL);

        assertThat(pascal.to(MetricPrefix.HECTO(SIUnits.PASCAL)),
                is(Quantities.getQuantity(BigDecimal.ONE, MetricPrefix.HECTO(SIUnits.PASCAL))));
    }

    @Test
    public void testHpaUnitSymbol() {
        assertThat(MetricPrefix.HECTO(SIUnits.PASCAL).toString(), is("hPa"));
    }

    @Test
    public void testKelvin2Fahrenheit() {
        Quantity<Temperature> kelvin = Quantities.getQuantity(BigDecimal.ZERO, Units.KELVIN);

        assertThat(kelvin.to(ImperialUnits.FAHRENHEIT).getValue().doubleValue(), is(closeTo(
                Quantities.getQuantity(new BigDecimal("-459.67"), ImperialUnits.FAHRENHEIT).getValue().doubleValue(),
                0.01)));
    }

    @Test
    public void testKelvin2Fahrenheit2() {
        Quantity<Temperature> kelvin = Quantities.getQuantity(new BigDecimal("300"), Units.KELVIN);

        assertThat(kelvin.to(ImperialUnits.FAHRENHEIT),
                is(Quantities.getQuantity(new BigDecimal("80.33"), ImperialUnits.FAHRENHEIT)));
    }

    @Test
    public void testFahrenheit2Kelvin() {
        Quantity<Temperature> fahrenheit = Quantities.getQuantity(new BigDecimal("100"), ImperialUnits.FAHRENHEIT);

        Quantity<Temperature> kelvin = fahrenheit.to(Units.KELVIN);
        assertThat(kelvin.getUnit(), is(Units.KELVIN));
        assertThat(kelvin.getValue().doubleValue(), is(closeTo(310.92777777777777778d, DEFAULT_ERROR)));
    }

    @Test
    public void testCelsiusSpecialChar() {
        QuantityType<Temperature> celsius = new QuantityType<>("20 ℃");
        assertThat(celsius, is(new QuantityType<>("20 °C")));
        assertThat(celsius.toFullString(), is("20 °C"));

        assertThat(celsius.getUnit().toString(), is("°C"));
    }

    @Test
    public void testKmh2Mih() {
        Quantity<Speed> kmh = Quantities.getQuantity(BigDecimal.TEN, SIUnits.KILOMETRE_PER_HOUR);

        Quantity<Speed> mph = kmh.to(ImperialUnits.MILES_PER_HOUR);
        assertThat(mph.getUnit(), is(ImperialUnits.MILES_PER_HOUR));
        assertThat(mph.getValue().doubleValue(), is(closeTo(6.21371192237333935d, DEFAULT_ERROR)));
    }

    @Test
    public void testKmh2Knot() {
        Quantity<Speed> kmh = Quantities.getQuantity(new BigDecimal("1.852"), SIUnits.KILOMETRE_PER_HOUR);

        Quantity<Speed> knot = kmh.to(Units.KNOT);
        assertThat(knot.getUnit(), is(Units.KNOT));
        assertThat(knot.getValue().doubleValue(), is(closeTo(1.000, DEFAULT_ERROR)));
    }

    @Test
    public void testKnot2Kmh() {
        Quantity<Speed> knot = Quantities.getQuantity(BigDecimal.TEN, Units.KNOT);

        Quantity<Speed> kmh = knot.to(SIUnits.KILOMETRE_PER_HOUR);
        assertThat(kmh.getUnit(), is(SIUnits.KILOMETRE_PER_HOUR));
        assertThat(kmh.getValue().doubleValue(), is(closeTo(18.52, DEFAULT_ERROR)));
    }

    @Test
    public void testKnotUnitSymbol() {
        assertThat(Units.KNOT.getSymbol(), is("kn"));
        assertThat(Units.KNOT.toString(), is("kn"));
    }

    @Test
    public void testNauticalMile2Kilometre() {
        Quantity<Length> nauticalMile = Quantities.getQuantity(BigDecimal.TEN, Units.NAUTICAL_MILE);

        Quantity<Length> kilometre = nauticalMile.to(MetricPrefix.KILO(SIUnits.METRE));
        assertThat(kilometre.getUnit(), is(MetricPrefix.KILO(SIUnits.METRE)));
        assertThat(kilometre.getValue().doubleValue(), is(closeTo(18.52, DEFAULT_ERROR)));
    }

    @Test
    public void testKilometre2NauticalMile() {
        Quantity<Length> kilometre = Quantities.getQuantity(new BigDecimal("1.852"), MetricPrefix.KILO(SIUnits.METRE));

        Quantity<Length> nauticalMile = kilometre.to(Units.NAUTICAL_MILE);
        assertThat(nauticalMile.getUnit(), is(Units.NAUTICAL_MILE));
        assertThat(nauticalMile.getValue().doubleValue(), is(closeTo(1.000, DEFAULT_ERROR)));
    }

    @Test
    public void testNauticalMileUnitSymbol() {
        assertThat(Units.NAUTICAL_MILE.getSymbol(), is("NM"));
        assertThat(Units.NAUTICAL_MILE.toString(), is("NM"));
    }

    @Test
    public void testNauticalMileParsing() {
        QuantityType<?> distance = new QuantityType<>("16.7 NM");

        assertThat(distance.getUnit(), is(Units.NAUTICAL_MILE));
        assertThat(distance.doubleValue(), is(closeTo(16.7, DEFAULT_ERROR)));

        QuantityType<?> aliasDistance = new QuantityType<>("16.7 nmi");

        assertThat(aliasDistance, is(distance));
        assertThat(aliasDistance.toString(), is("16.7 NM"));
    }

    @Test
    public void testVarUnitSymbol() {
        assertThat(Units.VAR.getSymbol(), is("var"));
        assertThat(Units.VAR.toString(), is("var"));
        assertThat(Units.VAR_HOUR.toString(), is("varh"));
    }

    @Test
    public void testKVarUnitSymbol() {
        assertThat(Units.KILOVAR.toString(), is("kvar"));
        assertThat(Units.KILOVAR_HOUR.toString(), is("kvarh"));

        Quantity<Power> kvar = Quantities.getQuantity(BigDecimal.TEN, MetricPrefix.KILO(Units.VAR));
        assertThat(kvar.getUnit().toString(), is("kvar"));

        Quantity<Energy> kvarh = Quantities.getQuantity(BigDecimal.TEN, MetricPrefix.KILO(Units.VAR_HOUR));
        assertThat(kvarh.getUnit().toString(), is("kvarh"));
    }

    @Test
    public void testKVarHFromString() {
        assertThat(QuantityType.valueOf("2.60 kvarh").getUnit().toString(), is("kvarh"));
    }

    @Test
    public void testVoltAmpereUnitSymbol() {
        assertThat(Units.VOLT_AMPERE.toString(), is("VA"));
        assertThat(Units.VOLT_AMPERE.getSymbol(), is("VA"));
        assertThat(Units.VOLT_AMPERE_HOUR.toString(), is("VAh"));

        Quantity<Power> kVA = Quantities.getQuantity(BigDecimal.TEN, MetricPrefix.KILO(Units.VOLT_AMPERE));
        assertThat(kVA.getUnit().toString(), is("kVA"));

        Quantity<Energy> kVAh = Quantities.getQuantity(BigDecimal.TEN, MetricPrefix.KILO(Units.VOLT_AMPERE_HOUR));
        assertThat(kVAh.getUnit().toString(), is("kVAh"));
    }

    @Test
    public void testVoltAmpereHFromString() {
        assertThat(QuantityType.valueOf("2.60 VAh").getUnit().toString(), is("VAh"));
    }

    @Test
    public void testCm2In() {
        Quantity<Length> cm = Quantities.getQuantity(BigDecimal.TEN, MetricPrefix.CENTI(SIUnits.METRE));

        Quantity<Length> in = cm.to(ImperialUnits.INCH);
        assertThat(in.getUnit(), is(ImperialUnits.INCH));
        assertThat(in.getValue().doubleValue(), is(closeTo(3.93700787401574803d, DEFAULT_ERROR)));
    }

    @Test
    public void testM2Ft() {
        Quantity<Length> cm = Quantities.getQuantity(new BigDecimal("30"), MetricPrefix.CENTI(SIUnits.METRE));

        Quantity<Length> foot = cm.to(ImperialUnits.FOOT);
        assertThat(foot.getUnit(), is(ImperialUnits.FOOT));
        assertThat(foot.getValue().doubleValue(), is(closeTo(0.9842519685039369d, DEFAULT_ERROR)));
    }

    @Test
    public void testM2Yd() {
        Quantity<Length> m = Quantities.getQuantity(BigDecimal.ONE, SIUnits.METRE);

        Quantity<Length> yard = m.to(ImperialUnits.YARD);
        assertThat(yard.getUnit(), is(ImperialUnits.YARD));
        assertThat(yard.getValue().doubleValue(), is(closeTo(1.0936132983377076d, DEFAULT_ERROR)));
    }

    @Test
    public void testM2Ml() {
        Quantity<Length> km = Quantities.getQuantity(BigDecimal.TEN, MetricPrefix.KILO(SIUnits.METRE));

        Quantity<Length> mile = km.to(ImperialUnits.MILE);
        assertThat(mile.getUnit(), is(ImperialUnits.MILE));
        assertThat(mile.getValue().doubleValue(), is(closeTo(6.2137119223733395d, DEFAULT_ERROR)));
    }

    @Test
    public void testLitre2CubicMetre() {
        Quantity<Volume> l = Quantities.getQuantity(BigDecimal.ONE, Units.LITRE);

        Quantity<Volume> m3 = l.to(SIUnits.CUBIC_METRE);
        assertThat(m3.getUnit(), is(SIUnits.CUBIC_METRE));
        assertThat(m3.getValue().doubleValue(), closeTo(0.001, DEFAULT_ERROR));

        QuantityType<Volume> litre = new QuantityType<>("5 l");

        QuantityType<?> cubicMetre = requireNonNull(litre.toUnit(SIUnits.CUBIC_METRE), "Unit conversion failed");
        assertThat(cubicMetre.getUnit(), is(SIUnits.CUBIC_METRE));
        assertThat(cubicMetre.doubleValue(), closeTo(0.005, DEFAULT_ERROR));
    }

    @Test
    public void testCubicMetre2Litre() {
        Quantity<Volume> m3 = Quantities.getQuantity(BigDecimal.ONE, SIUnits.CUBIC_METRE);

        Quantity<Volume> l = m3.to(Units.LITRE);
        assertThat(l.getUnit(), is(Units.LITRE));
        assertThat(l.getValue().doubleValue(), closeTo(1000, DEFAULT_ERROR));

        QuantityType<Volume> cubicMetre = new QuantityType<>("5 m³");

        QuantityType<?> litre = requireNonNull(cubicMetre.toUnit(Units.LITRE), "Unit conversion failed");
        assertThat(litre.getUnit(), is(Units.LITRE));
        assertThat(litre.doubleValue(), closeTo(5000, DEFAULT_ERROR));
    }

    @Test
    public void testLitre2Gallon() {
        Quantity<Volume> l = Quantities.getQuantity(BigDecimal.ONE, Units.LITRE);

        Quantity<Volume> gal = l.to(ImperialUnits.GALLON_LIQUID_US);
        assertThat(gal.getUnit(), is(ImperialUnits.GALLON_LIQUID_US));
        assertThat(gal.getValue().doubleValue(), closeTo(0.2641, 1e-4));

        QuantityType<Volume> litre = new QuantityType<>("5 l");

        QuantityType<?> gallon = requireNonNull(litre.toUnit(ImperialUnits.GALLON_LIQUID_US), "Unit conversion failed");
        assertThat(gallon.getUnit(), is(ImperialUnits.GALLON_LIQUID_US));
        assertThat(gallon.doubleValue(), closeTo(1.3208, 1e-4));
    }

    @Test
    public void testGallon2Litre() {
        Quantity<Volume> gal = Quantities.getQuantity(BigDecimal.ONE, ImperialUnits.GALLON_LIQUID_US);

        Quantity<Volume> l = gal.to(Units.LITRE);
        assertThat(l.getUnit(), is(Units.LITRE));
        assertThat(l.getValue().doubleValue(), closeTo(3.7854, 1e-4));

        QuantityType<Volume> gallon = new QuantityType<>("5 gal");

        QuantityType<?> litre = requireNonNull(gallon.toUnit(Units.LITRE), "Unit conversion failed");
        assertThat(litre.getUnit(), is(Units.LITRE));
        assertThat(litre.doubleValue(), closeTo(18.9270, 1e-4));
    }

    @Test
    public void testFahrenheitUnitSymbol() {
        assertThat(ImperialUnits.FAHRENHEIT.getSymbol(), is("°F"));
        assertThat(ImperialUnits.FAHRENHEIT.toString(), is("°F"));
    }

    @Test
    public void testInchUnitSymbol() {
        assertThat(ImperialUnits.INCH.getSymbol(), is("in"));
        assertThat(ImperialUnits.INCH.toString(), is("in"));
    }

    @Test
    public void testMileUnitSymbol() {
        assertThat(ImperialUnits.MILE.getSymbol(), is("mi"));
        assertThat(ImperialUnits.MILE.toString(), is("mi"));
    }

    @Test
    public void testOneUnitSymbol() {
        assertThat(Units.ONE.getSymbol(), is(""));

        Quantity<Dimensionless> one1 = Quantities.getQuantity(BigDecimal.ONE, Units.ONE);
        Quantity<Dimensionless> one2 = Quantities.getQuantity(BigDecimal.ONE, Units.ONE);

        assertThat(one1.add(one2).toString(), is("2"));
    }

    @Test
    public void testPpm() {
        QuantityType<Dimensionless> ppm = new QuantityType<>("500 ppm");
        assertEquals("0.05 %", requireNonNull(ppm.toUnit(Units.PERCENT), "Unit conversion failed").toString());
    }

    @Test
    public void testSquareCmConversion() {
        QuantityType<Area> m2 = new QuantityType<>("1 m²");
        QuantityType<Area> mm2 = new QuantityType<>("100 mm²");
        QuantityType<Area> km2 = new QuantityType<>("1 km²");

        assertEquals(10000.0, requireNonNull(m2.toUnit("cm²"), "Unit conversion failed").doubleValue(), DEFAULT_ERROR);
        assertEquals(1.0, requireNonNull(mm2.toUnit("cm²"), "Unit conversion failed").doubleValue(), DEFAULT_ERROR);
        assertEquals(1000000.0, requireNonNull(km2.toUnit("m²"), "Unit conversion failed").doubleValue(),
                DEFAULT_ERROR);
    }

    @Test
    public void testCubicCmConversion() {
        QuantityType<Volume> l = new QuantityType<>("1 l");
        QuantityType<Volume> cm3 = new QuantityType<>("1000 cm³");
        QuantityType<Volume> mm3 = new QuantityType<>("1000 mm³");

        assertEquals(1.0, requireNonNull(l.toUnit("dm³"), "Unit conversion failed").doubleValue(), DEFAULT_ERROR);
        assertEquals(1.0, requireNonNull(cm3.toUnit("l"), "Unit conversion failed").doubleValue(), DEFAULT_ERROR);
        assertEquals(1.0, requireNonNull(mm3.toUnit("cm³"), "Unit conversion failed").doubleValue(), DEFAULT_ERROR);
    }

    @Test
    public void testDb() {
        QuantityType<Dimensionless> ratio = new QuantityType<>("100");
        assertEquals(20.0, requireNonNull(ratio.toUnit("dB"), "Unit conversion failed").doubleValue(), DEFAULT_ERROR);
    }

    @Test
    public void testDobsonUnits() {
        // https://en.wikipedia.org/wiki/Dobson_unit
        QuantityType<ArealDensity> oneDU = new QuantityType<>("1 DU");
        QuantityType<ArealDensity> mmolpsq = requireNonNull(
                oneDU.toUnit(MetricPrefix.MILLI(Units.MOLE).multiply(tech.units.indriya.unit.Units.METRE.pow(-2))),
                "Unit conversion failed");
        assertThat(mmolpsq.doubleValue(), is(closeTo(0.4462d, DEFAULT_ERROR)));
        assertThat(requireNonNull(mmolpsq.toUnit(Units.DOBSON_UNIT), "Unit conversion failed").doubleValue(),
                is(closeTo(1, DEFAULT_ERROR)));
    }

    @Test
    public void testBar2Pascal() {
        Quantity<Pressure> bar = Quantities.getQuantity(BigDecimal.ONE, Units.BAR);
        assertThat(bar.to(SIUnits.PASCAL), is(Quantities.getQuantity(100000, SIUnits.PASCAL)));
    }

    @Test
    public void testMicrogramPerCubicMeter2KilogramPerCubicMeter() {
        Quantity<Density> oneKgM3 = Quantities.getQuantity(BigDecimal.ONE, Units.KILOGRAM_PER_CUBICMETRE);
        Quantity<Density> converted = oneKgM3.to(Units.MICROGRAM_PER_CUBICMETRE);
        assertThat(converted.getValue().doubleValue(), is(closeTo(1000000000, DEFAULT_ERROR)));
    }

    @Test
    public void testMicrogramPerCubicMeterUnitSymbol() {
        assertThat(Units.MICROGRAM_PER_CUBICMETRE.toString(), is("µg/m³"));
    }

    @Test
    public void testMicrogramPerCubicMeterFromString() {
        assertThat(QuantityType.valueOf("2.60 µg/m³").getUnit().toString(), is("µg/m³"));
    }

    @Test
    public void testMicrowattPerSquareCentimetre2KilogramPerSquareCentiMetre() {
        Quantity<Intensity> oneMwCm2 = Quantities.getQuantity(BigDecimal.ONE, Units.IRRADIANCE);
        Quantity<Intensity> converted = oneMwCm2.to(Units.MICROWATT_PER_SQUARE_CENTIMETRE);
        assertThat(converted.getValue().doubleValue(), is(100d));
    }

    @Test
    public void testMicrowattPerSquareCentimetreUnitSymbol() {
        assertThat(Units.MICROWATT_PER_SQUARE_CENTIMETRE.toString(), is("µW/cm²"));
    }

    @Test
    public void testMicrowattPerSquareCentimetreFromString() {
        assertThat(QuantityType.valueOf("2.60 µW/cm²").getUnit().toString(),
                anyOf(is("\u00B5W/cm²"), is("\u03BCW/cm²")));

        assertThat(QuantityType.valueOf("2.60 \u03BCW/cm²").getUnit().toString(),
                anyOf(is("\u00B5W/cm²"), is("\u03BCW/cm²")));
    }

    @Test
    public void testElectricCharge() {
        QuantityType<?> oneAh = QuantityType.valueOf("3600 C");
        QuantityType<?> converted = requireNonNull(oneAh.toUnit(Units.AMPERE_HOUR), "Unit conversion failed");
        QuantityType<?> converted2 = requireNonNull(oneAh.toUnit(Units.MILLIAMPERE_HOUR), "Unit conversion failed");
        assertThat(converted.doubleValue(), is(closeTo(1.00, DEFAULT_ERROR)));
        assertEquals("1000 mAh", converted2.toString());
    }

    @Test
    public void testConductivity() {
        QuantityType<?> oneSM = QuantityType.valueOf("1 S/m");
        QuantityType<?> converted = requireNonNull(oneSM.toUnit("µS/cm"), "Unit conversion failed");
        assertThat(converted.toString(), anyOf(is("10000 \u00B5S/cm"), is("10000 \u03BCS/cm")));
    }

    @Test
    public void testSpecificActivity() {
        QuantityType<?> radon = QuantityType.valueOf("37 kBq/m³");
        QuantityType<?> converted = requireNonNull(radon.toUnit("nCi/l"), "Unit conversion failed");
        assertThat(converted.doubleValue(), is(closeTo(1.00, DEFAULT_ERROR)));
    }

    @Test
    public void testRpm() {
        QuantityType<?> oneHertz = QuantityType.valueOf("60 rpm");
        QuantityType<?> converted = requireNonNull(oneHertz.toUnit("Hz"), "Unit conversion failed");
        assertThat(converted.doubleValue(), is(closeTo(1.00, DEFAULT_ERROR)));
    }

    @Test
    public void testCalorie() {
        QuantityType<?> oneCalorie = QuantityType.valueOf("1 cal");
        QuantityType<?> converted = requireNonNull(oneCalorie.toUnit("J"), "Unit conversion failed");
        assertThat(converted.doubleValue(), is(closeTo(4.184, DEFAULT_ERROR)));
    }

    @Test
    public void testKiloCalorie() {
        QuantityType<?> oneKiloCalorie = QuantityType.valueOf("1 kcal");
        QuantityType<?> converted = requireNonNull(oneKiloCalorie.toUnit("J"), "Unit conversion failed");
        assertThat(converted.doubleValue(), is(closeTo(4184.0, DEFAULT_ERROR)));
    }

    @Test
    public void testYearMonthDay() {
        QuantityType<?> year = QuantityType.valueOf("1 y");
        assertThat(year.toString(), is("1 yr"));
        QuantityType<?> converted = requireNonNull(year.toUnit("d"), "Unit conversion failed");
        assertThat(converted.doubleValue(), is(closeTo(365.2425, DEFAULT_ERROR)));
        QuantityType<?> converted2 = requireNonNull(year.toUnit("mo"), "Unit conversion failed");
        assertThat(converted2.doubleValue(), is(closeTo(12.0, DEFAULT_ERROR)));
    }

    @Test
    public void testColorTemperatureAliases() {
        QuantityType<?> value;
        value = QuantityType.valueOf("20 mired");
        assertEquals(Units.MIRED, value.getUnit());
        value = QuantityType.valueOf("20 mirek");
        assertEquals(Units.MIRED, value.getUnit());
        value = QuantityType.valueOf("20 MK⁻¹");
        assertEquals(Units.MIRED, value.getUnit());
    }

    @Test
    public void testGrains() {
        assertThat(ImperialUnits.GRAIN.getSymbol(), is("gr"));
        QuantityType<?> oneHundredGrains = QuantityType.valueOf("100 gr");
        QuantityType<?> converted = requireNonNull(oneHundredGrains.toUnit("g"), "Unit conversion failed");
        assertThat(converted.doubleValue(), is(closeTo(6.479891, DEFAULT_ERROR)));
        assertThat(ImperialUnits.GRAIN_PER_CUBICFOOT.toString(), is("gr/ft³"));
        QuantityType<?> grainDensity = QuantityType.valueOf("20 gr/ft³");
        QuantityType<?> convertedDensity = requireNonNull(grainDensity.toUnit(Units.MICROGRAM_PER_CUBICMETRE),
                "Unit conversion failed");
        assertThat(convertedDensity.doubleValue(), is(closeTo(45767038.211314686, DEFAULT_ERROR)));
    }

    @Test
    public void testArealDensity() {
        QuantityType<?> newspaper = QuantityType.valueOf("72 g/m²");
        QuantityType<?> converted = requireNonNull(newspaper.toUnit(Units.KILOGRAM_PER_SQUARE_METRE),
                "Unit conversion failed");
        assertEquals(converted.doubleValue(), 0.072);
    }

    @Test
    public void testAmountOfSubstance() {
        QuantityType<?> mmolpl = QuantityType.valueOf("0.17833 mmol/l");
        String mmolplDimension = UnitUtils.getDimensionName(mmolpl.getUnit());
        QuantityType<?> dh = QuantityType.valueOf("1 °dH");
        String hDimension = UnitUtils.getDimensionName(dh.getUnit());
        assertEquals(mmolplDimension, hDimension);
        assertTrue("Dimensionless".equalsIgnoreCase(hDimension));
        QuantityType<?> converted = requireNonNull(dh.toUnit("mmol/l"), "Unit conversion failed");
        assertThat(converted.doubleValue(), is(closeTo(mmolpl.doubleValue(), DEFAULT_ERROR)));
    }

    @Test
    public void testSolarIrradiation() {
        QuantityType<?> whpsm2 = QuantityType.valueOf(10, Units.WATT_HOUR_PER_SQUARE_METRE);
        assertThat(whpsm2.getUnit().toString(), is("Wh/m²"));
        QuantityType<?> jpsm2 = QuantityType.valueOf(10, Units.JOULE_PER_SQUARE_METRE);
        assertThat(jpsm2.getUnit().toString(), is("J/m²"));
    }

    private static class QuantityEquals extends IsEqual<Quantity<?>> {
        private Quantity<?> quantity;

        public QuantityEquals(Quantity<?> quantity) {
            super(quantity);
            this.quantity = quantity;
        }

        @Override
        public boolean matches(@Nullable Object actualValue) {
            if (actualValue instanceof Quantity<?> other) {
                if (!other.getUnit().isCompatible(quantity.getUnit())) {
                    return false;
                }
                return Math.abs(other.getValue().doubleValue() - quantity.getValue().doubleValue()) <= DEFAULT_ERROR;
            }
            return false;
        }
    }
}
