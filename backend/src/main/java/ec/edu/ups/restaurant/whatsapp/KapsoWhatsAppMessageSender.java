package ec.edu.ups.restaurant.whatsapp;

import com.fasterxml.jackson.databind.JsonNode;
import ec.edu.ups.restaurant.common.ApiException;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

/** Envío por el proxy Cloud API de Kapso; las respuestas usan los mismos payloads de Meta. */
public class KapsoWhatsAppMessageSender implements WhatsAppMessageSender {
  private final KapsoProperties properties;
  private final WebClient client;

  public KapsoWhatsAppMessageSender(KapsoProperties properties, WebClient.Builder builder) {
    this.properties = properties;
    this.client = builder.baseUrl(properties.baseUrl()).build();
  }

  @Override public Mono<SentMessage> sendText(String phoneNumberId, String recipient, String body) {
    return send(phoneNumberId, Map.of("messaging_product", "whatsapp", "recipient_type", "individual", "to", recipient,
      "type", "text", "text", Map.of("preview_url", false, "body", body)));
  }

  @Override public Mono<SentMessage> sendConfirmation(String phoneNumberId, String recipient, String body, String actionId) {
    return send(phoneNumberId, Map.of("messaging_product", "whatsapp", "recipient_type", "individual", "to", recipient,
      "type", "interactive", "interactive", Map.of("type", "button", "body", Map.of("text", body),
        "action", Map.of("buttons", List.of(Map.of("type", "reply",
          "reply", Map.of("id", actionId, "title", "Confirmar pedido")))))));
  }

  private Mono<SentMessage> send(String phoneNumberId, Map<String, Object> payload) {
    if (!properties.matchesPhone(phoneNumberId) || properties.apiKey().isBlank())
      return Mono.error(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "KAPSO_NOT_CONFIGURED", "Kapso no está configurado"));
    return client.post().uri("/{version}/{phone}/messages", properties.apiVersion(), phoneNumberId)
      .header("X-API-Key", properties.apiKey()).bodyValue(payload)
      .exchangeToMono(response -> response.statusCode().is2xxSuccessful()
        ? response.bodyToMono(JsonNode.class)
        : response.releaseBody().then(Mono.error(new ApiException(HttpStatus.BAD_GATEWAY,
            "WHATSAPP_SEND_FAILED", "Kapso rechazó el envío del mensaje"))))
      .map(json -> json.path("messages").path(0).path("id").asText())
      .filter(id -> !id.isBlank())
      .switchIfEmpty(Mono.error(new ApiException(HttpStatus.BAD_GATEWAY,
        "WHATSAPP_RESPONSE_INVALID", "Kapso no devolvió el identificador del mensaje")))
      .map(SentMessage::new);
  }
}
