package ec.edu.ups.restaurant.whatsapp;

import com.fasterxml.jackson.databind.JsonNode;
import ec.edu.ups.restaurant.common.ApiException;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

public class MetaWhatsAppMessageSender implements WhatsAppMessageSender {
  private final WhatsAppProperties properties;
  private final WebClient client;

  public MetaWhatsAppMessageSender(WhatsAppProperties properties, WebClient.Builder builder) {
    this.properties = properties;
    this.client = builder.baseUrl(properties.graphBaseUrl()).build();
  }

  @Override
  public Mono<SentMessage> sendText(String phoneNumberId, String recipient, String body) {
    return send(phoneNumberId, recipient, Map.of(
      "messaging_product", "whatsapp", "recipient_type", "individual", "to", recipient,
      "type", "text", "text", Map.of("preview_url", false, "body", body)));
  }

  @Override
  public Mono<SentMessage> sendConfirmation(String phoneNumberId, String recipient, String body, String actionId) {
    return send(phoneNumberId, recipient, Map.of(
      "messaging_product", "whatsapp", "recipient_type", "individual", "to", recipient,
      "type", "interactive", "interactive", Map.of(
        "type", "button", "body", Map.of("text", body),
        "action", Map.of("buttons", java.util.List.of(Map.of("type", "reply",
          "reply", Map.of("id", actionId, "title", "Confirmar pedido")))))));
  }

  private Mono<SentMessage> send(String phoneNumberId, String recipient, Map<String, Object> payload) {
    if (properties.accessToken().isBlank()) return Mono.error(unavailable("WHATSAPP_ACCESS_TOKEN no está configurado"));
    if (phoneNumberId == null || phoneNumberId.isBlank()) return Mono.error(unavailable("WHATSAPP_PHONE_NUMBER_ID no está configurado"));
    return client.post().uri("/{version}/{phone}/messages", properties.graphApiVersion(), phoneNumberId)
      .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.accessToken())
      .bodyValue(payload)
      .exchangeToMono(response -> {
        if (!response.statusCode().is2xxSuccessful()) {
          return response.releaseBody().then(Mono.error(new ApiException(HttpStatus.BAD_GATEWAY, "WHATSAPP_SEND_FAILED", "Meta rechazó el envío del mensaje")));
        }
        return response.bodyToMono(JsonNode.class);
      })
      .map(json -> json.path("messages").path(0).path("id").asText())
      .filter(id -> !id.isBlank())
      .switchIfEmpty(Mono.error(new ApiException(HttpStatus.BAD_GATEWAY, "WHATSAPP_RESPONSE_INVALID", "Meta no devolvió el identificador del mensaje")))
      .map(SentMessage::new);
  }

  private static ApiException unavailable(String message) {
    return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "WHATSAPP_NOT_CONFIGURED", message);
  }
}
