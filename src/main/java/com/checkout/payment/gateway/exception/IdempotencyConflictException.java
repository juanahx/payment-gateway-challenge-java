package com.checkout.payment.gateway.exception;

/** Thrown when an Idempotency-Key is reused while in flight or with a different payload. */
public class IdempotencyConflictException extends RuntimeException {

  public IdempotencyConflictException(String message) {
    super(message);
  }
}
