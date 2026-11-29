package com.growloop.engagement.service;

/** A failure expected to clear on retry (for example a loyalty sequence gap): retried with backoff, then dead-lettered. */
public class TransientEventException extends RuntimeException {

    public TransientEventException(String message) {
        super(message);
    }
}
