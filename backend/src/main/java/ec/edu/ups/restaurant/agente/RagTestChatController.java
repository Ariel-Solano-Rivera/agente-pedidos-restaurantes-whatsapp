package ec.edu.ups.restaurant.agente;

import ec.edu.ups.restaurant.common.ApiException;
import ec.edu.ups.restaurant.security.AppPrincipal;
import ec.edu.ups.restaurant.security.Tenant;
import ec.edu.ups.restaurant.pagos.PaymentWorkflowService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.reactive.TransactionalOperator;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

/** Canal privado de ADMIN para evaluar el mismo agente/RAG sin llamar a WhatsApp ni a Meta. */
@RestController
@RequestMapping("/api/v1/admin/rag-test/conversations")
@PreAuthorize("hasRole('ADMIN')")
public class RagTestChatController {
  // `customer.phone` acepta hasta 40 caracteres: "RAG-" + UUID ocupa exactamente 40.
  private static final String TEST_PHONE_PREFIX = "RAG-";

  private final DatabaseClient db;
  private final TransactionalOperator tx;
  private final ConversationCartService carts;
  private final ConversationAgentLoop agent;
  private final PaymentWorkflowService payments;
  private final OrderConfirmationButtonService confirmations;

  public RagTestChatController(DatabaseClient db, TransactionalOperator tx, ConversationCartService carts,
                               ConversationAgentLoop agent, PaymentWorkflowService payments,
                               OrderConfirmationButtonService confirmations) {
    this.db = db;
    this.tx = tx;
    this.carts = carts;
    this.agent = agent;
    this.payments = payments;
    this.confirmations = confirmations;
  }

  public record Input(@NotBlank @Size(max = 2000) String body) {}
  /** Detalle técnico solo para Pruebas RAG: funciones, códigos, duración y tokens, sin argumentos ni datos personales. */
  public record ToolCallView(String name, String code, boolean ok, int durationMs) {}
  public record TraceView(String model, int rounds, List<ToolCallView> calls, int inputTokens, int cachedTokens, int outputTokens, int reasoningTokens) {}
  public record Message(UUID id, String authorType, String body, OffsetDateTime createdAt, TraceView trace) {}
  public record ChatState(UUID id, String controlMode, List<Message> messages, ConversationCartService.Cart cart,
                          List<ConversationCartService.CatalogDish> menu, UUID confirmationMessageId) {}
  public record ConfirmButtonInput(@NotNull UUID summaryMessageId) {}
  private record TestConversation(UUID id, String customerName, String controlMode) {}
  private record Inbound(UUID id, TestConversation conversation) {}

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  public Mono<ChatState> start(@AuthenticationPrincipal AppPrincipal user) {
    return Tenant.restaurantId().flatMap(restaurantId -> {
      UUID customerId = UUID.randomUUID();
      UUID conversationId = UUID.randomUUID();
      String phone = TEST_PHONE_PREFIX + conversationId;
      String customerName = "Cliente de prueba RAG";
      UUID correlationId = UUID.randomUUID();
      return tx.transactional(
        db.sql("INSERT INTO customer(id,restaurante_id,name,phone) VALUES(:id,:r,:name,:phone)")
          .bind("id", customerId).bind("r", restaurantId).bind("name", customerName).bind("phone", phone).fetch().rowsUpdated()
          .then(db.sql("INSERT INTO conversation(id,restaurante_id,customer_name,control_mode,correlation_id,customer_id) VALUES(:id,:r,:name,'AGENT',:corr,:customer)")
            .bind("id", conversationId).bind("r", restaurantId).bind("name", customerName).bind("corr", correlationId).bind("customer", customerId).fetch().rowsUpdated())
          .then(audit(restaurantId, user.id(), "RAG_TEST_STARTED", conversationId, correlationId)))
        .then(carts.create(restaurantId, conversationId))
        .then(state(restaurantId, conversationId));
    });
  }

  @GetMapping("/{id}")
  public Mono<ChatState> get(@PathVariable UUID id) {
    return Tenant.restaurantId().flatMap(restaurantId -> state(restaurantId, id));
  }

  @PostMapping("/{id}/messages")
  public Mono<ChatState> send(@PathVariable UUID id, @Valid @RequestBody Input input, @AuthenticationPrincipal AppPrincipal user) {
    String body = input.body().trim();
    // El turno completo va en orden por conversación; el modo de control se lee dentro del turno.
    return Tenant.restaurantId().flatMap(restaurantId -> agent.exclusive(id, () -> testConversation(restaurantId, id)
      .flatMap(conversation -> insertInbound(restaurantId, conversation, body, user.id())
        .flatMap(inbound -> {
          if ("HUMAN".equals(inbound.conversation().controlMode())) {
            return mark(inbound.id(), "SKIPPED", null).then(state(restaurantId, id));
          }
          return agent.respond(restaurantId, id, inbound.id(), inbound.conversation().customerName(), body)
            .onErrorResume(error -> mark(inbound.id(), "FAILED_RETRYABLE", errorCode(error)).then(Mono.error(error)))
            .flatMap(reply -> agent.offersConfirmation(restaurantId, id, reply)
              .map(offer -> offer && OrderConfirmationButtonService.withButtonHint(reply.body()).length() <= 2000
                ? OrderConfirmationButtonService.withButtonHint(reply.body()) : reply.body())
              .flatMap(bodyToShow -> insertAgent(restaurantId, id, bodyToShow, user.id())
                .flatMap(replyId -> agent.recordReply(restaurantId, id, inbound.id(), replyId, reply))
                .then(mark(inbound.id(), reply.status(), null))
                .then(state(restaurantId, id))));
        }))));
  }

  @PostMapping(value = "/{id}/payment-receipt", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public Mono<ChatState> receipt(@PathVariable UUID id, @RequestPart("file") FilePart file,
                                 @RequestPart(value = "orderCode", required = false) String orderCode,
                                 @AuthenticationPrincipal AppPrincipal user) {
    String mime = file.headers().getContentType() == null ? "" : file.headers().getContentType().toString();
    return DataBufferUtils.join(file.content(), 5 * 1024 * 1024 + 1).flatMap(buffer -> {
      byte[] bytes = new byte[buffer.readableByteCount()];
      try { buffer.read(bytes); } finally { DataBufferUtils.release(buffer); }
      PaymentWorkflowService.validateFile(mime, bytes);
      return Tenant.restaurantId().flatMap(r -> agent.exclusive(id, () -> testConversation(r, id)
        .flatMap(conversation -> insertInbound(r, conversation, "[Comprobante de transferencia]", user.id())
          .flatMap(inbound -> payments.receipt(r, id, orderCode, inbound.id(), file.filename(), mime, bytes)
            .flatMap(payment -> {
              if ("HUMAN".equals(conversation.controlMode())) return mark(inbound.id(), "SKIPPED", null).then(state(r, id));
              String text = "Recibí tu comprobante del pedido " + payment.orderCode() + ". Nuestro equipo verificará la transferencia.";
              return insertAgent(r, id, text, user.id()).then(mark(inbound.id(), "RESPONDED", null)).then(state(r, id));
            }).onErrorResume(error -> mark(inbound.id(), "FAILED_RETRYABLE", errorCode(error)).then(Mono.error(error)))))));
    });
  }

  /** Simula la misma pulsación y validación que WhatsApp; no llama al modelo ni a Meta. */
  @PostMapping("/{id}/confirm-button")
  public Mono<ChatState> confirmButton(@PathVariable UUID id, @Valid @RequestBody ConfirmButtonInput input,
                                       @AuthenticationPrincipal AppPrincipal user) {
    return Tenant.restaurantId().flatMap(r -> agent.exclusive(id, () -> testConversation(r, id)
      .flatMap(conversation -> insertInbound(r, conversation, "Confirmar pedido", user.id())
        .flatMap(inbound -> {
          if ("HUMAN".equals(conversation.controlMode())) return mark(inbound.id(), "SKIPPED", null).then(state(r, id));
          return confirmations.confirm(r, id, inbound.id(), input.summaryMessageId())
            .flatMap(response -> insertAgent(r, id, response, user.id())
              .then(mark(inbound.id(), "RESPONDED", null)).then(state(r, id)));
        }))));
  }

  @PostMapping("/{id}/cart/items")
  public Mono<ChatState> addToCart(@PathVariable UUID id, @RequestBody ConversationCartService.AddItem input) {
    return Tenant.restaurantId().flatMap(restaurantId -> testConversation(restaurantId, id)
      .then(carts.add(restaurantId, id, input)).then(state(restaurantId, id)));
  }

  @DeleteMapping("/{id}/cart/items/{itemId}")
  public Mono<ChatState> removeFromCart(@PathVariable UUID id, @PathVariable UUID itemId) {
    return Tenant.restaurantId().flatMap(restaurantId -> testConversation(restaurantId, id)
      .then(carts.remove(restaurantId, id, itemId)).then(state(restaurantId, id)));
  }

  @PutMapping("/{id}/cart/checkout")
  public Mono<ChatState> checkout(@PathVariable UUID id, @RequestBody ConversationCartService.Checkout input) {
    return Tenant.restaurantId().flatMap(restaurantId -> testConversation(restaurantId, id)
      .then(carts.checkout(restaurantId, id, input)).then(state(restaurantId, id)));
  }

  @PostMapping("/{id}/cart/confirm")
  public Mono<ChatState> confirm(@PathVariable UUID id) {
    return Tenant.restaurantId().flatMap(restaurantId -> testConversation(restaurantId, id)
      .then(carts.confirm(restaurantId, id)).then(state(restaurantId, id)));
  }

  private Mono<TestConversation> testConversation(UUID restaurantId, UUID conversationId) {
    return db.sql("SELECT c.id,c.customer_name,c.control_mode FROM conversation c JOIN customer cu ON cu.id=c.customer_id AND cu.restaurante_id=c.restaurante_id "
        + "WHERE c.id=:id AND c.restaurante_id=:r AND c.external_channel IS NULL AND cu.phone LIKE :phone")
      .bind("id", conversationId).bind("r", restaurantId).bind("phone", TEST_PHONE_PREFIX + "%")
      .map((row, metadata) -> new TestConversation(row.get("id", UUID.class), row.get("customer_name", String.class), row.get("control_mode", String.class))).one()
      .switchIfEmpty(Mono.error(new ApiException(HttpStatus.NOT_FOUND, "RAG_TEST_CONVERSATION_NOT_FOUND", "Conversación de prueba no encontrada")));
  }

  private Mono<Inbound> insertInbound(UUID restaurantId, TestConversation conversation, String body, UUID actorId) {
    UUID messageId = UUID.randomUUID();
    UUID correlationId = UUID.randomUUID();
    return tx.transactional(
      db.sql("INSERT INTO conversation_message(id,restaurante_id,conversation_id,author_type,body,correlation_id,agent_status) VALUES(:id,:r,:c,'CUSTOMER',:body,:corr,'PROCESSING')")
        .bind("id", messageId).bind("r", restaurantId).bind("c", conversation.id()).bind("body", body).bind("corr", correlationId).fetch().rowsUpdated()
        .then(audit(restaurantId, actorId, "RAG_TEST_MESSAGE", conversation.id(), correlationId)))
      .thenReturn(new Inbound(messageId, conversation));
  }

  private Mono<UUID> insertAgent(UUID restaurantId, UUID conversationId, String body, UUID actorId) {
    String safeBody = body.length() > 2000 ? body.substring(0, 2000) : body;
    UUID correlationId = UUID.randomUUID();
    UUID replyId = UUID.randomUUID();
    return tx.transactional(
      db.sql("INSERT INTO conversation_message(id,restaurante_id,conversation_id,author_type,body,correlation_id) VALUES(:id,:r,:c,'AGENT',:body,:corr)")
        .bind("id", replyId).bind("r", restaurantId).bind("c", conversationId).bind("body", safeBody).bind("corr", correlationId).fetch().rowsUpdated()
        .then(audit(restaurantId, actorId, "RAG_TEST_REPLY", conversationId, correlationId)))
      .thenReturn(replyId);
  }

  private Mono<Void> mark(UUID messageId, String status, String error) {
    DatabaseClient.GenericExecuteSpec query = db.sql("UPDATE conversation_message SET agent_status=:status,agent_error=:error WHERE id=:id")
      .bind("status", status).bind("id", messageId);
    query = error == null ? query.bindNull("error", String.class) : query.bind("error", error);
    return query.fetch().rowsUpdated().then();
  }

  private Mono<Void> audit(UUID restaurantId, UUID actorId, String action, UUID conversationId, UUID correlationId) {
    return db.sql("INSERT INTO audit_log(id,restaurante_id,actor_user_id,action,entity_type,entity_id,correlation_id) VALUES(:id,:r,:actor,:action,'CONVERSATION',:conversation,:corr)")
      .bind("id", UUID.randomUUID()).bind("r", restaurantId).bind("actor", actorId).bind("action", action).bind("conversation", conversationId).bind("corr", correlationId).fetch().rowsUpdated().then();
  }

  private Mono<ChatState> state(UUID restaurantId, UUID conversationId) {
    return testConversation(restaurantId, conversationId).flatMap(conversation -> traces(restaurantId, conversationId).flatMap(traces -> db.sql("SELECT id,author_type,body,created_at FROM conversation_message WHERE restaurante_id=:r AND conversation_id=:c ORDER BY created_at,id")
      .bind("r", restaurantId).bind("c", conversationId)
      .map((row, metadata) -> new Message(row.get("id", UUID.class), row.get("author_type", String.class), row.get("body", String.class),
        row.get("created_at", OffsetDateTime.class), traces.get(row.get("id", UUID.class)))).all().collectList())
      .zipWith(carts.cart(restaurantId, conversationId))
      .zipWith(carts.catalog(restaurantId))
      .flatMap(values -> {
        var messages = values.getT1().getT1();
        var cart = values.getT1().getT2();
        var menu = values.getT2();
        ChatState withoutButton = new ChatState(conversation.id(), conversation.controlMode(), messages, cart, menu, null);
        if (!"AGENT".equals(conversation.controlMode())) return Mono.just(withoutButton);
        return carts.currentSummaryMessageId(restaurantId, conversationId)
          .map(summaryId -> new ChatState(conversation.id(), conversation.controlMode(), messages, cart, menu, summaryId))
          .defaultIfEmpty(withoutButton);
      }));
  }

  /** Traza por respuesta del agente: tokens de `agent_turn` y funciones de `agent_tool_call`, aisladas por restaurante. */
  private Mono<Map<UUID, TraceView>> traces(UUID restaurantId, UUID conversationId) {
    Mono<Map<UUID, List<ToolCallView>>> calls = db.sql("SELECT reply_message_id,tool_name,result_code,ok,duration_ms FROM agent_tool_call WHERE restaurante_id=:r AND conversation_id=:c AND reply_message_id IS NOT NULL ORDER BY message_id,seq")
      .bind("r", restaurantId).bind("c", conversationId)
      .map((row, meta) -> Map.entry(row.get("reply_message_id", UUID.class), new ToolCallView(row.get("tool_name", String.class),
        row.get("result_code", String.class), Boolean.TRUE.equals(row.get("ok", Boolean.class)), row.get("duration_ms", Integer.class))))
      .all().collect(HashMap::new, (map, entry) -> map.computeIfAbsent(entry.getKey(), key -> new ArrayList<>()).add(entry.getValue()));
    return calls.flatMap(byReply -> db.sql("SELECT reply_message_id,model,rounds,input_tokens,cached_tokens,output_tokens,reasoning_tokens FROM agent_turn WHERE restaurante_id=:r AND conversation_id=:c AND reply_message_id IS NOT NULL")
      .bind("r", restaurantId).bind("c", conversationId)
      .map((row, meta) -> {
        UUID reply = row.get("reply_message_id", UUID.class);
        return Map.entry(reply, new TraceView(row.get("model", String.class), row.get("rounds", Integer.class), byReply.getOrDefault(reply, List.of()),
          row.get("input_tokens", Integer.class), row.get("cached_tokens", Integer.class), row.get("output_tokens", Integer.class), row.get("reasoning_tokens", Integer.class)));
      }).all().collectMap(Map.Entry::getKey, Map.Entry::getValue));
  }

  private static String errorCode(Throwable error) {
    return error instanceof ApiException api ? api.code() : error.getClass().getSimpleName();
  }
}
