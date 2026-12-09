package com.checkout.payment.gateway.integration;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.checkout.payment.gateway.enums.PaymentStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * TRUE integration test: the real gateway (real Spring context, real bank client, real
 * HTTP semantics) talks to a REAL bank simulator container started by Testcontainers.
 *
 * <p>Unlike the controller unit tests (which mock the bank), this exercises the actual
 * wire format over an actual HTTP connection — the layer no mocked test can cover.
 * Skipped automatically on machines without Docker.
 *
 * <p>Outcome routing (from the simulator config): card ending odd → Authorized,
 * even → Declined, 0 → bank 503 → gateway 502.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class PaymentGatewayIntegrationTest {

  @Container
  static final GenericContainer<?> BANK_SIMULATOR =
      new GenericContainer<>("bbyars/mountebank:2.8.1")
          .withExposedPorts(2525)
          .withFileSystemBind("imposters", "/imposters", org.testcontainers.containers.BindMode.READ_ONLY)
          .withCommand("--configfile /imposters/bank_simulator.ejs --allowInjection")
          .waitingFor(Wait.forHttp("/").forPort(2525));

  @Autowired
  private MockMvc mvc;

  @DynamicPropertySource
  static void bankUrl(DynamicPropertyRegistry registry) {
    registry.add(
        "acquiring-bank.url",
        () -> "http://" + BANK_SIMULATOR.getHost() + ":" + BANK_SIMULATOR.getMappedPort(8080));
  }

  private String paymentJsonEndingWith(String lastDigit) {
    String card = "22224053432488" + lastDigit; // 16 digits, last digit controls outcome
    return """
        {
          "card_number": "%s",
          "expiry_month": 12,
          "expiry_year": 2030,
          "currency": "GBP",
          "amount": 100,
          "cvv": "123"
        }
        """.formatted(card);
  }

  @Test
  void oddCardIsAuthorizedByTheRealSimulator() throws Exception {
    mvc.perform(post("/payment")
            .contentType(MediaType.APPLICATION_JSON)
            .content(paymentJsonEndingWith("7")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value(PaymentStatus.AUTHORIZED.getName()))
        .andExpect(jsonPath("$.cardNumberMasked").value("************8877"));
  }

  @Test
  void evenCardIsDeclinedByTheRealSimulator() throws Exception {
    mvc.perform(post("/payment")
            .contentType(MediaType.APPLICATION_JSON)
            .content(paymentJsonEndingWith("8")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value(PaymentStatus.DECLINED.getName()));
  }

  @Test
  void bankUnavailableMapsTo502() throws Exception {
    mvc.perform(post("/payment")
            .contentType(MediaType.APPLICATION_JSON)
            .content(paymentJsonEndingWith("0")))
        .andExpect(status().isBadGateway());
  }

  @Test
  void invalidRequestIsRejectedWithoutReachingTheSimulator() throws Exception {
    mvc.perform(post("/payment")
            .contentType(MediaType.APPLICATION_JSON)
            .content(rejectedJson()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.status").value(PaymentStatus.REJECTED.getName()));
  }

  @Test
  void authorizedPaymentIsThenRetrievable() throws Exception {
    String body = mvc.perform(post("/payment")
            .contentType(MediaType.APPLICATION_JSON)
            .content(paymentJsonEndingWith("3")))
        .andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();

    String id = com.jayway.jsonpath.JsonPath.read(body, "$.id");

    mvc.perform(get("/payment/" + id))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.cardNumberMasked").value("************8873"));
  }

  private String rejectedJson() {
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
}
