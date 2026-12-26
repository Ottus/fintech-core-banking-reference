package com.fintech.core.shared;

public final class DomainExceptions {

    private DomainExceptions() {
    }

    public static class InsufficientFundsException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public InsufficientFundsException(String message) {
            super(message);
        }
    }

    public static class IdempotencyConflictException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public IdempotencyConflictException(String message) {
            super(message);
        }
    }

    public static class ServiceUnavailableException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public ServiceUnavailableException(String message) {
            super(message);
        }

        public ServiceUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public static class ResourceForbiddenException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public ResourceForbiddenException(String message) {
            super(message);
        }
    }

    public static class BadRequestException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public BadRequestException(String message) {
            super(message);
        }
    }
}
