package com.checkout.payment.gateway.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** ErrorResponse contract: message in, message out, in both the field and toString. */
class ErrorResponseTest {

  @Test
  void carriesTheMessage() {
    assertThat(new ErrorResponse("Page not found").getMessage()).isEqualTo("Page not found");
  }

  @Test
  void toStringContainsTheMessage() {
    assertThat(new ErrorResponse("Page not found").toString())
        .contains("Page not found");
  }
}
