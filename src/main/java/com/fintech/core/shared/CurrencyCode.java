package com.fintech.core.shared;

public enum CurrencyCode {
    NGN(2),
    USD(2),
    GBP(2),
    EUR(2);

    private final int scale;

    CurrencyCode(int scale) {
        this.scale = scale;
    }

    public int scale() {
        return scale;
    }
}
