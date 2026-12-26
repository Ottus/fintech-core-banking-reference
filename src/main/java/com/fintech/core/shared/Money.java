package com.fintech.core.shared;

import com.fintech.core.shared.DomainExceptions.BadRequestException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import java.util.regex.Pattern;

public record Money(BigDecimal amount, CurrencyCode currency) implements Comparable<Money> {

    private static final Pattern STRICT_DECIMAL_PATTERN = Pattern.compile("^[+-]?\\d+(\\.\\d+)?$");

    public Money {
        Objects.requireNonNull(amount, "Amount must not be null");
        Objects.requireNonNull(currency, "Currency must not be null");
        if (amount.stripTrailingZeros().scale() > currency.scale()) {
            throw new BadRequestException(
                    "Amount exceeds allowed decimal scale of " + currency.scale() + " for " + currency);
        }
        amount = amount.setScale(currency.scale(), RoundingMode.HALF_EVEN);
    }

    public static Money of(BigDecimal amount, CurrencyCode currency) {
        return new Money(amount, currency);
    }

    public static Money of(String rawAmount, CurrencyCode currency) {
        if (rawAmount == null || rawAmount.isBlank()) {
            throw new BadRequestException("Amount must not be blank");
        }
        String trimmed = rawAmount.trim();
        if (!STRICT_DECIMAL_PATTERN.matcher(trimmed).matches()) {
            throw new BadRequestException("Invalid monetary amount format");
        }
        try {
            return new Money(new BigDecimal(trimmed), currency);
        } catch (NumberFormatException ex) {
            throw new BadRequestException("Invalid monetary amount");
        }
    }

    public static Money ofPositive(BigDecimal amount, CurrencyCode currency) {
        Money money = of(amount, currency);
        if (!money.isPositive()) {
            throw new BadRequestException("Amount must be strictly positive");
        }
        return money;
    }

    public static Money ofPositive(String rawAmount, CurrencyCode currency) {
        Money money = of(rawAmount, currency);
        if (!money.isPositive()) {
            throw new BadRequestException("Amount must be strictly positive");
        }
        return money;
    }

    public static Money zero(CurrencyCode currency) {
        return new Money(BigDecimal.ZERO, currency);
    }

    public Money add(Money other) {
        requireSameCurrency(other);
        return new Money(this.amount.add(other.amount), this.currency);
    }

    public Money subtract(Money other) {
        requireSameCurrency(other);
        return new Money(this.amount.subtract(other.amount), this.currency);
    }

    public boolean isPositive() {
        return amount.compareTo(BigDecimal.ZERO) > 0;
    }

    public boolean isZero() {
        return amount.compareTo(BigDecimal.ZERO) == 0;
    }

    public boolean isNegative() {
        return amount.compareTo(BigDecimal.ZERO) < 0;
    }

    @Override
    public int compareTo(Money other) {
        requireSameCurrency(other);
        return this.amount.compareTo(other.amount);
    }

    private void requireSameCurrency(Money other) {
        Objects.requireNonNull(other, "Other money value must not be null");
        if (this.currency != other.currency) {
            throw new BadRequestException("Currency mismatch: " + this.currency + " vs " + other.currency);
        }
    }
}
