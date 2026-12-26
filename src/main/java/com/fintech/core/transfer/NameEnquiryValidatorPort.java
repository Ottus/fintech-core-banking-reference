package com.fintech.core.transfer;

public interface NameEnquiryValidatorPort {

    boolean isValidNameEnquiryRef(String nameEnquiryRef, String destBankCode, String destAccountNumber);
}
