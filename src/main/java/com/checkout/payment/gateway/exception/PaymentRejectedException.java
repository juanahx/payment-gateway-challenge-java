package com.checkout.payment.gateway.exception;

import java.util.List;

/** Thrown when the request fails gateway validation and is Rejected without calling the bank. */
public class PaymentRejectedException extends RuntimeException {

  private final List<String> errors;

  public PaymentRejectedException(List<String> errors) {
    super("Payment request was rejected");
    this.errors = List.copyOf(errors);
  }

  public List<String> getErrors() {
    return errors;
  }
}
