package ec.edu.ups.restaurant.intervencion;

import ec.edu.ups.restaurant.common.ApiException;
import ec.edu.ups.restaurant.agente.ConversationAgentLoop;
import ec.edu.ups.restaurant.agente.ConversationCartService;
import ec.edu.ups.restaurant.operacion.BotModeService;
import ec.edu.ups.restaurant.pedidos.OrderReportingService;
import ec.edu.ups.restaurant.pedidos.OrderReportingService.CustomerHistory;
import ec.edu.ups.restaurant.security.AppPrincipal;
import ec.edu.ups.restaurant.security.Tenant;
import ec.edu.ups.restaurant.whatsapp.WhatsAppMessageSender;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.reactive.TransactionalOperator;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

/**
 * CRM de conversaciones (ADMIN y CAJA). «Por contestar» se calcula: el último mensaje es del cliente.
 * Responder exige tener el control (derivación IN_PROGRESS asignada al usuario). En conversaciones de WhatsApp,
 * el mensaje del personal se envía desde el mismo número receptor y su resultado queda visible en el hilo.
 */
@RestController
@RequestMapping("/api/v1/crm/conversations")
@PreAuthorize("hasAnyRole('ADMIN','CAJA')")
public class CrmController {
  private static final String LINKED_ORDERS = """
    SELECT link.conversation_id, o.id, o.status, o.created_at,
      CASE WHEN o.status='PENDING_DECISION' THEN 'ORDER'
           WHEN o.status IN ('ACCEPTED','PREPARING','READY','DISPATCHED','COMPLETED') THEN
             CASE WHEN p.method='TRANSFER' AND p.status='PENDING_VERIFICATION' THEN 'TRANSFER'
                  WHEN p.method='CASH' AND p.status='PENDING' THEN 'CASH' END
      END AS pending_action
    FROM order_conversation_link link
    JOIN customer_order o ON o.restaurante_id=link.restaurante_id AND o.id=link.order_id
    LEFT JOIN payment p ON p.restaurante_id=link.restaurante_id AND p.order_id=o.id
    WHERE link.restaurante_id=:r
    """;
  private static final String BASE = "WITH last AS (SELECT DISTINCT ON (conversation_id) conversation_id, author_type, body, created_at FROM conversation_message "
    + "WHERE restaurante_id=:r ORDER BY conversation_id, created_at DESC, id DESC), "
    + "h AS (SELECT DISTINCT ON (conversation_id) conversation_id, id, status, reason, context_summary, assigned_user_id FROM human_handoff WHERE restaurante_id=:r "
    + "ORDER BY conversation_id, (status <> 'RESOLVED') DESC, created_at DESC), "
    + "work AS (SELECT DISTINCT ON (conversation_id) conversation_id, pending_action FROM (" + LINKED_ORDERS
    + ") linked WHERE pending_action IS NOT NULL ORDER BY conversation_id, created_at DESC, id DESC) "
    + "SELECT w.pending_action, c.id, c.customer_id, COALESCE(cu.name, c.customer_name, 'Cliente sin nombre') customer_name, cu.phone, c.control_mode, c.external_channel, c.created_at, l.author_type last_author, l.body last_body, "
    + "COALESCE(l.created_at, c.created_at) last_at, h.id handoff_id, h.status handoff_status, h.reason handoff_reason, h.context_summary, h.assigned_user_id, u.email assignee "
    + "FROM conversation c LEFT JOIN customer cu ON cu.id=c.customer_id AND cu.restaurante_id=c.restaurante_id LEFT JOIN last l ON l.conversation_id=c.id "
    + "LEFT JOIN work w ON w.conversation_id=c.id LEFT JOIN h ON h.conversation_id=c.id LEFT JOIN app_user u ON u.id=h.assigned_user_id AND u.restaurante_id=c.restaurante_id WHERE c.restaurante_id=:r";

  private final DatabaseClient db;
  private final TransactionalOperator tx;
  private final OrderReportingService orders;
  private final ConversationAgentLoop agent;
  private final WhatsAppMessageSender sender;
  private final BotModeService botMode;
  private final ConversationCartService carts;

  public CrmController(DatabaseClient db, TransactionalOperator tx, OrderReportingService orders,
                       ConversationAgentLoop agent, WhatsAppMessageSender sender, BotModeService botMode, ConversationCartService carts) {
    this.db = db;
    this.tx = tx;
    this.orders = orders;
    this.agent = agent;
    this.sender = sender;
    this.botMode = botMode;
    this.carts = carts;
  }

  public record HandoffInfo(UUID id, String status, String reason, String context, String assignee, boolean mine) {}
  public record ConversationSummary(UUID id, UUID customerId, String customerName, String phone, String controlMode, String externalChannel, boolean awaitingReply, String lastAuthor, String lastMessage,
                                    OffsetDateTime lastMessageAt, HandoffInfo handoff, String pendingAction) {}
  public record Page(List<ConversationSummary> items, int page, int size, long total) {}
  /** Contadores reales para la bandeja; "resueltas" no se limita por fecha porque la tabla no guarda fecha de resolución. */
  public record Metrics(long total, long mine, long requiresAttention, long attendedByAi, long humanControl, long resolvedHandoffs) {}
  public record Message(UUID id, String authorType, String authorEmail, String body, OffsetDateTime createdAt, String deliveryStatus, String mediaType) {}
  private record ReplyTarget(boolean holds, boolean whatsapp) {}
  private record WhatsAppRoute(String phoneNumberId, String recipient) {}
  public record Customer(UUID id, String name, String phone, OffsetDateTime since, CustomerHistory history) {}
  public record LinkedOrder(UUID id, String status, String pendingAction) {}
  public record ConversationDetail(ConversationSummary conversation, boolean canReply, boolean botEnabled, List<Message> messages, Customer customer, List<LinkedOrder> linkedOrders, ConversationCartService.Cart cart) {}
  public record ReplyInput(@NotBlank @Size(max = 2000) String body) {}

  @GetMapping
  public Mono<Page> list(@RequestParam(defaultValue = "ALL") String tab, @RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page,
                         @RequestParam(defaultValue = "20") int size, @AuthenticationPrincipal AppPrincipal user) {
    if (page < 0 || size < 1 || size > 100) throw new ApiException(HttpStatus.BAD_REQUEST, "FILTER_INVALID", "Página o tamaño inválidos (1 a 100)");
    var where = new StringBuilder();
    Map<String, Object> binds = new LinkedHashMap<>();
    switch (tab.trim().toUpperCase()) {
      case "PENDING" -> where.append(" AND (l.author_type='CUSTOMER' OR w.pending_action IS NOT NULL)");
      case "HUMAN" -> where.append(" AND c.control_mode='HUMAN'");
      case "MINE" -> { where.append(" AND c.control_mode='HUMAN' AND h.assigned_user_id=:userId"); binds.put("userId", user.id()); }
      case "AI" -> where.append(" AND c.control_mode='AGENT' AND l.author_type='AGENT'");
      case "RESOLVED" -> where.append(" AND h.status='RESOLVED'");
      case "ALL" -> { }
      default -> throw new ApiException(HttpStatus.BAD_REQUEST, "FILTER_INVALID", "Pestaña no reconocida");
    }
    if (q != null && !q.isBlank()) {
      String text = q.trim();
      if (text.length() > 80) throw new ApiException(HttpStatus.BAD_REQUEST, "FILTER_INVALID", "La búsqueda admite hasta 80 caracteres");
      where.append(" AND (COALESCE(cu.name, c.customer_name) ILIKE :q OR cu.phone ILIKE :q");
      binds.put("q", "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
      String digits = text.replaceAll("\\D", "");
      if (!digits.isEmpty()) {
        where.append(" OR regexp_replace(COALESCE(cu.phone,''),'\\D','','g') LIKE :digits");
        binds.put("digits", "%" + digits + "%");
      }
      where.append(")");
    }
    return Tenant.restaurantId().flatMap(r -> {
      String sql = BASE + where;
      Mono<Long> total = bind(db.sql("SELECT count(*) total FROM (" + sql + ") x"), r, binds).map((row, m) -> row.get("total", Long.class)).one();
      Mono<List<ConversationSummary>> items = bind(db.sql(sql + " ORDER BY last_at DESC, c.id LIMIT :limit OFFSET :offset"), r, binds)
        .bind("limit", size).bind("offset", (long) page * size).map((row, m) -> summary(row, user.id())).all().collectList();
      return Mono.zip(items, total).map(values -> new Page(values.getT1(), page, size, values.getT2()));
    });
  }

  @GetMapping("/metrics")
  public Mono<Metrics> metrics(@AuthenticationPrincipal AppPrincipal user) {
    String sql = "SELECT count(*) total, "
      + "count(*) FILTER (WHERE control_mode='HUMAN' AND assigned_user_id=:userId) mine, "
      + "count(*) FILTER (WHERE last_author='CUSTOMER' OR pending_action IS NOT NULL) attention, "
      + "count(*) FILTER (WHERE control_mode='AGENT' AND last_author='AGENT') ai, "
      + "count(*) FILTER (WHERE control_mode='HUMAN') human, "
      + "count(*) FILTER (WHERE handoff_status='RESOLVED') resolved FROM (" + BASE + ") crm";
    return Tenant.restaurantId().flatMap(r -> db.sql(sql).bind("r", r).bind("userId", user.id()).map((row, m) -> new Metrics(
      count(row, "total"), count(row, "mine"),
      count(row, "attention"), count(row, "ai"), count(row, "human"), count(row, "resolved"))).one());
  }

  @GetMapping("/{id}")
  public Mono<ConversationDetail> detail(@PathVariable UUID id, @AuthenticationPrincipal AppPrincipal user) {
    return Tenant.restaurantId().flatMap(r -> db.sql(BASE + " AND c.id=:id").bind("r", r).bind("id", id).map((row, m) -> summary(row, user.id())).one()
      .switchIfEmpty(Mono.error(notFound()))
      .flatMap(conversation -> Mono.zip(messages(r, id), customer(r, conversation.customerId()).map(java.util.Optional::of).defaultIfEmpty(java.util.Optional.empty()), botMode.enabled(r), linkedOrders(r, id),
          carts.cartIfPresent(r, id).map(java.util.Optional::of).defaultIfEmpty(java.util.Optional.empty()))
        .map(values -> new ConversationDetail(conversation, canReply(conversation), values.getT3(), values.getT1(), values.getT2().orElse(null), values.getT4(), values.getT5().orElse(null)))));
  }

  @GetMapping("/{id}/messages/{messageId}/media")
  public Mono<ResponseEntity<byte[]>> media(@PathVariable UUID id, @PathVariable UUID messageId) {
    return Tenant.restaurantId().flatMap(r -> db.sql("SELECT cm.content,cm.mime_type FROM conversation_media cm "
        + "WHERE cm.restaurante_id=:r AND cm.conversation_id=:c AND cm.message_id=:m")
      .bind("r", r).bind("c", id).bind("m", messageId)
      .map((row, meta) -> ResponseEntity.ok()
        .header(HttpHeaders.CONTENT_TYPE, row.get("mime_type", String.class))
        .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .header("X-Content-Type-Options", "nosniff")
        .body(row.get("content", byte[].class)))
      .one().switchIfEmpty(Mono.error(notFound())));
  }

  private Mono<List<LinkedOrder>> linkedOrders(UUID restaurant, UUID conversation) {
    return db.sql("SELECT * FROM (" + LINKED_ORDERS + " AND link.conversation_id=:c) linked ORDER BY (pending_action IS NULL), created_at DESC, id DESC")
      .bind("r", restaurant).bind("c", conversation)
      .map((row, meta) -> new LinkedOrder(row.get("id", UUID.class), row.get("status", String.class), row.get("pending_action", String.class)))
      .all().collectList();
  }

  /** Responde como persona; un reintento con la misma clave no duplica un mensaje ya enviado. */
  @PostMapping("/{id}/messages")
  @ResponseStatus(HttpStatus.CREATED)
  public Mono<Message> reply(@PathVariable UUID id, @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody ReplyInput input,
                             @AuthenticationPrincipal AppPrincipal user) {
    if (key == null || key.isBlank() || key.length() > 120) throw new ApiException(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED", "Idempotency-Key es obligatorio (máximo 120 caracteres)");
    UUID messageId = UUID.randomUUID();
    return Tenant.restaurantId().flatMap(r -> agent.exclusive(id, () -> tx.transactional(
      db.sql("INSERT INTO idempotency_operation(id,restaurante_id,operation_type,idempotency_key,result_reference) VALUES(:id,:r,:type,:key,:msg) "
          + "ON CONFLICT(restaurante_id,operation_type,idempotency_key) DO NOTHING RETURNING id")
        .bind("id", UUID.randomUUID()).bind("r", r).bind("type", "CRM_REPLY:" + id).bind("key", key.trim()).bind("msg", messageId)
        .map((row, m) -> row.get("id", UUID.class)).one()
        .flatMap(ignored -> db.sql("SELECT c.control_mode,c.external_channel, EXISTS(SELECT 1 FROM human_handoff h WHERE h.restaurante_id=c.restaurante_id AND h.conversation_id=c.id "
              + "AND h.status='IN_PROGRESS' AND h.assigned_user_id=:u) holds FROM conversation c WHERE c.id=:id AND c.restaurante_id=:r FOR UPDATE")
            .bind("u", user.id()).bind("id", id).bind("r", r).map((row, m) -> new ReplyTarget(
              "HUMAN".equals(row.get("control_mode", String.class)) && Boolean.TRUE.equals(row.get("holds", Boolean.class)),
              "WHATSAPP".equals(row.get("external_channel", String.class)))).one()
            .switchIfEmpty(Mono.error(notFound()))
            .flatMap(target -> {
              if (!target.holds()) return Mono.error(new ApiException(HttpStatus.CONFLICT, "CONTROL_REQUIRED", "Toma el control de la conversación antes de responder"));
              UUID correlation = UUID.randomUUID();
              DatabaseClient.GenericExecuteSpec insert = db.sql("INSERT INTO conversation_message(id,restaurante_id,conversation_id,author_type,author_user_id,body,correlation_id,delivery_status) VALUES(:id,:r,:c,'STAFF',:u,:b,:corr,:delivery)")
                .bind("id", messageId).bind("r", r).bind("c", id).bind("u", user.id()).bind("b", input.body().trim()).bind("corr", correlation);
              insert = target.whatsapp() ? insert.bind("delivery", "PENDING") : insert.bindNull("delivery", String.class);
              return insert.fetch().rowsUpdated()
                .then(db.sql("INSERT INTO audit_log(id,restaurante_id,actor_user_id,action,entity_type,entity_id,correlation_id) VALUES(:id,:r,:u,'CRM_STAFF_REPLY','CONVERSATION',:c,:corr)")
                  .bind("id", UUID.randomUUID()).bind("r", r).bind("u", user.id()).bind("c", id).bind("corr", correlation).fetch().rowsUpdated())
                .then(message(r, messageId));
            }))
        .switchIfEmpty(Mono.defer(() -> db.sql("SELECT result_reference FROM idempotency_operation WHERE restaurante_id=:r AND operation_type=:type AND idempotency_key=:key")
          .bind("r", r).bind("type", "CRM_REPLY:" + id).bind("key", key.trim()).map((row, m) -> row.get("result_reference", UUID.class)).one()
          .flatMap(previous -> message(r, previous)))))
      .flatMap(saved -> deliverStaffReply(r, id, saved))));
  }

  private Mono<Message> deliverStaffReply(UUID restaurantId, UUID conversationId, Message saved) {
    if (!"PENDING".equals(saved.deliveryStatus()) && !"FAILED".equals(saved.deliveryStatus())) return Mono.just(saved);
    return db.sql("SELECT whatsapp_phone_number_id,external_thread_id FROM conversation WHERE id=:id AND restaurante_id=:r AND external_channel='WHATSAPP'")
      .bind("id", conversationId).bind("r", restaurantId)
      .map((row, meta) -> new WhatsAppRoute(row.get("whatsapp_phone_number_id", String.class), row.get("external_thread_id", String.class))).one()
      .flatMap(route -> {
        if (route.phoneNumberId() == null || route.phoneNumberId().isBlank() || route.recipient() == null || route.recipient().isBlank())
          return Mono.error(new ApiException(HttpStatus.CONFLICT, "WHATSAPP_CHANNEL_UNKNOWN", "Espera un mensaje nuevo de este cliente para identificar el número de WhatsApp."));
        return sender.sendText(route.phoneNumberId(), route.recipient(), saved.body())
          .flatMap(sent -> db.sql("UPDATE conversation_message SET delivery_status='SENT',external_message_id=:external "
              + "WHERE id=:id AND restaurante_id=:r AND delivery_status IN ('PENDING','FAILED')")
            .bind("external", sent.externalMessageId()).bind("id", saved.id()).bind("r", restaurantId)
            .fetch().rowsUpdated().then(message(restaurantId, saved.id())));
      })
      .onErrorResume(error -> db.sql("UPDATE conversation_message SET delivery_status='FAILED' WHERE id=:id AND restaurante_id=:r AND delivery_status<>'SENT'")
        .bind("id", saved.id()).bind("r", restaurantId).fetch().rowsUpdated().then(Mono.error(error)));
  }

  private Mono<List<Message>> messages(UUID r, UUID conversationId) {
    return db.sql("SELECT m.id,m.author_type,u.email,m.body,m.created_at,m.delivery_status,cm.mime_type FROM conversation_message m LEFT JOIN app_user u ON u.id=m.author_user_id AND u.restaurante_id=m.restaurante_id LEFT JOIN conversation_media cm ON cm.message_id=m.id AND cm.restaurante_id=m.restaurante_id "
        + "WHERE m.restaurante_id=:r AND m.conversation_id=:c ORDER BY m.created_at, m.id").bind("r", r).bind("c", conversationId)
      .map((row, m) -> new Message(row.get("id", UUID.class), row.get("author_type", String.class), row.get("email", String.class), row.get("body", String.class),
        row.get("created_at", OffsetDateTime.class), row.get("delivery_status", String.class), row.get("mime_type", String.class))).all().collectList();
  }

  private Mono<Message> message(UUID r, UUID messageId) {
    return db.sql("SELECT m.id,m.author_type,u.email,m.body,m.created_at,m.delivery_status,cm.mime_type FROM conversation_message m LEFT JOIN app_user u ON u.id=m.author_user_id AND u.restaurante_id=m.restaurante_id LEFT JOIN conversation_media cm ON cm.message_id=m.id AND cm.restaurante_id=m.restaurante_id "
        + "WHERE m.restaurante_id=:r AND m.id=:id").bind("r", r).bind("id", messageId)
      .map((row, m) -> new Message(row.get("id", UUID.class), row.get("author_type", String.class), row.get("email", String.class), row.get("body", String.class),
        row.get("created_at", OffsetDateTime.class), row.get("delivery_status", String.class), row.get("mime_type", String.class))).one();
  }

  private Mono<Customer> customer(UUID r, UUID customerId) {
    if (customerId == null) return Mono.empty();
    return db.sql("SELECT id,name,phone,created_at FROM customer WHERE id=:id AND restaurante_id=:r").bind("id", customerId).bind("r", r)
      .map((row, m) -> new CustomerBase(row.get("id", UUID.class), row.get("name", String.class), row.get("phone", String.class), row.get("created_at", OffsetDateTime.class))).one()
      .flatMap(base -> orders.customerHistory(r, customerId).map(history -> new Customer(base.id(), base.name(), base.phone(), base.since(), history)));
  }

  private static boolean canReply(ConversationSummary conversation) {
    return "HUMAN".equals(conversation.controlMode()) && conversation.handoff() != null && conversation.handoff().mine() && "IN_PROGRESS".equals(conversation.handoff().status());
  }

  private static ConversationSummary summary(io.r2dbc.spi.Row row, UUID userId) {
    UUID handoffId = row.get("handoff_id", UUID.class);
    UUID assigned = row.get("assigned_user_id", UUID.class);
    HandoffInfo handoff = handoffId == null ? null : new HandoffInfo(handoffId, row.get("handoff_status", String.class), row.get("handoff_reason", String.class),
      row.get("context_summary", String.class), row.get("assignee", String.class), userId.equals(assigned));
    return new ConversationSummary(row.get("id", UUID.class), row.get("customer_id", UUID.class), row.get("customer_name", String.class), row.get("phone", String.class),
      row.get("control_mode", String.class), row.get("external_channel", String.class), "CUSTOMER".equals(row.get("last_author", String.class)), row.get("last_author", String.class), row.get("last_body", String.class),
      row.get("last_at", OffsetDateTime.class), handoff, row.get("pending_action", String.class));
  }

  private static DatabaseClient.GenericExecuteSpec bind(DatabaseClient.GenericExecuteSpec spec, UUID r, Map<String, Object> binds) {
    spec = spec.bind("r", r);
    for (var entry : binds.entrySet()) spec = spec.bind(entry.getKey(), entry.getValue());
    return spec;
  }

  private static long count(io.r2dbc.spi.Row row, String column) {
    Long value = row.get(column, Long.class);
    return value == null ? 0L : value;
  }

  private static ApiException notFound() { return new ApiException(HttpStatus.NOT_FOUND, "CONVERSATION_NOT_FOUND", "Conversación no encontrada"); }
  private record CustomerBase(UUID id, String name, String phone, OffsetDateTime since) {}
}
