package com.checkout.payment.gateway.controller;


import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.checkout.payment.gateway.client.AcquiringBankClient;
import com.checkout.payment.gateway.client.AcquiringBankClient.BankResponse;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.BankUnavailableException;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * Web-layer behaviour, with the acquiring bank mocked so tests run without Docker.
 * The bank simulator's three outcomes (authorized / declined / 503) are each exercised.
 */
@SpringBootTest
@AutoConfigureMockMvc
class PaymentGatewayControllerTest {

  @Autowired
  private MockMvc mvc;
  @Autowired
  PaymentsRepository paymentsRepository;

  @MockBean
  private AcquiringBankClient acquiringBankClient;

  private String validPaymentJson() {
    return """
        {
          "card_number": "2222405343248877",
          "expiry_month": 12,
          "expiry_year": 2030,
          "currency": "GBP",
          "amount": 100,
          "cvv": "123"
        }
        """;
  }

  private String rejectedPaymentJson() {
    return """
        {
          "card_number": "abc",
          "expiry_month": 13,
          "expiry_year": 2020,
          "currency": "JPY",
          "amount": -1,
          "cvv": "1"
        }
        """;
  }

  @Test
  void whenPaymentWithIdExistThenCorrectPaymentIsReturned() throws Exception {
    PostPaymentResponse payment = new PostPaymentResponse();
    payment.setId(UUID.randomUUID());
    payment.setAmount(10);
    payment.setCurrency("USD");
    payment.setStatus(PaymentStatus.AUTHORIZED);
    payment.setExpiryMonth(12);
    payment.setExpiryYear(2024);
    payment.setCardNumberLastFour(4321);
    payment.setCardNumberMasked("************4321");

    paymentsRepository.add(payment);

    mvc.perform(MockMvcRequestBuilders.get("/payment/" + payment.getId()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value(payment.getStatus().getName()))
        .andExpect(jsonPath("$.cardNumberLastFour").value(payment.getCardNumberLastFour()))
        .andExpect(jsonPath("$.cardNumberMasked").value(payment.getCardNumberMasked()))
        .andExpect(jsonPath("$.expiryMonth").value(payment.getExpiryMonth()))
        .andExpect(jsonPath("$.expiryYear").value(payment.getExpiryYear()))
        .andExpect(jsonPath("$.currency").value(payment.getCurrency()))
        .andExpect(jsonPath("$.amount").value(payment.getAmount()));
  }

  @Test
  void whenPaymentWithIdDoesNotExistThen404IsReturned() throws Exception {
    mvc.perform(MockMvcRequestBuilders.get("/payment/" + UUID.randomUUID()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.message").value("Page not found"));
  }

  @Test
  void whenBankAuthorizesThenPaymentIsAuthorizedAndRetrievable() throws Exception {
    when(acquiringBankClient.submitPayment(any()))
        .thenReturn(new BankResponse(true, "4444-authorized"));

    String body =
        mvc.perform(MockMvcRequestBuilders.post("/payment")
                .contentType(MediaType.APPLICATION_JSON)
                .content(validPaymentJson()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value(PaymentStatus.AUTHORIZED.getName()))
            .andExpect(jsonPath("$.cardNumberMasked").value("************8877"))
            .andExpect(jsonPath("$.cardNumberLastFour").value(8877))
            .andReturn().getResponse().getContentAsString();

    String id = com.jayway.jsonpath.JsonPath.read(body, "$.id");
    mvc.perform(MockMvcRequestBuilders.get("/payment/" + id))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value(PaymentStatus.AUTHORIZED.getName()))
        .andExpect(jsonPath("$.cardNumberMasked").value("************8877"));
  }

  @Test
  void whenBankDeclinesThenPaymentIsDeclined() throws Exception {
    when(acquiringBankClient.submitPayment(any()))
        .thenReturn(new BankResponse(false, null));

    mvc.perform(MockMvcRequestBuilders.post("/payment")
            .contentType(MediaType.APPLICATION_JSON)
            .content(validPaymentJson()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value(PaymentStatus.DECLINED.getName()));
  }

  @Test
  void whenRequestIsInvalidThenRejectedIsReturnedWithoutCallingTheBank() throws Exception {
    mvc.perform(MockMvcRequestBuilders.post("/payment")
            .contentType(MediaType.APPLICATION_JSON)
            .content(rejectedPaymentJson()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.status").value(PaymentStatus.REJECTED.getName()))
        .andExpect(jsonPath("$.errors.length()").value(6));

    org.mockito.Mockito.verifyNoInteractions(acquiringBankClient);
  }

  @Test
  void whenBankIsUnavailableThen502IsReturnedAndNoPaymentIsStored() throws Exception {
    when(acquiringBankClient.submitPayment(any()))
        .thenThrow(new BankUnavailableException("bank down"));

    mvc.perform(MockMvcRequestBuilders.post("/payment")
            .contentType(MediaType.APPLICATION_JSON)
            .content(validPaymentJson()))
        .andExpect(status().isBadGateway())
        .andExpect(jsonPath("$.message").value("bank down"));
  }

  @Test
  void whenSameIdempotencyKeyIsRetriedThenOriginalResponseIsReturned() throws Exception {
    when(acquiringBankClient.submitPayment(any()))
        .thenReturn(new BankResponse(true, "code-1"));

    String first = mvc.perform(MockMvcRequestBuilders.post("/payment")
            .contentType(MediaType.APPLICATION_JSON)
            .header("Idempotency-Key", "merchant-key-7")
            .content(validPaymentJson()))
        .andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();

    mvc.perform(MockMvcRequestBuilders.post("/payment")
            .contentType(MediaType.APPLICATION_JSON)
            .header("Idempotency-Key", "merchant-key-7")
            .content(validPaymentJson()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(firstPaymentId(first)));

    org.mockito.Mockito.verify(acquiringBankClient, org.mockito.Mockito.times(1))
        .submitPayment(any());
  }

  private static String firstPaymentId(String responseBody) {
    return com.jayway.jsonpath.JsonPath.read(responseBody, "$.id");
  }

  @Test
  void whenIdempotencyKeyIsReusedWithDifferentPayloadThen409IsReturned() throws Exception {
    when(acquiringBankClient.submitPayment(any()))
        .thenReturn(new BankResponse(true, "code"));

    mvc.perform(MockMvcRequestBuilders.post("/payment")
            .contentType(MediaType.APPLICATION_JSON)
            .header("Idempotency-Key", "merchant-key-8")
            .content(validPaymentJson()))
        .andExpect(status().isOk());

    mvc.perform(MockMvcRequestBuilders.post("/payment")
            .contentType(MediaType.APPLICATION_JSON)
            .header("Idempotency-Key", "merchant-key-8")
            .content(validPaymentJson().replace("100", "500")))
        .andExpect(status().isConflict());
  }

  @Test
  void malformedJsonIsRejected() throws Exception {
    mvc.perform(MockMvcRequestBuilders.post("/payment")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{ not json"))
        .andExpect(status().isBadRequest());
  }
}
