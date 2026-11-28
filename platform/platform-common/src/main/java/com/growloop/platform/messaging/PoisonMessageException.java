package com.growloop.platform.messaging;

/** A message that can never be processed (invalid envelope, unknown version, tenant mismatch): sent to the DLT without retries. */
public class PoisonMessageException extends RuntimeException {

    public PoisonMessageException(String message) {
        super(message);
    }

    public PoisonMessageException(String message, Throwable cause) {
        super(message, cause);
    }
}
