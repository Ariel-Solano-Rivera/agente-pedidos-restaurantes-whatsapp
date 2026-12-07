package ec.edu.ups.restaurant.whatsapp;

import ec.edu.ups.restaurant.agente.ConversationResponseService;
import ec.edu.ups.restaurant.agente.ConversationAgentLoop;
import ec.edu.ups.restaurant.common.ApiException;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Service
public class WhatsAppWebhookService {
  private final DatabaseClient db;
  private final TransactionalOperator tx;
  private final WhatsAppProperties properties;
  private final ConversationResponseService responses;
  private final ConversationAgentLoop agent;
  private final WhatsAppMessageSender sender;

  public WhatsAppWebhookService(DatabaseClient db, TransactionalOperator tx, WhatsAppProperties properties,
                                ConversationResponseService responses, ConversationAgentLoop agent, WhatsAppMessageSender sender) {
    this.db = db;
    this.tx = tx;
    this.properties = properties;
    this.responses = responses;
    this.agent = agent;
    this.sender = sender;
  }

  public Mono<Void> acceptAll(java.util.List<IncomingMessage> messages) {
    return Flux.fromIterable(messages).concatMap(this::accept).then();
  }

  private Mono<Void> accept(IncomingMessage incoming) {
    return resolveChannel(incoming.phoneNumberId(), incoming.businessAccountId())
      .flatMap(channel -> claim(channel, incoming))
      .flatMap(receipt -> receipt.duplicate() ? Mono.<Void>empty()
        // Mensajes seguidos de la misma conversación se procesan en orden; el control humano se vuelve a leer en el turno.
        : agent.exclusive(receipt.conversationId(), () -> controlMode(receipt).flatMap(mode -> {
        if ("HUMAN".equals(mode)) return mark(receipt.messageId(), "SKIPPED", null);
        if (!"text".equals(incoming.type())) {
          return handoff(receipt, "Mensaje no textual", "El cliente envió contenido de tipo " + incoming.type() + ".")
            .then(dispatch(receipt, "Por ahora solo puedo leer mensajes de texto. Te comunicaré con una persona del restaurante.", "HANDOFF"));
        }
        return agent.respond(receipt.restaurantId(), receipt.conversationId(), receipt.messageId(), receipt.customerName(), incoming.text())
          .onErrorResume(error -> mark(receipt.messageId(), "FAILED_RETRYABLE", errorCode(error)).then(Mono.error(error)))
          .flatMap(reply -> dispatch(receipt, reply.body(), reply.status(), reply));
      })));
  }

  private Mono<String> controlMode(Receipt receipt) {
    return db.sql("SELECT control_mode FROM conversation WHERE id=:c AND restaurante_id=:r").bind("c", receipt.conversationId()).bind("r", receipt.restaurantId())
      .map((row, metadata) -> row.get("control_mode", String.class)).one().defaultIfEmpty(receipt.controlMode());
  }

  private Mono<Channel> resolveChannel(String phoneNumberId, String businessAccountId) {
    return db.sql("SELECT restaurante_id,phone_number_id,business_account_id FROM whatsapp_channel WHERE phone_number_id=:p AND active=true "
        + "AND (business_account_id IS NULL OR business_account_id=:b)")
      .bind("p", phoneNumberId).bind("b", businessAccountId == null ? "" : businessAccountId)
      .map((row, metadata) -> new Channel(row.get("restaurante_id", UUID.class), row.get("phone_number_id", String.class), row.get("business_account_id", String.class)))
      .one().switchIfEmpty(Mono.defer(() -> configuredChannel(phoneNumberId, businessAccountId)))
      .switchIfEmpty(Mono.error(new ApiException(HttpStatus.NOT_FOUND, "WHATSAPP_CHANNEL_NOT_FOUND", "El número receptor no está asociado a un restaurante")));
  }

  private Mono<Channel> configuredChannel(String phoneNumberId, String businessAccountId) {
    if (properties.phoneNumberId().isBlank() || !properties.phoneNumberId().equals(phoneNumberId) || properties.restaurantId().isBlank()) return Mono.empty();
    if (!properties.businessAccountId().isBlank() && !properties.businessAccountId().equals(businessAccountId)) return Mono.empty();
    try {
      return Mono.just(new Channel(UUID.fromString(properties.restaurantId()), phoneNumberId, businessAccountId));
    } catch (IllegalArgumentException error) {
      return Mono.error(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "WHATSAPP_RESTAURANT_INVALID", "WHATSAPP_RESTAURANT_ID no es un UUID válido"));
    }
  }

  private Mono<Receipt> claim(Channel channel, IncomingMessage incoming) {
    String customerName = incoming.profileName() == null || incoming.profileName().isBlank() ? "Cliente WhatsApp" : incoming.profileName().trim();
    String phone = normalizePhone(incoming.from());
    String body = messageBody(incoming);
    return tx.transactional(
      db.sql("INSERT INTO customer(id,restaurante_id,name,phone) VALUES(:id,:r,:n,:p) "
          + "ON CONFLICT(restaurante_id,phone) DO UPDATE SET name=EXCLUDED.name RETURNING id")
        .bind("id", UUID.randomUUID()).bind("r", channel.restaurantId()).bind("n", customerName).bind("p", phone)
        .map((row, metadata) -> row.get("id", UUID.class)).one()
        .flatMap(customerId -> db.sql("INSERT INTO conversation(id,restaurante_id,customer_name,control_mode,correlation_id,customer_id,external_channel,external_thread_id) "
              + "VALUES(:id,:r,:n,'AGENT',:corr,:cu,'WHATSAPP',:thread) ON CONFLICT DO NOTHING")
            .bind("id", UUID.randomUUID()).bind("r", channel.restaurantId()).bind("n", customerName).bind("corr", UUID.randomUUID())
            .bind("cu", customerId).bind("thread", incoming.from()).fetch().rowsUpdated()
          .then(db.sql("SELECT id,control_mode FROM conversation WHERE restaurante_id=:r AND external_channel='WHATSAPP' AND external_thread_id=:thread")
            .bind("r", channel.restaurantId()).bind("thread", incoming.from())
            .map((row, metadata) -> new Conversation(row.get("id", UUID.class), row.get("control_mode", String.class))).one())
          .flatMap(conversation -> insertOrRecover(channel, incoming, customerName, body, conversation))));
  }

  private Mono<Receipt> insertOrRecover(Channel channel, IncomingMessage incoming, String customerName, String body, Conversation conversation) {
    UUID messageId = UUID.randomUUID();
    return db.sql("INSERT INTO conversation_message(id,restaurante_id,conversation_id,author_type,body,external_message_id,correlation_id,agent_status) "
        + "VALUES(:id,:r,:c,'CUSTOMER',:body,:external,:corr,'PROCESSING') ON CONFLICT(restaurante_id,external_message_id) DO NOTHING RETURNING id")
      .bind("id", messageId).bind("r", channel.restaurantId()).bind("c", conversation.id()).bind("body", body)
      .bind("external", incoming.externalMessageId()).bind("corr", UUID.randomUUID())
      .map((row, metadata) -> row.get("id", UUID.class)).one()
      .map(id -> new Receipt(channel.restaurantId(), channel.phoneNumberId(), conversation.id(), id, customerName, conversation.controlMode(), false, incoming.from()))
      .switchIfEmpty(Mono.defer(() -> db.sql("UPDATE conversation_message SET agent_status='PROCESSING',agent_error=NULL WHERE restaurante_id=:r AND external_message_id=:external "
          + "AND agent_status='FAILED_RETRYABLE' RETURNING id,conversation_id")
        .bind("r", channel.restaurantId()).bind("external", incoming.externalMessageId())
        .map((row, metadata) -> new Receipt(channel.restaurantId(), channel.phoneNumberId(), row.get("conversation_id", UUID.class), row.get("id", UUID.class),
          customerName, conversation.controlMode(), false, incoming.from())).one()
        .switchIfEmpty(Mono.just(new Receipt(channel.restaurantId(), channel.phoneNumberId(), conversation.id(), messageId, customerName,
          conversation.controlMode(), true, incoming.from())))));
  }

  private Mono<Void> handoff(Receipt receipt, String reason, String context) {
    return responses.handoff(receipt.restaurantId(), receipt.conversationId(), reason, context);
  }

  private Mono<Void> dispatch(Receipt receipt, String response, String finalStatus) {
    return dispatch(receipt, response, finalStatus, null);
  }

  /** La traza del agente se enlaza a la respuesta guardada; WhatsApp nunca la muestra al cliente. */
  private Mono<Void> dispatch(Receipt receipt, String response, String finalStatus, ConversationAgentLoop.Reply reply) {
    String safeResponse = response.length() > 2000 ? response.substring(0, 2000) : response;
    UUID replyId = UUID.randomUUID();
    return mark(receipt.messageId(), "REVIEW_REQUIRED", null)
      .then(sender.sendText(receipt.phoneNumberId(), receipt.recipient(), safeResponse))
      .flatMap(sent -> tx.transactional(
        db.sql("INSERT INTO conversation_message(id,restaurante_id,conversation_id,author_type,body,external_message_id,correlation_id) "
            + "VALUES(:id,:r,:c,'AGENT',:body,:external,:corr) ON CONFLICT(restaurante_id,external_message_id) DO NOTHING")
          .bind("id", replyId).bind("r", receipt.restaurantId()).bind("c", receipt.conversationId()).bind("body", safeResponse)
          .bind("external", sent.externalMessageId()).bind("corr", UUID.randomUUID()).fetch().rowsUpdated()
          .flatMap(rows -> rows == 1 && reply != null
            ? agent.recordReply(receipt.restaurantId(), receipt.conversationId(), receipt.messageId(), replyId, reply) : Mono.<Void>empty())
          .then(mark(receipt.messageId(), finalStatus, null))))
      .onErrorResume(error -> mark(receipt.messageId(), "REVIEW_REQUIRED", errorCode(error)).then(Mono.error(error)));
  }

  private Mono<Void> mark(UUID messageId, String status, String error) {
    DatabaseClient.GenericExecuteSpec query = db.sql("UPDATE conversation_message SET agent_status=:s,agent_error=:e WHERE id=:id")
      .bind("s", status).bind("id", messageId);
    query = error == null ? query.bindNull("e", String.class) : query.bind("e", error);
    return query.fetch().rowsUpdated().then();
  }

  private static String normalizePhone(String value) {
    String digits = value == null ? "" : value.replaceAll("\\D", "");
    return digits.isBlank() ? "WhatsApp-desconocido" : "+" + digits;
  }

  private static String messageBody(IncomingMessage incoming) {
    String body = "text".equals(incoming.type()) ? incoming.text() : "[Mensaje de WhatsApp tipo " + incoming.type() + "]";
    if (body == null || body.isBlank()) body = "[Mensaje de WhatsApp vacío]";
    body = body.trim();
    return body.length() > 2000 ? body.substring(0, 2000) : body;
  }

  private static String errorCode(Throwable error) {
    return error instanceof ApiException api ? api.code() : error.getClass().getSimpleName();
  }

  public record IncomingMessage(String businessAccountId, String phoneNumberId, String from, String profileName,
                                String externalMessageId, String type, String text) {}
  private record Channel(UUID restaurantId, String phoneNumberId, String businessAccountId) {}
  private record Conversation(UUID id, String controlMode) {}
  private record Receipt(UUID restaurantId, String phoneNumberId, UUID conversationId, UUID messageId, String customerName,
                         String controlMode, boolean duplicate, String recipient) {}
}
