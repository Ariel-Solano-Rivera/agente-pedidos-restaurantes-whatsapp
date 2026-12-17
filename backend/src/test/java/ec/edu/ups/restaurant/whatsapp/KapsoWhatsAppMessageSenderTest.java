package ec.edu.ups.restaurant.whatsapp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;

class KapsoWhatsAppMessageSenderTest {
  @Test
  void routesSandboxAndMetaNumbersToTheirOwnEndpoints() throws Exception {
    HttpServer kapsoServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    HttpServer metaServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    AtomicReference<String> kapsoKey = new AtomicReference<>();
    AtomicReference<String> metaBearer = new AtomicReference<>();
    kapsoServer.createContext("/v24.0/" + "597907523413541" + "/messages", exchange -> {
      kapsoKey.set(exchange.getRequestHeaders().getFirst("X-API-Key"));
      reply(exchange);
    });
    metaServer.createContext("/v23.0/meta-phone/messages", exchange -> {
      metaBearer.set(exchange.getRequestHeaders().getFirst("Authorization"));
      reply(exchange);
    });
    kapsoServer.start();
    metaServer.start();
    try {
      var meta = new WhatsAppProperties("", "", "meta-token", "meta-phone", "", "", "v23.0",
        "http://127.0.0.1:" + metaServer.getAddress().getPort());
      var kapso = new KapsoProperties("kapso-key", "", "597907523413541", "", "v24.0",
        "http://127.0.0.1:" + kapsoServer.getAddress().getPort());
      var sender = new RoutingWhatsAppMessageSender(meta, kapso, WebClient.builder());
      sender.sendText(kapso.phoneNumberId(), "593999111222", "Hola").block(Duration.ofSeconds(5));
      sender.sendText(meta.phoneNumberId(), "593999111222", "Hola").block(Duration.ofSeconds(5));
      assertThat(kapsoKey.get()).isEqualTo("kapso-key");
      assertThat(metaBearer.get()).isEqualTo("Bearer meta-token");
    } finally {
      kapsoServer.stop(0);
      metaServer.stop(0);
    }
  }

  private static void reply(com.sun.net.httpserver.HttpExchange exchange) throws java.io.IOException {
    exchange.getRequestBody().readAllBytes();
    byte[] response = "{\"messages\":[{\"id\":\"wamid.example\"}]}".getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", "application/json");
    exchange.sendResponseHeaders(200, response.length);
    try (var output = exchange.getResponseBody()) { output.write(response); }
  }

  @Test
  void sendsConfirmationWithKapsoKeyAndTheSameCloudApiPayload() throws Exception {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    AtomicReference<String> requestBody = new AtomicReference<>();
    AtomicReference<String> requestKey = new AtomicReference<>();
    server.createContext("/v24.0/597907523413541/messages", exchange -> {
      requestKey.set(exchange.getRequestHeaders().getFirst("X-API-Key"));
      requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      byte[] response = "{\"messages\":[{\"id\":\"wamid.kapso.example\"}]}".getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().set("Content-Type", "application/json");
      exchange.sendResponseHeaders(200, response.length);
      try (var output = exchange.getResponseBody()) { output.write(response); }
    });
    server.start();
    try {
      var properties = new KapsoProperties("test-key", "", "597907523413541", "", "v24.0",
        "http://127.0.0.1:" + server.getAddress().getPort());
      var sender = new KapsoWhatsAppMessageSender(properties, WebClient.builder());
      var sent = sender.sendConfirmation(properties.phoneNumberId(), "593999111222", "Total: $7.50", "CONFIRM_ORDER:abc")
        .block(Duration.ofSeconds(5));
      assertThat(sent.externalMessageId()).isEqualTo("wamid.kapso.example");
      assertThat(requestKey.get()).isEqualTo("test-key");
      var json = new ObjectMapper().readTree(requestBody.get());
      assertThat(json.path("type").asText()).isEqualTo("interactive");
      assertThat(json.path("interactive").path("action").path("buttons").get(0).path("reply").path("id").asText())
        .isEqualTo("CONFIRM_ORDER:abc");
    } finally {
      server.stop(0);
    }
  }
}
