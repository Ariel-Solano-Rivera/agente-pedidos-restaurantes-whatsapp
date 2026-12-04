package ec.edu.ups.restaurant.whatsapp;

import reactor.core.publisher.Mono;

public interface WhatsAppMessageSender {
  Mono<SentMessage> sendText(String phoneNumberId, String recipient, String body);

  record SentMessage(String externalMessageId) {}
}
