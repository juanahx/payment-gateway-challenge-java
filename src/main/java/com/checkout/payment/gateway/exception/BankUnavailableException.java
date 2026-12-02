package com.checkout.payment.gateway.exception;

/**
 * Thrown when the acquiring bank cannot be reached or answers with an error, so the outcome
 * of the payment is <em>unknown</em>. This is deliberately not modelled as Declined: the
 * bank never made a decision. Mapped to HTTP 502 for the merchant.
 */
public class BankUnavailableException extends RuntimeException {

  public BankUnavailableException(String message) {
    super(message);
  }
}
