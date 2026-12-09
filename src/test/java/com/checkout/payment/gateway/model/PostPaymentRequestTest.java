package com.checkout.payment.gateway.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Derived-value contracts of the request model: zero-padded expiry format for the bank,
 * masking and last-four derivation, and the PCI guarantee that toString never exposes
 * the full PAN or CVV.
 */
class PostPaymentRequestTest {

  private PostPaymentRequest request() {
    return new PostPaymentRequest("2222405343248877", 4, 2025, "GBP", 100, "123");
  }

  @Test
  void expiryDateIsZeroPaddedForTheBank() {
    // Bank wire format is MM/YYYY — single-digit months must be zero-padded ("04/2025").
    assertThat(request().expiryDate()).isEqualTo("04/2025");
  }

  @Test
  void lastFourDigitsAreDerivedFromTheFullPan() {
    assertThat(request().lastFourDigits()).isEqualTo("8877");
  }

  @Test
  void maskedCardNumberHidesEverythingButTheLastFour() {
    String masked = request().maskedCardNumber();
    assertThat(masked).isEqualTo("************8877");
    assertThat(masked).doesNotContain("2222405343248877");
  }

  @Test
  void toStringNeverExposesTheFullPanOrCvv() {
    String logged = request().toString();
    assertThat(logged).doesNotContain("2222405343248877"); // full PAN
    assertThat(logged).doesNotContain("123");              // CVV
    assertThat(logged).contains("************8877");       // masked only
  }

  @Test
  void toStringSurvivesAnInvalidCardNumber() {
    // Defensive: logging a still-unvalidated request must not throw.
    PostPaymentRequest broken = new PostPaymentRequest(null, null, null, null, null, null);
    assertThat(broken.toString()).isNotBlank();
  }

  @Test
  void toStringMarksTooShortCardNumbersAsInvalid() {
    // Covers the branch where the PAN is present but shorter than four digits —
    // toString runs before validation, so junk input must still log safely.
    PostPaymentRequest junk = new PostPaymentRequest("222", 12, 2030, "GBP", 100, "123");
    assertThat(junk.toString()).contains("<invalid>").doesNotContain("222");
  }
}
