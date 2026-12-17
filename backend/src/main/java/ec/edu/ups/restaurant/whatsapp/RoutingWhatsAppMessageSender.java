package ec.edu.ups.restaurant.whatsapp;

import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

/** El número receptor determina qué proveedor envía la respuesta. */
@Component
public class RoutingWhatsAppMessageSender implements WhatsAppMessageSender {
  private final KapsoProperties kapso;
  private final WhatsAppMessageSender metaSender;
  private final WhatsAppMessageSender kapsoSender;

  public RoutingWhatsAppMessageSender(WhatsAppProperties meta, KapsoProperties kapso, WebClient.Builder builder) {
    this.kapso = kapso;
    this.metaSender = new MetaWhatsAppMessageSender(meta, builder.clone());
    this.kapsoSender = new KapsoWhatsAppMessageSender(kapso, builder.clone());
  }

  @Override public Mono<SentMessage> sendText(String phoneNumberId, String recipient, String body) {
    return route(phoneNumberId).sendText(phoneNumberId, recipient, body);
  }

  @Override public Mono<SentMessage> sendConfirmation(String phoneNumberId, String recipient, String body, String actionId) {
    return route(phoneNumberId).sendConfirmation(phoneNumberId, recipient, body, actionId);
  }

  private WhatsAppMessageSender route(String phoneNumberId) {
    return kapso.matchesPhone(phoneNumberId) ? kapsoSender : metaSender;
  }
}
