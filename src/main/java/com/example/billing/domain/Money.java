package com.example.billing.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * Monetary amount with fixed two-decimal precision and HALF_EVEN rounding.
 */
public final class Money implements Comparable<Money> {

    private static final int SCALE = 2;
    public static final Money ZERO = new Money(BigDecimal.ZERO.setScale(SCALE, RoundingMode.HALF_EVEN));

    private final BigDecimal amount;

    private Money(BigDecimal amount) {
        this.amount = amount;
    }

    public static Money parse(String raw) {
        BigDecimal parsed = new BigDecimal(requireNonBlank(raw));
        if (parsed.stripTrailingZeros().scale() > SCALE) {
            throw new IllegalArgumentException("scale exceeds two decimals");
        }
        return ofDecimal(parsed);
    }

    private static String requireNonBlank(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("amount is null");
        }
        return raw.trim();
    }

    public static Money ofDecimal(BigDecimal value) {
        Objects.requireNonNull(value, "value");
        return new Money(value.setScale(SCALE, RoundingMode.HALF_EVEN));
    }

    public BigDecimal asBigDecimal() {
        return amount;
    }

    public Money add(Money other) {
        return new Money(amount.add(other.amount));
    }

    public Money subtract(Money other) {
        return new Money(amount.subtract(other.amount));
    }

    public Money multiply(long factor) {
        BigDecimal product = amount.multiply(BigDecimal.valueOf(factor));
        return new Money(product.setScale(SCALE, RoundingMode.HALF_EVEN));
    }

    public Money prorate(long remainingDays, long totalDays) {
        if (remainingDays < 0L || totalDays <= 0L) {
            throw new IllegalArgumentException("invalid proration ratio");
        }
        BigDecimal multiplied = amount.multiply(BigDecimal.valueOf(remainingDays));
        return new Money(multiplied.divide(BigDecimal.valueOf(totalDays), SCALE, RoundingMode.HALF_EVEN));
    }

    public Money negate() {
        return new Money(amount.negate());
    }

    public Money abs() {
        return new Money(amount.abs());
    }

    public static Money min(Money a, Money b) {
        return a.compareTo(b) <= 0 ? a : b;
    }

    public boolean isNegative() {
        return amount.signum() < 0;
    }

    public boolean isPositive() {
        return amount.signum() > 0;
    }

    public boolean isZero() {
        return amount.signum() == 0;
    }

    @Override
    public int compareTo(Money other) {
        return amount.compareTo(other.amount);
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof Money other && amount.equals(other.amount);
    }

    @Override
    public int hashCode() {
        return amount.hashCode();
    }

    @Override
    public String toString() {
        return amount.toPlainString();
    }
}
