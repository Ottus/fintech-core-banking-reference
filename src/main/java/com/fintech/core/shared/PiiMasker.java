package com.fintech.core.shared;

public final class PiiMasker {

    private PiiMasker() {
    }

    public static String maskAccountNumber(String accountNumber) {
        if (accountNumber == null || accountNumber.isBlank()) {
            return "****";
        }
        String trimmed = accountNumber.trim();
        int len = trimmed.length();
        if (len <= 4) {
            return "*".repeat(len);
        }
        return "*".repeat(len - 4) + trimmed.substring(len - 4);
    }

    public static String maskPhone(String phone) {
        if (phone == null || phone.isBlank()) {
            return "****";
        }
        String trimmed = phone.trim();
        int len = trimmed.length();
        if (len < 7) {
            return "*".repeat(Math.max(4, len));
        }
        return trimmed.substring(0, 3) + "*".repeat(len - 7) + trimmed.substring(len - 4);
    }

    public static String maskEmail(String email) {
        if (email == null || email.isBlank()) {
            return "***";
        }
        String trimmed = email.trim();
        int atIndex = trimmed.indexOf('@');
        if (atIndex <= 0 || atIndex == trimmed.length() - 1) {
            return "***";
        }
        return trimmed.charAt(0) + "***" + trimmed.substring(atIndex);
    }

    public static String sanitizeLog(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '\r' || ch == '\n' || ch == '\t' || Character.isISOControl(ch)) {
                sb.append(' ');
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }
}
