package com.fintech.core.payment;

public record NameEnquiryResult(
        boolean valid,
        String nameEnquiryRef,
        String bankCode,
        String accountNumber,
        String accountName) {
}
