package com.checkout.payment.gateway.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.checkout.payment.gateway.client.AcquiringBankClient.BankResponse;
import com.checkout.payment.gateway.exception.BankUnavailableException;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import java.net.URI;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

/**
 * Real HTTP-layer behaviour of the bank client, exercised against a mocked HTTP server
 * (MockRestServiceServer — no Docker needed). This is the coverage the unit suite
 * deliberately skips by mocking the client everywhere else: wire-format mapping,
 * status translation, and the 503 → unknown-outcome doctrine.
 */
class AcquiringBankClientTest {

  private MockRestServiceServer server;
  private AcquiringBankClient client;

  @BeforeEach
  void setUp() {
    RestTemplate restTemplate = new RestTemplate();
    server = MockRestServiceServer.bindTo(restTemplate).build();
    client = new AcquiringBankClient(restTemplate, "http://localhost:8080");
  }

  private PostPaymentRequest request() {
    return new PostPaymentRequest("2222405343248877", 4, 2025, "GBP", 100, "123");
  }

  @Test
  void sendsTheBankWireFormatIncludingZeroPaddedExpiry() throws Exception {
    server.expect(requestTo(new URI("http://localhost:8080/payments")))
        .andExpect(method(HttpMethod.POST))
        .andExpect(jsonPath("$.card_number").value("2222405343248877"))
        .andExpect(jsonPath("$.expiry_date").value("04/2025"))
        .andExpect(jsonPath("$.currency").value("GBP"))
        .andExpect(jsonPath("$.amount").value(100))
        .andExpect(jsonPath("$.cvv").value("123"))
        .andRespond(withSuccess(
            "{\"authorized\": true, \"authorization_code\": \"abc\"}",
            MediaType.APPLICATION_JSON));

    BankResponse response = client.submitPayment(request());

    assertThat(response.authorized()).isTrue();
    assertThat(response.authorization_code()).isEqualTo("abc");
    server.verify();
  }

  @Test
  void authorizedTrueMapsToAuthorized() {
    server.expect(requestTo("http://localhost:8080/payments"))
        .andRespond(withSuccess(
            "{\"authorized\": true, \"authorization_code\": \"abc\"}",
            MediaType.APPLICATION_JSON));

    assertThat(client.submitPayment(request()).authorized()).isTrue();
  }

  @Test
  void authorizedFalseMapsToDeclined() {
    server.expect(requestTo("http://localhost:8080/payments"))
        .andRespond(withSuccess(
            "{\"authorized\": false, \"authorization_code\": null}",
            MediaType.APPLICATION_JSON));

    assertThat(client.submitPayment(request()).authorized()).isFalse();
  }

  @Test
  void bank503TranslatesToUnknownOutcomeNotDeclined() {
    server.expect(requestTo("http://localhost:8080/payments"))
        .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

    assertThatThrownBy(() -> client.submitPayment(request()))
        .isInstanceOf(BankUnavailableException.class);
  }

  @Test
  void readTimeoutTranslatesToUnknownOutcome() {
    // A ResponseCreator that throws IOException is translated by RestTemplate into
    // ResourceAccessException — the same class a real read timeout produces.
    server.expect(requestTo("http://localhost:8080/payments"))
        .andRespond(request -> {
          throw new java.net.SocketTimeoutException("read timed out");
        });

    assertThatThrownBy(() -> client.submitPayment(request()))
        .isInstanceOf(BankUnavailableException.class);
  }

  @Test
  void malformed200BodyIsUnknownOutcomeNotA500() {
    // A 200 whose body fails to deserialize is still an unknown outcome —
    // the bank may have processed the payment — so it must become
    // BankUnavailableException (502), never escape as an unhandled 500.
    server.expect(requestTo("http://localhost:8080/payments"))
        .andRespond(withSuccess("{ not valid json", MediaType.APPLICATION_JSON));

    assertThatThrownBy(() -> client.submitPayment(request()))
        .isInstanceOf(BankUnavailableException.class);
  }

  @Test
  void emptyResponseBodyIsUnknownOutcome() {
    server.expect(requestTo("http://localhost:8080/payments"))
        .andRespond(withStatus(HttpStatus.OK)); // 204-style: no body at all

    assertThatThrownBy(() -> client.submitPayment(request()))
        .isInstanceOf(BankUnavailableException.class);
  }
}
