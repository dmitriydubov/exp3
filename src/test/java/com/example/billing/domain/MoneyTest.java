package com.example.billing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class MoneyTest {

    @Test
    void parsesAndFormatsFixedTwoDecimals() {
        assertEquals("0.00", Money.ZERO.toString());
        assertEquals("125.50", Money.parse(" 125.5 ").toString());
        assertEquals("42.00", Money.parse("42").toString());
        assertEquals(new BigDecimal("12.34"), Money.parse("12.340").asBigDecimal());
    }

    @Test
    void rejectsBlankInvalidOrExcessScaleInputs() {
        assertThrows(IllegalArgumentException.class, () -> Money.parse(null));
        assertThrows(IllegalArgumentException.class, () -> Money.parse("   "));
        assertThrows(IllegalArgumentException.class, () -> Money.parse("abc"));
        assertThrows(IllegalArgumentException.class, () -> Money.parse("10.125"));
        assertThrows(NullPointerException.class, () -> Money.ofDecimal(null));
    }

    @Test
    void roundsHalfEvenAndSupportsArithmetic() {
        assertEquals("10.02", Money.ofDecimal(new BigDecimal("10.025")).toString());
        assertEquals("10.04", Money.ofDecimal(new BigDecimal("10.035")).toString());

        Money a = Money.parse("100.25");
        Money b = Money.parse("40.50");
        assertEquals("140.75", a.add(b).toString());
        assertEquals("59.75", a.subtract(b).toString());
        assertEquals("300.75", a.multiply(3L).toString());
        assertEquals("0.00", a.multiply(0L).toString());
    }

    @Test
    void comparesSignsEqualityAndHashCode() {
        Money neg = Money.parse("-0.01");
        Money zero = Money.parse("0");
        Money pos = Money.parse("0.01");

        assertTrue(neg.isNegative());
        assertFalse(zero.isNegative());
        assertFalse(pos.isNegative());

        assertFalse(neg.isPositive());
        assertFalse(zero.isPositive());
        assertTrue(pos.isPositive());

        assertTrue(neg.compareTo(zero) < 0);
        assertEquals(0, zero.compareTo(Money.ZERO));
        assertTrue(pos.compareTo(zero) > 0);

        assertEquals(Money.ZERO, zero);
        assertEquals(Money.ZERO.hashCode(), zero.hashCode());
        assertNotEquals(pos, zero);
        assertNotEquals(pos.hashCode(), zero.hashCode());
        assertNotEquals("0.00", zero);

        assertTrue(zero.isZero());
        assertFalse(pos.isZero());
        assertFalse(neg.isZero());
        assertEquals(Money.parse("-0.01"), pos.negate());
        assertEquals(Money.parse("0.01"), neg.negate());
        assertEquals(Money.ZERO, Money.ZERO.negate());
        assertEquals(Money.parse("0.01"), neg.abs());
        assertEquals(Money.parse("0.01"), pos.abs());
        assertEquals(neg, Money.min(neg, pos));
        assertEquals(zero, Money.min(pos, zero));
        assertEquals(pos, Money.min(pos, pos));
    }

    @Test
    void proratesWithHalfEvenRoundingAndValidatesBounds() {
        assertEquals("0.12", Money.parse("1.00").prorate(1, 8).toString());
        assertEquals("0.38", Money.parse("3.00").prorate(1, 8).toString());
        assertEquals("29.03", Money.parse("60.00").prorate(15, 31).toString());
        assertEquals("96.77", Money.parse("200.00").prorate(15, 31).toString());
        assertEquals("0.00", Money.parse("50.00").prorate(0, 30).toString());
        assertEquals("50.00", Money.parse("50.00").prorate(30, 30).toString());

        assertThrows(IllegalArgumentException.class, () -> Money.parse("10.00").prorate(-1, 30));
        assertThrows(IllegalArgumentException.class, () -> Money.parse("10.00").prorate(5, 0));
        assertThrows(IllegalArgumentException.class, () -> Money.parse("10.00").prorate(5, -2));
    }
}
