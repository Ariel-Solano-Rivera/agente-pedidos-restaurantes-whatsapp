package ec.edu.ups.restaurant.pagos;

import ec.edu.ups.restaurant.common.ApiException;
import ec.edu.ups.restaurant.security.AppPrincipal;
import ec.edu.ups.restaurant.security.Tenant;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.reactive.TransactionalOperator;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Pagos del restaurante del usuario: lectura y confirmación manual por ADMIN o CAJA (ADR-001, estados de pago
 * validados el 2026-11-11). Recibir un comprobante nunca confirma por sí solo; solo esta operación pasa un pago a CONFIRMED.
 * `orderId` filtra los pagos de un pedido (detalle del pedido); un pedido de otro restaurante devuelve una lista vacía.
 */
@RestController @RequestMapping("/api/v1/payments") @PreAuthorize("hasAnyRole('ADMIN','CAJA')")
public class PaymentController {
  /** Estados desde los que el personal puede confirmar manualmente. */
  static final Set<String> CONFIRMABLE = Set.of("PENDING", "PENDING_VERIFICATION");
  private static final String SELECT = "SELECT p.id,p.order_id,p.method,p.amount,p.status,p.reference_text,p.verified_at,p.rejection_reason,u.email verified_by, "
    + "(SELECT o.status FROM customer_order o WHERE o.id=p.order_id AND o.restaurante_id=p.restaurante_id) order_status, "
    + "(SELECT pr.id FROM payment_receipt pr WHERE pr.payment_id=p.id AND pr.restaurante_id=p.restaurante_id ORDER BY pr.created_at DESC,pr.id DESC LIMIT 1) receipt_id, "
    + "(SELECT pn.status FROM payment_notification pn WHERE pn.order_id=p.order_id AND pn.restaurante_id=p.restaurante_id) notification_status, "
    + "(SELECT pn.body FROM payment_notification pn WHERE pn.order_id=p.order_id AND pn.restaurante_id=p.restaurante_id AND pn.status='STAFF') notification_body, "
    + "(SELECT link.conversation_id FROM order_conversation_link link WHERE link.order_id=p.order_id AND link.restaurante_id=p.restaurante_id) conversation_id FROM payment p "
    + "LEFT JOIN app_user u ON u.id=p.verified_by AND u.restaurante_id=p.restaurante_id WHERE p.restaurante_id=:r";

  private final DatabaseClient db;
  private final TransactionalOperator tx;
  private final PaymentWorkflowService workflow;
  public PaymentController(DatabaseClient db, TransactionalOperator tx, PaymentWorkflowService workflow) {
    this.db = db; this.tx = tx; this.workflow = workflow;
  }

  public record Payment(UUID id, UUID orderId, String orderCode, String orderStatus, String method, BigDecimal amount, String status, String reference,
                        String verifiedBy, OffsetDateTime verifiedAt, UUID receiptId, String rejectionReason,
                        String notificationStatus, String notificationBody, UUID conversationId) {}
  public record RejectInput(String reason) {}

  @GetMapping
  public Flux<Payment> list(@RequestParam(required = false) UUID orderId) {
    return Tenant.restaurantId().flatMapMany(r -> {
      var spec = db.sql(SELECT + (orderId != null ? " AND p.order_id=:o" : "") + " ORDER BY p.verified_at NULLS LAST, p.id").bind("r", r);
      if (orderId != null) spec = spec.bind("o", orderId);
      return spec.map((row, metadata) -> payment(row)).all();
    });
  }

  /**
   * Confirma manualmente un pago `PENDING` o `PENDING_VERIFICATION` del restaurante propio: fija `CONFIRMED`, verificador y fecha,
   * sincroniza `customer_order.payment_status`, audita y es idempotente por `Idempotency-Key`. No toca el estado del pedido.
   */
  @PostMapping("/{id}/confirm")
  public Mono<Payment> confirm(@PathVariable UUID id, @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                               @AuthenticationPrincipal AppPrincipal user) {
    if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.trim().length() > 120)
      return Mono.error(new ApiException(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED", "Falta la cabecera Idempotency-Key (hasta 120 caracteres)"));
    return Tenant.restaurantId().flatMap(r -> tx.transactional(
      db.sql("INSERT INTO idempotency_operation(id,restaurante_id,operation_type,idempotency_key,result_reference) VALUES(:id,:r,:type,:key,:payment) "
          + "ON CONFLICT(restaurante_id,operation_type,idempotency_key) DO NOTHING RETURNING id")
        .bind("id", UUID.randomUUID()).bind("r", r).bind("type", "PAYMENT_CONFIRM:" + id).bind("key", idempotencyKey.trim()).bind("payment", id)
        .map((row, metadata) -> row.get("id", UUID.class)).one()
        .flatMap(ignored -> db.sql("SELECT status, method, order_id FROM payment WHERE id=:id AND restaurante_id=:r FOR UPDATE").bind("id", id).bind("r", r)
          .map((row, metadata) -> new Locked(row.get("status", String.class), row.get("method", String.class), row.get("order_id", UUID.class))).one()
          .switchIfEmpty(Mono.error(notFound()))
          .flatMap(locked -> {
            if (!CONFIRMABLE.contains(locked.status)) return Mono.error(new ApiException(HttpStatus.CONFLICT, "PAYMENT_NOT_CONFIRMABLE", "Este pago ya está " + label(locked.status) + " y no se puede confirmar"));
            if ("UNDECIDED".equals(locked.method) || "TRANSFER".equals(locked.method) && !"PENDING_VERIFICATION".equals(locked.status))
              return Mono.error(new ApiException(HttpStatus.CONFLICT, "PAYMENT_PROOF_REQUIRED", "Se requiere un comprobante de transferencia para verificar el pago."));
            UUID correlation = UUID.randomUUID();
            return acceptedForConversation(r, locked.orderId).then(db.sql("UPDATE payment SET status='CONFIRMED', verified_by=:user, verified_at=now() WHERE id=:id AND restaurante_id=:r").bind("user", user.id()).bind("id", id).bind("r", r).fetch().rowsUpdated())
              .then(db.sql("UPDATE customer_order SET payment_status='CONFIRMED' WHERE id=:order AND restaurante_id=:r").bind("order", locked.orderId).bind("r", r).fetch().rowsUpdated())
              .then(db.sql("INSERT INTO audit_log(id,restaurante_id,actor_user_id,action,entity_type,entity_id,correlation_id) VALUES(:id,:r,:user,'PAYMENT_CONFIRMED','PAYMENT',:payment,:correlation)")
                .bind("id", UUID.randomUUID()).bind("r", r).bind("user", user.id()).bind("payment", id).bind("correlation", correlation).fetch().rowsUpdated());
          }))
        .then(one(r, id))
        // Clave repetida: no se repite el efecto y se devuelve el pago tal como está.
        .switchIfEmpty(one(r, id)))
      .flatMap(payment -> workflow.afterReview(r, payment.orderId(), true, "").onErrorResume(error -> Mono.empty()).thenReturn(payment)));
  }

  @PostMapping("/{id}/reject")
  public Mono<Payment> reject(@PathVariable UUID id, @RequestHeader(value = "Idempotency-Key", required = false) String key,
                              @RequestBody RejectInput input, @AuthenticationPrincipal AppPrincipal user) {
    if (key == null || key.isBlank() || key.length() > 120) return Mono.error(new ApiException(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED", "Falta Idempotency-Key."));
    String reason = input == null || input.reason() == null ? "" : input.reason().trim();
    if (reason.isBlank() || reason.length() > 300) return Mono.error(new ApiException(HttpStatus.BAD_REQUEST, "PAYMENT_REASON_REQUIRED", "Indica por qué se rechazó el comprobante (máximo 300 caracteres)."));
    return Tenant.restaurantId().flatMap(r -> tx.transactional(db.sql("INSERT INTO idempotency_operation(id,restaurante_id,operation_type,idempotency_key,result_reference) VALUES(:id,:r,:type,:key,:payment) ON CONFLICT(restaurante_id,operation_type,idempotency_key) DO NOTHING RETURNING id")
      .bind("id", UUID.randomUUID()).bind("r", r).bind("type", "PAYMENT_REJECT:" + id).bind("key", key).bind("payment", id)
      .map((row, meta) -> row.get("id", UUID.class)).one()
      .flatMap(ignored -> db.sql("SELECT order_id,method,status FROM payment WHERE id=:id AND restaurante_id=:r FOR UPDATE")
        .bind("id", id).bind("r", r).map((row, meta) -> new Locked(row.get("status", String.class), row.get("method", String.class), row.get("order_id", UUID.class))).one()
        .switchIfEmpty(Mono.error(notFound())).flatMap(locked -> {
          if (!"TRANSFER".equals(locked.method) || !"PENDING_VERIFICATION".equals(locked.status))
            return Mono.error(new ApiException(HttpStatus.CONFLICT, "PAYMENT_NOT_REJECTABLE", "Solo se puede rechazar una transferencia pendiente de verificación."));
          return db.sql("UPDATE payment SET status='REJECTED',attempt_no=attempt_no+1,rejected_at=now(),rejection_reason=:reason WHERE id=:id AND restaurante_id=:r")
            .bind("reason", reason).bind("id", id).bind("r", r).fetch().rowsUpdated()
            .then(db.sql("UPDATE customer_order SET payment_status='REJECTED' WHERE id=:o AND restaurante_id=:r")
              .bind("o", locked.orderId).bind("r", r).fetch().rowsUpdated())
            .then(db.sql("INSERT INTO audit_log(id,restaurante_id,actor_user_id,action,entity_type,entity_id,correlation_id) VALUES(:id,:r,:user,'PAYMENT_REJECTED','PAYMENT',:p,:corr)")
              .bind("id", UUID.randomUUID()).bind("r", r).bind("user", user.id()).bind("p", id).bind("corr", UUID.randomUUID()).fetch().rowsUpdated());
        })).then(one(r, id)).switchIfEmpty(one(r, id)))
      .flatMap(payment -> workflow.afterReview(r, payment.orderId(), false, reason).onErrorResume(error -> Mono.empty()).thenReturn(payment)));
  }

  @GetMapping("/{id}/receipt")
  public Mono<ResponseEntity<byte[]>> receipt(@PathVariable UUID id) {
    return Tenant.restaurantId().flatMap(r -> db.sql("SELECT pr.content,pr.mime_type,pr.file_name FROM payment_receipt pr JOIN payment p ON p.id=pr.payment_id AND p.restaurante_id=pr.restaurante_id "
        + "WHERE pr.restaurante_id=:r AND p.id=:id ORDER BY pr.created_at DESC,pr.id DESC LIMIT 1")
      .bind("r", r).bind("id", id).map((row, meta) -> {
        String name = row.get("file_name", String.class).replaceAll("[^\\p{L}\\p{N}._ -]", "_");
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_TYPE, row.get("mime_type", String.class))
          .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
          .header(HttpHeaders.CACHE_CONTROL, "no-store").body(row.get("content", byte[].class));
      }).one().switchIfEmpty(Mono.error(new ApiException(HttpStatus.NOT_FOUND, "PAYMENT_RECEIPT_NOT_FOUND", "Comprobante no encontrado."))));
  }

  private record Locked(String status, String method, UUID orderId) {}

  /** Los pagos históricos no tienen vínculo; los conversacionales esperan la aceptación del personal. */
  private Mono<Void> acceptedForConversation(UUID r, UUID orderId) {
    return db.sql("SELECT o.status FROM order_conversation_link link JOIN customer_order o ON o.id=link.order_id AND o.restaurante_id=link.restaurante_id WHERE link.order_id=:o AND link.restaurante_id=:r")
      .bind("o", orderId).bind("r", r).map((row, meta) -> row.get("status", String.class)).one()
      .flatMap(status -> Set.of("ACCEPTED", "PREPARING", "READY", "DISPATCHED", "COMPLETED").contains(status) ? Mono.<Void>empty()
        : Mono.error(new ApiException(HttpStatus.CONFLICT, "ORDER_NOT_ACCEPTED", "Espera a que el restaurante acepte el pedido antes de verificar el pago.")));
  }

  private Mono<Payment> one(UUID restaurantId, UUID id) {
    return db.sql(SELECT + " AND p.id=:id").bind("r", restaurantId).bind("id", id).map((row, metadata) -> payment(row)).one().switchIfEmpty(Mono.error(notFound()));
  }

  private static Payment payment(io.r2dbc.spi.Readable row) {
    UUID order = row.get("order_id", UUID.class);
    return new Payment(row.get("id", UUID.class), order, "PED-" + order.toString().substring(0, 8).toUpperCase(), row.get("order_status", String.class), row.get("method", String.class),
      row.get("amount", BigDecimal.class), row.get("status", String.class), row.get("reference_text", String.class),
      row.get("verified_by", String.class), row.get("verified_at", OffsetDateTime.class), row.get("receipt_id", UUID.class),
      row.get("rejection_reason", String.class), row.get("notification_status", String.class),
      row.get("notification_body", String.class), row.get("conversation_id", UUID.class));
  }

  private static String label(String status) {
    return switch (status) { case "CONFIRMED" -> "confirmado"; case "REJECTED" -> "rechazado"; case "NOT_REQUIRED" -> "marcado como no requerido"; default -> "en estado " + status; };
  }
  private static ApiException notFound() { return new ApiException(HttpStatus.NOT_FOUND, "PAYMENT_NOT_FOUND", "Pago no encontrado"); }
}
