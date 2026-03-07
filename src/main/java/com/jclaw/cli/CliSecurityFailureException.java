package com.jclaw.cli;

/**
 * Raised for security-sensitive command failures that must map to CLI exit code 4.
 *
 * <p>Command handlers should throw this type directly when the failure means:
 * policy denied an action, audit verification failed, or an install/admission
 * control rejected unsafe content. Wrapping code may detect this type through
 * the cause chain via {@link #isSecurityFailure(Throwable)}.
 */
public class CliSecurityFailureException extends RuntimeException {
    private final boolean alreadyReported;

    public CliSecurityFailureException(String message) {
        this(message, null, false);
    }

    public CliSecurityFailureException(String message, Throwable cause) {
        this(message, cause, false);
    }

    public CliSecurityFailureException(String message, Throwable cause, boolean alreadyReported) {
        super(message, cause);
        this.alreadyReported = alreadyReported;
    }

    public boolean alreadyReported() {
        return alreadyReported;
    }

    public static CliSecurityFailureException reported(String message) {
        return new CliSecurityFailureException(message, null, true);
    }

    public static CliSecurityFailureException reported(String message, Throwable cause) {
        return new CliSecurityFailureException(message, cause, true);
    }

    public static boolean isSecurityFailure(Throwable error) {
        return find(error) != null;
    }

    public static CliSecurityFailureException find(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof CliSecurityFailureException securityFailure) {
                return securityFailure;
            }
            current = current.getCause();
        }
        return null;
    }
}
