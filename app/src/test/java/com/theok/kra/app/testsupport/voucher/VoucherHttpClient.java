package com.theok.kra.app.testsupport.voucher;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.theok.kra.platform.database.json.JooqJsonSupport;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;

/** HTTP test fixture for the Voucher controller contract. */
public final class VoucherHttpClient {
  private final String applicationUrl;
  private final HttpClient http = HttpClient.newHttpClient();
  private final ObjectMapper objectMapper = JooqJsonSupport.objectMapper();

  public VoucherHttpClient(String applicationUrl) {
    this.applicationUrl = applicationUrl;
  }

  public Voucher create() throws Exception {
    return create(1);
  }

  public Voucher create(int initialCapacity) throws Exception {
    var payload =
        objectMapper.createObjectNode().put("initialCapacity", initialCapacity).toString();
    var response =
        http.send(
            HttpRequest.newBuilder(URI.create(applicationUrl + "/vouchers"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(201, response.statusCode(), response.body());
    return new Voucher(
        UUID.fromString(objectMapper.readTree(response.body()).required("id").asText()));
  }

  public void redeem(UUID voucherId, UUID requestId) throws Exception {
    var response =
        http.send(
            HttpRequest.newBuilder(
                    URI.create(applicationUrl + "/vouchers/" + voucherId + "/redemptions"))
                .header("Idempotency-Key", requestId.toString())
                .POST(HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(200, response.statusCode(), response.body());
    var json = objectMapper.readTree(response.body());
    assertEquals("SUCCEEDED", json.required("status").asText());
    assertEquals(voucherId, UUID.fromString(json.required("voucherId").asText()));
    assertEquals(requestId, UUID.fromString(json.required("requestId").asText()));
  }

  public record Voucher(UUID id) {}
}
