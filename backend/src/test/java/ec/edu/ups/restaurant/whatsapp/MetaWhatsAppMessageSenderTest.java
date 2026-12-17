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

class MetaWhatsAppMessageSenderTest {
  @Test
  void sendsOneReplyButtonWithTheSummaryAndActionId() throws Exception {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    AtomicReference<String> requestBody = new AtomicReference<>();
    server.createContext("/v23.0/phone-id/messages", exchange -> {
      requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      byte[] response = "{\"messages\":[{\"id\":\"wamid.example\"}]}".getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().set("Content-Type", "application/json");
      exchange.sendResponseHeaders(200, response.length);
      try (var output = exchange.getResponseBody()) { output.write(response); }
    });
    server.start();
    try {
      var properties = new WhatsAppProperties("", "", "dummy-token", "phone-id", "", "", "v23.0",
        "http://127.0.0.1:" + server.getAddress().getPort());
      var sender = new MetaWhatsAppMessageSender(properties, WebClient.builder());
      var sent = sender.sendConfirmation("phone-id", "593999111222", "Resumen: total $7.50", "CONFIRM_ORDER:abc")
        .block(Duration.ofSeconds(5));
      assertThat(sent.externalMessageId()).isEqualTo("wamid.example");
      var json = new ObjectMapper().readTree(requestBody.get());
      assertThat(json.path("type").asText()).isEqualTo("interactive");
      assertThat(json.path("interactive").path("type").asText()).isEqualTo("button");
      assertThat(json.path("interactive").path("body").path("text").asText()).isEqualTo("Resumen: total $7.50");
      var buttons = json.path("interactive").path("action").path("buttons");
      assertThat(buttons).hasSize(1);
      assertThat(buttons.get(0).path("reply").path("id").asText()).isEqualTo("CONFIRM_ORDER:abc");
      assertThat(buttons.get(0).path("reply").path("title").asText()).isEqualTo("Confirmar pedido");
    } finally {
      server.stop(0);
    }
  }
}
