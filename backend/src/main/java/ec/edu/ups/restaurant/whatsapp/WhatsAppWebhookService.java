package ec.edu.ups.restaurant.whatsapp;

import ec.edu.ups.restaurant.agente.ConversationResponseService;
import ec.edu.ups.restaurant.agente.ConversationAgentLoop;
import ec.edu.ups.restaurant.agente.OrderConfirmationButtonService;
import ec.edu.ups.restaurant.common.ApiException;
import ec.edu.ups.restaurant.operacion.BotModeService;
import ec.edu.ups.restaurant.pagos.PaymentWorkflowService;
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
  private final KapsoProperties kapso;
  private final ConversationResponseService responses;
  private final ConversationAgentLoop agent;
  private final WhatsAppMessageSender sender;
  private final BotModeService botMode;
  private final PaymentWorkflowService payments;
  private final MetaWhatsAppMediaClient mediaClient;
  private final KapsoWhatsAppMediaClient kapsoMediaClient;
  private final OrderConfirmationButtonService confirmations;

  public WhatsAppWebhookService(DatabaseClient db, TransactionalOperator tx, WhatsAppProperties properties, KapsoProperties kapso,
                                ConversationResponseService responses, ConversationAgentLoop agent, WhatsAppMessageSender sender,
                                BotModeService botMode, PaymentWorkflowService payments, MetaWhatsAppMediaClient mediaClient,
                                KapsoWhatsAppMediaClient kapsoMediaClient, OrderConfirmationButtonService confirmations) {
    this.db = db;
    this.tx = tx;
    this.properties = properties;
    this.kapso = kapso;
    this.responses = responses;
    this.agent = agent;
    this.sender = sender;
    this.botMode = botMode;
    this.payments = payments;
    this.mediaClient = mediaClient;
    this.kapsoMediaClient = kapsoMediaClient;
    this.confirmations = confirmations;
  }

  public Mono<Void> acceptAll(java.util.List<IncomingMessage> messages) {
    return Flux.fromIterable(messages).concatMap(this::accept).then();
  }

  private Mono<Void> accept(IncomingMessage incoming) {
    return resolveChannel(incoming.phoneNumberId(), incoming.businessAccountId())
      .flatMap(channel -> claim(channel, incoming))
      .flatMap(receipt -> receipt.duplicate() ? Mono.<Void>empty()
        // Mensajes seguidos de la misma conversación se procesan en orden; el control humano se vuelve a leer en el turno.
        : agent.exclusive(receipt.conversationId(), () -> {
        if (("image".equals(incoming.type()) || "document".equals(incoming.type())) && !incoming.mediaId().isBlank()) {
          return (kapso.matchesPhone(receipt.phoneNumberId())
              ? kapsoMediaClient.download(incoming.mediaId(), receipt.phoneNumberId())
              : mediaClient.download(incoming.mediaId(), receipt.phoneNumberId()))
            .flatMap(media -> {
              String mime = media.mimeType() == null || media.mimeType().isBlank() ? incoming.mediaMime() : media.mimeType();
              PaymentWorkflowService.validateFile(mime, media.content());
              return db.sql("INSERT INTO conversation_media(message_id,restaurante_id,conversation_id,mime_type,content) "
                  + "VALUES(:m,:r,:c,:mime,:content) ON CONFLICT(message_id) DO NOTHING")
                .bind("m", receipt.messageId()).bind("r", receipt.restaurantId()).bind("c", receipt.conversationId())
                .bind("mime", mime).bind("content", media.content()).fetch().rowsUpdated()
                .then(payments.receipt(receipt.restaurantId(), receipt.conversationId(), orderCode(incoming.caption()),
                  receipt.messageId(), incoming.fileName(), mime, media.content()));
            })
            .flatMap(payment -> Mono.zip(controlMode(receipt), botMode.enabled(receipt.restaurantId())).flatMap(mode ->
              "HUMAN".equals(mode.getT1()) || !mode.getT2() ? mark(receipt.messageId(), "SKIPPED", null)
                : dispatch(receipt, "Recibí tu comprobante del pedido " + payment.orderCode() + ". Nuestro equipo verificará la transferencia.", "RESPONDED")))
            .onErrorResume(ApiException.class, error -> handoff(receipt,
                "WHATSAPP_MEDIA_UNAVAILABLE".equals(error.code()) ? "Imagen no descargada" : "Comprobante sin asociar", error.code())
              .then(dispatch(receipt, "WHATSAPP_MEDIA_UNAVAILABLE".equals(error.code())
                ? "No pude recibir la imagen. Por favor, vuelve a enviarla; si continúa el problema, una persona del restaurante te ayudará."
                : "Recibí el archivo, pero no pude asociarlo a un pedido. Una persona del restaurante te ayudará.", "HANDOFF")));
        }
        return Mono.zip(controlMode(receipt), botMode.enabled(receipt.restaurantId())).flatMap(state -> {
        if ("text".equals(incoming.type()) && restartRequested(incoming.text()) && state.getT2()) {
          if ("HUMAN".equals(state.getT1())) {
            return db.sql("SELECT count(*) n FROM human_handoff WHERE restaurante_id=:r AND conversation_id=:c AND status='IN_PROGRESS'")
              .bind("r", receipt.restaurantId()).bind("c", receipt.conversationId())
              .map((row, meta) -> row.get("n", Long.class) > 0).one()
              .flatMap(taken -> taken ? mark(receipt.messageId(), "SKIPPED", null)
                : restartConversation(receipt).then(dispatch(receipt,
                  "Hola, soy Dinia, tu mesera virtual. Empezamos de nuevo. ¿Qué te gustaría consultar del menú?", "RESPONDED")));
          }
          return restartConversation(receipt).then(dispatch(receipt,
            "Hola, soy Dinia, tu mesera virtual. Empezamos de nuevo. ¿Qué te gustaría consultar del menú?", "RESPONDED"));
        }
        if ("HUMAN".equals(state.getT1())) return mark(receipt.messageId(), "SKIPPED", null);
        if (!state.getT2()) return handoff(receipt, BotModeService.MANUAL_REASON, "Dinia está desactivada; el equipo atiende los mensajes.")
          .then(mark(receipt.messageId(), "SKIPPED", null));
        if ("interactive".equals(incoming.type()) && OrderConfirmationButtonService.isConfirmationAction(incoming.buttonActionId())) {
          return confirmations.confirm(receipt.restaurantId(), receipt.conversationId(), receipt.messageId(),
              OrderConfirmationButtonService.summaryId(incoming.buttonActionId()))
            .flatMap(response -> dispatch(receipt, response, "RESPONDED"));
        }
        if (!"text".equals(incoming.type())) {
          return handoff(receipt, "Mensaje no textual", "El cliente envió contenido de tipo " + incoming.type() + ".")
            .then(dispatch(receipt, "Por ahora solo puedo leer mensajes de texto. Te comunicaré con una persona del restaurante.", "HANDOFF"));
        }
        return agent.respond(receipt.restaurantId(), receipt.conversationId(), receipt.messageId(), receipt.customerName(), incoming.text())
          .onErrorResume(error -> mark(receipt.messageId(), "FAILED_RETRYABLE", errorCode(error)).then(Mono.error(error)))
          .flatMap(reply -> dispatch(receipt, reply.body(), reply.status(), reply));
      });
      }));
  }

  private static boolean restartRequested(String text) {
    if (text == null) return false;
    String normalized = java.text.Normalizer.normalize(text.trim().toLowerCase(java.util.Locale.ROOT), java.text.Normalizer.Form.NFD)
      .replaceAll("\\p{M}", "").replaceAll("[.!?]+$", "").trim();
    return normalized.equals("reiniciar conversacion") || normalized.equals("empezar de cero");
  }

  private Mono<Void> restartConversation(Receipt receipt) {
    UUID r = receipt.restaurantId();
    UUID c = receipt.conversationId();
    return tx.transactional(db.sql("UPDATE conversation SET control_mode='AGENT',agent_reset_at=now() WHERE id=:c AND restaurante_id=:r")
      .bind("c", c).bind("r", r).fetch().rowsUpdated()
      .then(db.sql("UPDATE human_handoff SET status='RESOLVED' WHERE restaurante_id=:r AND conversation_id=:c AND status='OPEN'")
        .bind("r", r).bind("c", c).fetch().rowsUpdated())
      .then(db.sql("DELETE FROM conversation_cart_item WHERE restaurante_id=:r AND cart_id IN "
          + "(SELECT id FROM conversation_cart WHERE restaurante_id=:r AND conversation_id=:c)")
        .bind("r", r).bind("c", c).fetch().rowsUpdated())
      .then(db.sql("UPDATE conversation_cart SET status='ACTIVE',checkout_step='ITEMS',fulfillment_mode=NULL,customer_name=NULL,"
          + "customer_phone=NULL,pickup_time=NULL,delivery_zone_id=NULL,delivery_address=NULL,delivery_reference=NULL,"
          + "delivery_fee_snapshot=NULL,submitted_order_id=NULL,summary_fingerprint=NULL,summary_message_id=NULL,updated_at=now() "
          + "WHERE restaurante_id=:r AND conversation_id=:c")
        .bind("r", r).bind("c", c).fetch().rowsUpdated()).then());
  }

  private Mono<String> controlMode(Receipt receipt) {
    return db.sql("SELECT control_mode FROM conversation WHERE id=:c AND restaurante_id=:r").bind("c", receipt.conversationId()).bind("r", receipt.restaurantId())
      .map((row, metadata) -> row.get("control_mode", String.class)).one().defaultIfEmpty(receipt.controlMode());
  }

  private Mono<Channel> resolveChannel(String phoneNumberId, String businessAccountId) {
    // El sandbox pertenece al restaurante configurado, aunque exista una asociación de otro proveedor en la tabla.
    if (kapso.matchesPhone(phoneNumberId)) return configuredChannel(phoneNumberId, businessAccountId)
      .switchIfEmpty(Mono.error(new ApiException(HttpStatus.NOT_FOUND, "WHATSAPP_CHANNEL_NOT_FOUND", "El número receptor no está asociado a un restaurante")));
    return db.sql("SELECT restaurante_id,phone_number_id,business_account_id FROM whatsapp_channel WHERE phone_number_id=:p AND active=true "
        + "AND (business_account_id IS NULL OR business_account_id=:b)")
      .bind("p", phoneNumberId).bind("b", businessAccountId == null ? "" : businessAccountId)
      .map((row, metadata) -> new Channel(row.get("restaurante_id", UUID.class), row.get("phone_number_id", String.class), row.get("business_account_id", String.class)))
      .one().switchIfEmpty(Mono.defer(() -> configuredChannel(phoneNumberId, businessAccountId)))
      .switchIfEmpty(Mono.error(new ApiException(HttpStatus.NOT_FOUND, "WHATSAPP_CHANNEL_NOT_FOUND", "El número receptor no está asociado a un restaurante")));
  }

  private Mono<Channel> configuredChannel(String phoneNumberId, String businessAccountId) {
    if (kapso.matchesPhone(phoneNumberId)) {
      if (kapso.restaurantId().isBlank()) return Mono.empty();
      try {
        return Mono.just(new Channel(UUID.fromString(kapso.restaurantId()), phoneNumberId, businessAccountId));
      } catch (IllegalArgumentException error) {
        return Mono.error(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "KAPSO_RESTAURANT_INVALID", "KAPSO_RESTAURANT_ID no es un UUID válido"));
      }
    }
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
        .flatMap(conversation -> db.sql("UPDATE conversation SET whatsapp_phone_number_id=:phone WHERE id=:id AND restaurante_id=:r")
          .bind("phone", channel.phoneNumberId()).bind("id", conversation.id()).bind("r", channel.restaurantId())
          .fetch().rowsUpdated().then(insertOrRecover(channel, incoming, customerName, body, conversation)))));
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
    return botMode.enabled(receipt.restaurantId()).flatMap(enabled -> enabled
      ? sendAgentReply(receipt, safeResponse, finalStatus, reply, replyId)
      : handoff(receipt, BotModeService.MANUAL_REASON, "Dinia está desactivada; el equipo atiende los mensajes.")
        .then(mark(receipt.messageId(), "SKIPPED", null)));
  }

  private Mono<Void> sendAgentReply(Receipt receipt, String safeResponse, String finalStatus, ConversationAgentLoop.Reply reply, UUID replyId) {
    return mark(receipt.messageId(), "REVIEW_REQUIRED", null)
      .then(reply == null ? Mono.just(false) : agent.offersConfirmation(receipt.restaurantId(), receipt.conversationId(), reply))
      .flatMap(offer -> {
        String prompted = OrderConfirmationButtonService.withButtonHint(safeResponse);
        boolean button = offer && prompted.length() <= 1024;
        String body = button ? prompted : safeResponse;
        return (button
          ? sender.sendConfirmation(receipt.phoneNumberId(), receipt.recipient(), body, OrderConfirmationButtonService.actionId(replyId))
          : sender.sendText(receipt.phoneNumberId(), receipt.recipient(), body))
          .flatMap(sent -> tx.transactional(
        db.sql("INSERT INTO conversation_message(id,restaurante_id,conversation_id,author_type,body,external_message_id,correlation_id) "
            + "VALUES(:id,:r,:c,'AGENT',:body,:external,:corr) ON CONFLICT(restaurante_id,external_message_id) DO NOTHING")
          .bind("id", replyId).bind("r", receipt.restaurantId()).bind("c", receipt.conversationId()).bind("body", body)
          .bind("external", sent.externalMessageId()).bind("corr", UUID.randomUUID()).fetch().rowsUpdated()
          .flatMap(rows -> rows == 1 && reply != null
            ? agent.recordReply(receipt.restaurantId(), receipt.conversationId(), receipt.messageId(), replyId, reply) : Mono.<Void>empty())
          .then(mark(receipt.messageId(), finalStatus, null))));
      })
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
    String body = "text".equals(incoming.type()) ? incoming.text()
      : OrderConfirmationButtonService.isConfirmationAction(incoming.buttonActionId()) ? "Confirmar pedido"
      : "[Mensaje de WhatsApp tipo " + incoming.type() + "]";
    if (body == null || body.isBlank()) body = "[Mensaje de WhatsApp vacío]";
    body = body.trim();
    return body.length() > 2000 ? body.substring(0, 2000) : body;
  }

  private static String errorCode(Throwable error) {
    return error instanceof ApiException api ? api.code() : error.getClass().getSimpleName();
  }

  private static String orderCode(String caption) {
    if (caption == null) return null;
    var match = java.util.regex.Pattern.compile("(?i)PED-[0-9A-F]{8}").matcher(caption);
    return match.find() ? match.group().toUpperCase() : null;
  }

  public record IncomingMessage(String businessAccountId, String phoneNumberId, String from, String profileName,
                                String externalMessageId, String type, String text, String mediaId, String mediaMime,
                                String fileName, String caption, String buttonActionId) {
    public IncomingMessage(String businessAccountId, String phoneNumberId, String from, String profileName,
                           String externalMessageId, String type, String text, String mediaId, String mediaMime,
                           String fileName, String caption) {
      this(businessAccountId, phoneNumberId, from, profileName, externalMessageId, type, text, mediaId, mediaMime, fileName, caption, "");
    }
    public IncomingMessage(String businessAccountId, String phoneNumberId, String from, String profileName,
                           String externalMessageId, String type, String text) {
      this(businessAccountId, phoneNumberId, from, profileName, externalMessageId, type, text, "", "", "", "", "");
    }
  }
  private record Channel(UUID restaurantId, String phoneNumberId, String businessAccountId) {}
  private record Conversation(UUID id, String controlMode) {}
  private record Receipt(UUID restaurantId, String phoneNumberId, UUID conversationId, UUID messageId, String customerName,
                         String controlMode, boolean duplicate, String recipient) {}
}
