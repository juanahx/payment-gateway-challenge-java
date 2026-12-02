package com.checkout.payment.gateway.service;

import com.checkout.payment.gateway.model.PostPaymentRequest;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Validates a merchant payment request against the gateway's product rules.
 *
 * <p>A request that fails any rule is <em>Rejected</em> before the acquiring bank is called.
 * All violations are collected and reported together, so merchants see every problem with
 * their request in one round trip.
 */
@Component
public class PaymentRequestValidator {

  /** Assumption: the gateway accepts a fixed whitelist of currencies (see DESIGN.md). */
  static final Set<String> SUPPORTED_CURRENCIES = Set.of("USD", "GBP", "EUR");

  private static final int CARD_NUMBER_MIN = 14;
  private static final int CARD_NUMBER_MAX = 19;
  private static final int MINOR_UNIT_AMOUNT_MIN = 1;
  private static final int CVV_MIN_LENGTH = 3;
  private static final int CVV_MAX_LENGTH = 4;

  /** @return the list of violations; empty means the request may proceed to the bank. */
  public List<String> validate(PostPaymentRequest request) {
    List<String> errors = new ArrayList<>();
    validateCardNumber(request.cardNumber(), errors);
    validateExpiry(request.expiryMonth(), request.expiryYear(), errors);
    validateCurrency(request.currency(), errors);
    validateAmount(request.amount(), errors);
    validateCvv(request.cvv(), errors);
    return errors;
  }

  private void validateCardNumber(String cardNumber, List<String> errors) {
    if (isMissing(cardNumber)) {
      errors.add("Card number is required");
      return;
    }
    if (cardNumber.length() < CARD_NUMBER_MIN || cardNumber.length() > CARD_NUMBER_MAX) {
      errors.add(
          "Card number must be between "
              + CARD_NUMBER_MIN
              + " and "
              + CARD_NUMBER_MAX
              + " characters long");
    }
    if (!cardNumber.matches("\\d+")) {
      errors.add("Card number must only contain numeric characters");
    }
  }

  private void validateExpiry(Integer month, Integer year, List<String> errors) {
    if (month == null) {
      errors.add("Expiry month is required");
    } else if (month < 1 || month > 12) {
      errors.add("Expiry month must be between 1 and 12");
    }
    if (year == null) {
      errors.add("Expiry year is required");
    }
    if (month != null && year != null && month >= 1 && month <= 12) {
      // The combination of expiry month + year must be in the future.
      if (YearMonth.of(year, month).isBefore(YearMonth.now())) {
        errors.add("Expiry date must be in the future");
      }
    }
  }

  private void validateCurrency(String currency, List<String> errors) {
    if (isMissing(currency)) {
      errors.add("Currency is required");
      return;
    }
    if (currency.length() != 3) {
      errors.add("Currency must be 3 characters long");
    } else if (!SUPPORTED_CURRENCIES.contains(currency.toUpperCase())) {
      errors.add("Currency must be one of: " + String.join(", ", SUPPORTED_CURRENCIES));
    }
  }

  private void validateAmount(Integer amount, List<String> errors) {
    if (amount == null) {
      errors.add("Amount is required");
    } else if (amount < MINOR_UNIT_AMOUNT_MIN) {
      errors.add(
          "Amount must be a positive integer in the minor currency unit (e.g. $10.50 = 1050)");
    }
  }

  private void validateCvv(String cvv, List<String> errors) {
    if (isMissing(cvv)) {
      errors.add("CVV is required");
      return;
    }
    if (cvv.length() < CVV_MIN_LENGTH || cvv.length() > CVV_MAX_LENGTH) {
      errors.add("CVV must be between " + CVV_MIN_LENGTH + " and " + CVV_MAX_LENGTH + " digits");
    } else if (!cvv.matches("\\d+")) {
      errors.add("CVV must only contain numeric characters");
    }
  }

  private boolean isMissing(String value) {
    return value == null || value.isBlank();
  }
}
