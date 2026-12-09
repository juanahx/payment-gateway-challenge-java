package com.checkout.payment.gateway.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.checkout.payment.gateway.model.PostPaymentRequest;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Behaviour contracts of request validation. Every rule from the product requirements is
 * exercised at its boundary, plus the "collect all violations" contract.
 */
class PaymentRequestValidatorTest {

  private final PaymentRequestValidator validator = new PaymentRequestValidator();

  private PostPaymentRequest validRequest() {
    return new PostPaymentRequest("2222405343248877", 12, 2030, "GBP", 100, "123");
  }

  private List<String> validate(PostPaymentRequest request) {
    return validator.validate(request);
  }

  @Test
  void validRequestHasNoViolations() {
    assertThat(validate(validRequest())).isEmpty();
  }

  @Test
  void cardNumberShorterThanFourteenIsRejected() {
    PostPaymentRequest request =
        new PostPaymentRequest("2222405343248", 12, 2030, "GBP", 100, "123");
    assertThat(validate(request)).anyMatch(e -> e.contains("between 14 and 19"));
  }

  @Test
  void cardNumberLongerThanNineteenIsRejected() {
    PostPaymentRequest request =
        new PostPaymentRequest("22224053432488770000", 12, 2030, "GBP", 100, "123");
    assertThat(validate(request)).anyMatch(e -> e.contains("between 14 and 19"));
  }

  @Test
  void cardNumberWithNonNumericCharactersIsRejected() {
    PostPaymentRequest request =
        new PostPaymentRequest("222240534324887a", 12, 2030, "GBP", 100, "123");
    assertThat(validate(request)).anyMatch(e -> e.contains("numeric"));
  }

  @Test
  void missingCardNumberIsRejected() {
    PostPaymentRequest request = new PostPaymentRequest(null, 12, 2030, "GBP", 100, "123");
    assertThat(validate(request)).anyMatch(e -> e.contains("Card number is required"));
  }

  @Test
  void expiryMonthBelowOneIsRejected() {
    PostPaymentRequest request = new PostPaymentRequest("2222405343248877", 0, 2030, "GBP", 100, "123");
    assertThat(validate(request)).anyMatch(e -> e.contains("Expiry month must be between 1 and 12"));
  }

  @Test
  void expiryMonthAboveTwelveIsRejected() {
    PostPaymentRequest request = new PostPaymentRequest("2222405343248877", 13, 2030, "GBP", 100, "123");
    assertThat(validate(request)).anyMatch(e -> e.contains("Expiry month must be between 1 and 12"));
  }

  @Test
  void expiryDateInThePastIsRejected() {
    PostPaymentRequest request = new PostPaymentRequest("2222405343248877", 1, 2020, "GBP", 100, "123");
    assertThat(validate(request)).anyMatch(e -> e.contains("in the future"));
  }

  @Test
  void expiryDateInTheCurrentMonthIsValid() {
    // Assumption: a card expiring during the current month is still usable.
    YearMonthHelper helper = new YearMonthHelper();
    PostPaymentRequest request =
        new PostPaymentRequest("2222405343248877", helper.currentMonth(), helper.currentYear(), "GBP", 100, "123");
    assertThat(validate(request)).isEmpty();
  }

  @Test
  void currencyLongerThanThreeCharactersIsRejected() {
    PostPaymentRequest request = new PostPaymentRequest("2222405343248877", 12, 2030, "GBPP", 100, "123");
    assertThat(validate(request)).anyMatch(e -> e.contains("3 characters"));
  }

  @Test
  void currencyOutsideWhitelistIsRejected() {
    PostPaymentRequest request = new PostPaymentRequest("2222405343248877", 12, 2030, "JPY", 100, "123");
    assertThat(validate(request)).anyMatch(e -> e.contains("Currency must be one of"));
  }

  @Test
  void zeroAmountIsRejected() {
    PostPaymentRequest request = new PostPaymentRequest("2222405343248877", 12, 2030, "GBP", 0, "123");
    assertThat(validate(request)).anyMatch(e -> e.contains("positive integer"));
  }

  @Test
  void negativeAmountIsRejected() {
    PostPaymentRequest request = new PostPaymentRequest("2222405343248877", 12, 2030, "GBP", -5, "123");
    assertThat(validate(request)).anyMatch(e -> e.contains("positive integer"));
  }

  @Test
  void cvvShorterThanThreeDigitsIsRejected() {
    PostPaymentRequest request = new PostPaymentRequest("2222405343248877", 12, 2030, "GBP", 100, "12");
    assertThat(validate(request)).anyMatch(e -> e.contains("CVV"));
  }

  @Test
  void fourDigitCvvIsValid() {
    PostPaymentRequest request = new PostPaymentRequest("2222405343248877", 12, 2030, "GBP", 100, "1234");
    assertThat(validate(request)).isEmpty();
  }

  @Test
  void cvvWithNonNumericCharactersIsRejected() {
    PostPaymentRequest request = new PostPaymentRequest("2222405343248877", 12, 2030, "GBP", 100, "12a");
    assertThat(validate(request)).anyMatch(e -> e.contains("CVV must only contain numeric"));
  }

  @Test
  void allViolationsAreReportedTogether() {
    // One request that breaks five rules at once must report all five, not just the first.
    PostPaymentRequest request = new PostPaymentRequest("abc", 13, 2020, "JPY", -1, "1");
    List<String> errors = validate(request);
    assertThat(errors).hasSize(6);
  }

  /** Small helper so expiry tests stay valid regardless of when they run. */
  static class YearMonthHelper {
    int currentMonth() {
      return java.time.YearMonth.now().getMonthValue();
    }

    int currentYear() {
      return java.time.YearMonth.now().getYear();
    }
  }

  @Test
  void allFieldsMissingReportsEveryRequiredMessage() {
    // One request that is missing everything covers all six null-branch paths at once.
    PostPaymentRequest empty = new PostPaymentRequest(null, null, null, null, null, null);
    List<String> errors = validate(empty);
    assertThat(errors).anyMatch(e -> e.contains("Card number is required"))
        .anyMatch(e -> e.contains("Expiry month is required"))
        .anyMatch(e -> e.contains("Expiry year is required"))
        .anyMatch(e -> e.contains("Currency is required"))
        .anyMatch(e -> e.contains("Amount is required"))
        .anyMatch(e -> e.contains("CVV is required"));
  }
}

