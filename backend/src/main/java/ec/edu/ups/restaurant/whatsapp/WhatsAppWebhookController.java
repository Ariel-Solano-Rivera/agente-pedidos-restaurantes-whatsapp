package ec.edu.ups.restaurant.whatsapp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ec.edu.ups.restaurant.common.ApiException;
import ec.edu.ups.restaurant.whatsapp.WhatsAppWebhookService.IncomingMessage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

@RestController
public class WhatsAppWebhookController {
  private final WhatsAppSignatureVerifier verifier;
  private final WhatsAppWebhookService service;
  private final ObjectMapper json;

  public WhatsAppWebhookController(WhatsAppSignatureVerifier verifier, WhatsAppWebhookService service, ObjectMapper json) {
    this.verifier = verifier;
    this.service = service;
    this.json = json;
  }

  @GetMapping(value = "/webhooks/whatsapp", produces = MediaType.TEXT_PLAIN_VALUE)
  public ResponseEntity<String> verify(@RequestParam(name = "hub.mode", required = false) String mode,
                                       @RequestParam(name = "hub.verify_token", required = false) String token,
                                       @RequestParam(name = "hub.challenge", required = false) String challenge) {
    if (!verifier.verifyToken(mode, token) || challenge == null) return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Forbidden");
    return ResponseEntity.ok(challenge);
  }

  @PostMapping(value = "/webhooks/whatsapp", consumes = MediaType.APPLICATION_JSON_VALUE)
  public Mono<ResponseEntity<Void>> receive(@RequestHeader(name = "X-Hub-Signature-256", required = false) String signature,
                                            @RequestBody byte[] body) {
    if (!verifier.verifySignature(body, signature)) {
      return Mono.error(new ApiException(HttpStatus.UNAUTHORIZED, "WHATSAPP_SIGNATURE_INVALID", "Firma de webhook inválida"));
    }
    List<IncomingMessage> messages;
    try {
      messages = messages(json.readTree(body));
    } catch (Exception error) {
      return Mono.error(new ApiException(HttpStatus.BAD_REQUEST, "WHATSAPP_PAYLOAD_INVALID", "Payload de webhook inválido"));
    }
    return service.acceptAll(messages).thenReturn(ResponseEntity.ok().build());
  }

  static List<IncomingMessage> messages(JsonNode root) {
    if (!"whatsapp_business_account".equals(root.path("object").asText())) return List.of();
    List<IncomingMessage> result = new ArrayList<>();
    for (JsonNode entry : root.path("entry")) {
      String businessAccountId = entry.path("id").asText("");
      for (JsonNode change : entry.path("changes")) {
        if (!"messages".equals(change.path("field").asText())) continue;
        JsonNode value = change.path("value");
        String phoneNumberId = value.path("metadata").path("phone_number_id").asText("");
        Map<String, String> names = new HashMap<>();
        for (JsonNode contact : value.path("contacts")) names.put(contact.path("wa_id").asText(""), contact.path("profile").path("name").asText(""));
        for (JsonNode message : value.path("messages")) {
          String from = message.path("from").asText("");
          String id = message.path("id").asText("");
          String type = message.path("type").asText("unknown");
          if (from.isBlank() || id.isBlank() || phoneNumberId.isBlank()) continue;
          String text = "text".equals(type) ? message.path("text").path("body").asText("") : "";
          String buttonActionId = "interactive".equals(type) && "button_reply".equals(message.path("interactive").path("type").asText())
            ? message.path("interactive").path("button_reply").path("id").asText("") : "";
          JsonNode media = message.path(type);
          result.add(new IncomingMessage(businessAccountId, phoneNumberId, from, names.getOrDefault(from, ""), id, type, text,
              media.path("id").asText(""), media.path("mime_type").asText(""), media.path("filename").asText("comprobante"), media.path("caption").asText(""), buttonActionId));
        }
      }
    }
    return result;
  }
}
