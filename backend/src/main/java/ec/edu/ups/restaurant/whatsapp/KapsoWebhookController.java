package ec.edu.ups.restaurant.whatsapp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ec.edu.ups.restaurant.common.ApiException;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/** Recibe webhooks firmados del número sandbox en formato Kapso v2 o raw Meta. */
@RestController
public class KapsoWebhookController {
  private final KapsoWebhookSignatureVerifier verifier;
  private final KapsoProperties properties;
  private final WhatsAppWebhookService service;
  private final ObjectMapper json;

  public KapsoWebhookController(KapsoWebhookSignatureVerifier verifier, KapsoProperties properties,
                                WhatsAppWebhookService service, ObjectMapper json) {
    this.verifier = verifier;
    this.properties = properties;
    this.service = service;
    this.json = json;
  }

  @PostMapping(value = "/webhooks/kapso", consumes = MediaType.APPLICATION_JSON_VALUE)
  public Mono<ResponseEntity<Void>> receive(@RequestHeader(name = "X-Webhook-Signature", required = false) String signature,
                                             @RequestHeader(name = "X-Webhook-Event", required = false) String event,
                                             @RequestBody byte[] body) {
    if (!verifier.verify(body, signature))
      return Mono.error(new ApiException(HttpStatus.UNAUTHORIZED, "KAPSO_SIGNATURE_INVALID", "Firma de webhook inválida"));
    List<WhatsAppWebhookService.IncomingMessage> messages;
    try {
      JsonNode payload = json.readTree(body);
      messages = event == null ? WhatsAppWebhookController.messages(payload)
        : "whatsapp.message.received".equals(event) ? kapsoMessages(payload) : List.of();
    } catch (Exception error) {
      return Mono.error(new ApiException(HttpStatus.BAD_REQUEST, "WHATSAPP_PAYLOAD_INVALID", "Payload de webhook inválido"));
    }
    if (messages.stream().anyMatch(message -> !properties.matchesPhone(message.phoneNumberId())))
      return Mono.error(new ApiException(HttpStatus.BAD_REQUEST, "KAPSO_PHONE_MISMATCH", "Número receptor no corresponde al sandbox"));
    return service.acceptAll(messages).thenReturn(ResponseEntity.ok().build());
  }

  private static List<WhatsAppWebhookService.IncomingMessage> kapsoMessages(JsonNode payload) {
    List<WhatsAppWebhookService.IncomingMessage> result = new ArrayList<>();
    if (payload.path("batch").asBoolean(false)) {
      if (!payload.path("data").isArray()) throw new IllegalArgumentException("Invalid Kapso batch");
      for (JsonNode item : payload.path("data")) addKapsoMessage(item, result);
    } else addKapsoMessage(payload, result);
    return result;
  }

  private static void addKapsoMessage(JsonNode payload, List<WhatsAppWebhookService.IncomingMessage> result) {
    JsonNode message = payload.path("message");
    JsonNode conversation = payload.path("conversation");
    String phoneNumberId = payload.path("phone_number_id").asText("");
    String from = message.path("from").asText("");
    if (from.isBlank()) from = conversation.path("phone_number").asText("");
    String id = message.path("id").asText("");
    if (phoneNumberId.isBlank() || from.isBlank() || id.isBlank()
        || !"inbound".equals(message.path("kapso").path("direction").asText(""))
        || message.path("kapso").path("passive").asBoolean(false)) return;
    String type = message.path("type").asText("unknown");
    JsonNode media = message.path(type);
    String text = "text".equals(type) ? message.path("text").path("body").asText("") : "";
    String buttonActionId = "interactive".equals(type) && "button_reply".equals(message.path("interactive").path("type").asText())
      ? message.path("interactive").path("button_reply").path("id").asText("") : "";
    String filename = media.path("filename").asText("");
    if (filename.isBlank()) filename = message.path("kapso").path("media_data").path("filename").asText("comprobante");
    String mime = media.path("mime_type").asText("");
    if (mime.isBlank()) mime = message.path("kapso").path("media_data").path("content_type").asText("");
    String caption = media.path("caption").asText("");
    if (caption.isBlank()) caption = message.path("kapso").path("message_type_data").path("caption").asText("");
    result.add(new WhatsAppWebhookService.IncomingMessage("", phoneNumberId, from,
      conversation.path("contact_name").asText(""), id, type, text, media.path("id").asText(""), mime, filename, caption,
      buttonActionId));
  }
}
