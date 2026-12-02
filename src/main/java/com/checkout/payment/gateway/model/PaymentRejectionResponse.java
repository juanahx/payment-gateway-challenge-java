package com.checkout.payment.gateway.model;

import com.checkout.payment.gateway.enums.PaymentStatus;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** Response returned when a payment request is Rejected before reaching the bank. */
public record PaymentRejectionResponse(
    @JsonProperty("status") String status, @JsonProperty("errors") List<String> errors) {

  public static PaymentRejectionResponse of(List<String> errors) {
    return new PaymentRejectionResponse(PaymentStatus.REJECTED.getName(), errors);
  }
}
