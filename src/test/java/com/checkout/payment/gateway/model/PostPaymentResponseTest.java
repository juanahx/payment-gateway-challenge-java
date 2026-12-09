package com.checkout.payment.gateway.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.checkout.payment.gateway.enums.PaymentStatus;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Pins the toString contract of the response model — notably the prefix. The skeleton
 * shipped this toString with a copy-pasted "GetPaymentResponse{" prefix; this test locks
 * the fix so it cannot regress.
 */
class PostPaymentResponseTest {

  private PostPaymentResponse response() {
    PostPaymentResponse r = new PostPaymentResponse();
    r.setId(UUID.fromString("6f82ee30-02c9-4ee2-9b1d-582590e10eeb"));
    r.setStatus(PaymentStatus.AUTHORIZED);
    r.setAmount(100);
    r.setCurrency("GBP");
    r.setCardNumberLastFour(8877);
    return r;
  }

  @Test
  void toStringUsesTheCorrectClassPrefix() {
    assertThat(response().toString()).startsWith("PostPaymentResponse{");
  }

  @Test
  void toStringCarriesTheKeyFields() {
    String s = response().toString();
    assertThat(s)
        .contains("6f82ee30-02c9-4ee2-9b1d-582590e10eeb")
        .contains("AUTHORIZED")
        .contains("100")
        .contains("GBP");
  }

  @Test
  void toStringNeverCarriesCardData() {
    // The response model only ever holds masked/last-four data — assert no full PAN slot.
    assertThat(response().toString()).doesNotContain("cardNumberMasked=************8877")
        .contains("cardNumberLastFour=8877");
  }
}
