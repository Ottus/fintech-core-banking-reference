package com.fintech.core.payment.internal;

import com.fintech.core.transfer.NameEnquiryValidatorPort;
import org.springframework.stereotype.Component;

import java.util.Locale;

@Component
public class NameEnquiryValidatorAdapter implements NameEnquiryValidatorPort {

    @Override
    public boolean isValidNameEnquiryRef(
            String nameEnquiryRef,
            String destBankCode,
            String destAccountNumber) {
        if (nameEnquiryRef == null || nameEnquiryRef.isBlank()) {
            return false;
        }
        if (destBankCode == null || destBankCode.isBlank()) {
            return false;
        }
        if (destAccountNumber == null || !destAccountNumber.trim().matches("^\\d{10}$")) {
            return false;
        }
        String normalizedRef = nameEnquiryRef.trim().toUpperCase(Locale.ROOT);
        return normalizedRef.length() >= 3 && !normalizedRef.startsWith("INVALID");
    }
}
