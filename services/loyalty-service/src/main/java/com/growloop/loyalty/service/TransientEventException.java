package com.growloop.loyalty.service;

/** A dependency is not ready yet (for example the customer link); retried with backoff, then dead-lettered (05 §4). */
public class TransientEventException extends RuntimeException {

    public TransientEventException(String message) {
        super(message);
    }
}
