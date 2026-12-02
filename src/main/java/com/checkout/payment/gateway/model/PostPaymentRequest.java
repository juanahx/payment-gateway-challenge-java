package com.checkout.payment.gateway.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Incoming payment request from a merchant.
 *
 * <p>The card number is the full PAN (14-19 digits). The gateway never persists or logs the
 * full PAN or the CVV (PCI-DSS requirement) — only derived, non-sensitive fields are stored.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record PostPaymentRequest(
    @JsonProperty("card_number") String cardNumber,
    @JsonProperty("expiry_month") Integer expiryMonth,
    @JsonProperty("expiry_year") Integer expiryYear,
    @JsonProperty("currency") String currency,
    @JsonProperty("amount") Integer amount,
    @JsonProperty("cvv") String cvv) {

  /** Expiry formatted for the acquiring bank, e.g. "04/2025". */
  public String expiryDate() {
    return String.format("%02d/%d", expiryMonth, expiryYear);
  }

  public String lastFourDigits() {
    return cardNumber.substring(cardNumber.length() - 4);
  }

  /** Masked PAN for responses and storage, e.g. "************8877". */
  public String maskedCardNumber() {
    return "*".repeat(cardNumber.length() - 4) + lastFourDigits();
  }

  /** Safe log representation — never logs the full card number or CVV. */
  @Override
  public String toString() {
    String safeCard =
        (cardNumber != null && cardNumber.length() >= 4)
            ? maskedCardNumber()
            : "<invalid>";
    return "PostPaymentRequest{cardNumber=" + safeCard
        + ", expiryMonth=" + expiryMonth
        + ", expiryYear=" + expiryYear
        + ", currency=" + currency
        + ", amount=" + amount + '}';
  }
}
