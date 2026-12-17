package ec.edu.ups.restaurant.pagos;

import com.fasterxml.jackson.databind.ObjectMapper;
import ec.edu.ups.restaurant.common.ApiException;
import ec.edu.ups.restaurant.agente.ConversationResponseService;
import ec.edu.ups.restaurant.operacion.BotModeService;
import ec.edu.ups.restaurant.whatsapp.WhatsAppMessageSender;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.text.Normalizer;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Mono;

/** Estado de pago verificable, independiente de la decisión y preparación del pedido. */
@Service
public class PaymentWorkflowService {
  public record Bank(UUID accountId, String bankName, String accountType, String accountNumber, String holderName,
                     String holderDocument, String contactEmail) {}
  public record State(UUID paymentId, String orderCode, String orderStatus, String method, String status,
                      BigDecimal amount, Bank bank, List<Bank> bankOptions, boolean receiptPresent, boolean noticePresent) {}
  private record Order(UUID id, String status, String mode, UUID paymentId, String method, String paymentStatus,
                       BigDecimal amount, int attempt, Integer noticeAttempt, String bankSnapshot) {}
  private record Conversation(UUID id, String channel, String recipient, String phoneNumberId, String controlMode) {}
  private final DatabaseClient db;
  private final TransactionalOperator tx;
  private final WhatsAppMessageSender sender;
  private final BotModeService botMode;
  private final ConversationResponseService responses;
  private final ObjectMapper json;

  public PaymentWorkflowService(DatabaseClient db, TransactionalOperator tx, WhatsAppMessageSender sender,
                                BotModeService botMode, ConversationResponseService responses, ObjectMapper json) {
    this.db = db; this.tx = tx; this.sender = sender; this.botMode = botMode; this.responses = responses; this.json = json;
  }

  public Mono<Boolean> bankConfigured(UUID r) {
    return db.sql("SELECT count(*) n FROM bank_transfer_account WHERE restaurante_id=:r").bind("r", r)
      .map((row, meta) -> row.get("n", Long.class) > 0).one();
  }

  /** La fila se crea en la misma transacción que la solicitud; retiro aún no tiene medio elegido. */
  public Mono<Void> create(UUID r, UUID orderId, UUID conversationId, String mode, BigDecimal total) {
    String method = "DELIVERY".equals(mode) ? "TRANSFER" : "UNDECIDED";
    return db.sql("INSERT INTO payment(id,restaurante_id,order_id,method,amount,status) VALUES(:id,:r,:o,:method,:amount,'PENDING') ON CONFLICT(restaurante_id,order_id) DO NOTHING")
      .bind("id", UUID.randomUUID()).bind("r", r).bind("o", orderId).bind("method", method).bind("amount", total)
      .fetch().rowsUpdated()
      .then(db.sql("INSERT INTO order_conversation_link(order_id,restaurante_id,conversation_id) VALUES(:o,:r,:c) ON CONFLICT(order_id) DO NOTHING")
        .bind("o", orderId).bind("r", r).bind("c", conversationId).fetch().rowsUpdated()).then();
  }

  public Mono<State> current(UUID r, UUID conversationId, String code) {
    return current(r, conversationId, code, null);
  }

  /** Una consulta de banco solo filtra la respuesta de este turno. */
  public Mono<State> current(UUID r, UUID conversationId, String code, String bankName) {
    return order(r, conversationId, code, false, true).flatMap(o -> state(r, o, bankName));
  }

  public Mono<State> choose(UUID r, UUID conversationId, String code, String requested) {
    String method = requested == null ? "" : requested.trim().toUpperCase();
    if (!method.equals("CASH") && !method.equals("TRANSFER")) return Mono.error(bad("PAYMENT_METHOD_INVALID", "Elige transferencia o pago en el local."));
    return tx.transactional(order(r, conversationId, code, true, false).flatMap(o -> {
      if (terminal(o)) return Mono.error(bad("ORDER_NOT_PAYABLE", "Este pedido ya no admite pagos."));
      if ("DELIVERY".equals(o.mode()) && !method.equals("TRANSFER")) return Mono.error(bad("TRANSFER_REQUIRED", "Los pedidos a domicilio se pagan por transferencia."));
      if ("CONFIRMED".equals(o.paymentStatus()) || "PENDING_VERIFICATION".equals(o.paymentStatus()))
        return Mono.error(bad("PAYMENT_METHOD_LOCKED", "El medio de pago ya no se puede cambiar."));
      if (o.bankSnapshot() != null && !o.bankSnapshot().stripLeading().startsWith("[") && !method.equals("TRANSFER"))
        return Mono.error(bad("PAYMENT_METHOD_LOCKED", "La cuenta de transferencia ya fue elegida."));
      return db.sql("UPDATE payment SET method=:method WHERE id=:id AND restaurante_id=:r")
        .bind("method", method).bind("id", o.paymentId()).bind("r", r).fetch().rowsUpdated()
        .then(load(r, o.id())).flatMap(updated -> freezeAccounts(r, updated)).flatMap(updated -> state(r, updated, null));
    }));
  }

  public Mono<State> notice(UUID r, UUID conversationId, String code, UUID messageId) {
    return tx.transactional(order(r, conversationId, code, true, false).flatMap(o -> {
      requireTransfer(o);
      return db.sql("UPDATE payment SET notice_attempt_no=attempt_no,notice_message_id=:m,status=CASE WHEN status='REJECTED' THEN 'PENDING' ELSE status END WHERE id=:id AND restaurante_id=:r AND status<>'CONFIRMED'")
        .bind("m", messageId).bind("id", o.paymentId()).bind("r", r).fetch().rowsUpdated()
        .then(reconcile(r, o.id())).flatMap(updated -> state(r, updated, null));
    }));
  }

  public Mono<State> receipt(UUID r, UUID conversationId, String code, UUID messageId,
                             String fileName, String mime, byte[] content) {
    validateFile(mime, content);
    return tx.transactional(order(r, conversationId, code, true, false).flatMap(o -> {
      requireTransfer(o);
      String hash = HexFormat.of().formatHex(digest(content));
      String safeName = fileName == null || fileName.isBlank() ? "comprobante" : fileName.replaceAll("[^\\p{L}\\p{N}._ -]", "_");
      if (safeName.length() > 180) safeName = safeName.substring(0, 180);
      return db.sql("INSERT INTO payment_receipt(id,restaurante_id,payment_id,attempt_no,source_message_id,mime_type,file_name,content,sha256) "
          + "VALUES(:id,:r,:p,:attempt,:message,:mime,:name,:content,:hash) ON CONFLICT(restaurante_id,source_message_id) DO NOTHING")
        .bind("id", UUID.randomUUID()).bind("r", r).bind("p", o.paymentId()).bind("attempt", o.attempt())
        .bind("message", messageId).bind("mime", mime).bind("name", safeName).bind("content", content).bind("hash", hash)
        .fetch().rowsUpdated().then(reconcile(r, o.id())).flatMap(updated -> state(r, updated, null));
    }));
  }

  /** La decisión del personal permanece; el aviso se envía después del commit y nunca la revierte. */
  public Mono<Void> afterDecision(UUID r, UUID orderId, String target) {
    if (!target.equals("ACCEPTED") && !target.equals("REJECTED")) return Mono.empty();
    return conversation(r, orderId).flatMap(ignored -> load(r, orderId)).flatMap(o -> {
      Mono<String> body;
      if (target.equals("REJECTED")) body = Mono.just("Tu pedido " + code(orderId) + " no pudo ser aceptado. No realices la transferencia. Si necesitas ayuda, responde a este mensaje.");
      else if ("UNDECIDED".equals(o.method())) body = Mono.just("Aceptamos tu pedido " + code(orderId) + " y ya pasó a cocina. ¿Prefieres pagar por transferencia o en el local al retirar?");
      else if ("CASH".equals(o.method())) body = Mono.just("Aceptamos tu pedido " + code(orderId) + " y ya pasó a cocina. Puedes pagar $" + o.amount().toPlainString() + " en el local al retirarlo.");
      else body = freezeAccounts(r, o).map(saved -> transferText(saved, readAccounts(saved.bankSnapshot())));
      return body.flatMap(text -> queueAndSend(r, orderId, text));
    });
  }

  public Mono<Void> afterReview(UUID r, UUID orderId, boolean confirmed, String reason) {
    return conversation(r, orderId).flatMap(ignored -> {
      String message = confirmed ? "Verificamos el pago de tu pedido " + code(orderId) + ". Gracias."
        : "No pudimos verificar el comprobante del pedido " + code(orderId) + ": " + reason
          + ". Por favor, envíanos un nuevo comprobante por este chat para revisarlo.";
      return queueAndSend(r, orderId, message);
    });
  }

  private Mono<Void> queueAndSend(UUID r, UUID orderId, String body) {
    return db.sql("SELECT count(*) n FROM payment_notification WHERE order_id=:o AND restaurante_id=:r AND status='SENT' AND body=:body")
      .bind("o", orderId).bind("r", r).bind("body", body).map((row, meta) -> row.get("n", Long.class) > 0).one()
      .flatMap(alreadySent -> alreadySent ? Mono.<Void>empty() : db.sql("INSERT INTO payment_notification(order_id,restaurante_id,status,body) VALUES(:o,:r,'PENDING',:body) "
        + "ON CONFLICT(order_id) DO UPDATE SET status='PENDING',body=EXCLUDED.body,sent_at=NULL")
      .bind("o", orderId).bind("r", r).bind("body", body).fetch().rowsUpdated()
      .then(conversation(r, orderId).flatMap(c -> botMode.enabled(r).flatMap(enabled -> {
        if (!enabled || !"AGENT".equals(c.controlMode())) return staffTask(r, orderId, c.id(), body);
        if ("WHATSAPP".equals(c.channel())) {
          if (c.phoneNumberId() == null || c.recipient() == null) return staffTask(r, orderId, c.id(), body);
          return sender.sendText(c.phoneNumberId(), c.recipient(), body)
            .flatMap(sent -> saveReply(r, c.id(), body, sent.externalMessageId()).then(markNotification(r, orderId, "SENT")))
            .onErrorResume(error -> staffTask(r, orderId, c.id(), body));
        }
        return saveReply(r, c.id(), body, null).then(markNotification(r, orderId, "SENT"));
      }))));
  }

  private Mono<Void> staffTask(UUID r, UUID orderId, UUID conversationId, String body) {
    return responses.handoff(r, conversationId, "Aviso de pedido o pago pendiente", body)
      .onErrorResume(error -> Mono.empty()).then(markNotification(r, orderId, "STAFF"));
  }

  private Mono<Void> saveReply(UUID r, UUID conversationId, String body, String externalId) {
    DatabaseClient.GenericExecuteSpec query = db.sql("INSERT INTO conversation_message(id,restaurante_id,conversation_id,author_type,body,external_message_id,correlation_id) "
        + "VALUES(:id,:r,:c,'AGENT',:body,:external,:corr)")
      .bind("id", UUID.randomUUID()).bind("r", r).bind("c", conversationId).bind("body", body).bind("corr", UUID.randomUUID());
    query = externalId == null ? query.bindNull("external", String.class) : query.bind("external", externalId);
    return query.fetch().rowsUpdated().then();
  }

  private Mono<Void> markNotification(UUID r, UUID orderId, String status) {
    return db.sql("UPDATE payment_notification SET status=:status,sent_at=CASE WHEN :status='SENT' THEN now() ELSE NULL END WHERE order_id=:o AND restaurante_id=:r")
      .bind("status", status).bind("o", orderId).bind("r", r).fetch().rowsUpdated().then();
  }

  private Mono<Conversation> conversation(UUID r, UUID orderId) {
    return db.sql("SELECT c.id,c.external_channel,c.external_thread_id,c.whatsapp_phone_number_id,c.control_mode FROM order_conversation_link link "
        + "JOIN conversation c ON c.id=link.conversation_id AND c.restaurante_id=link.restaurante_id "
        + "WHERE link.restaurante_id=:r AND link.order_id=:o LIMIT 1")
      .bind("r", r).bind("o", orderId)
      .map((row, meta) -> new Conversation(row.get("id", UUID.class), row.get("external_channel", String.class),
          row.get("external_thread_id", String.class), row.get("whatsapp_phone_number_id", String.class),
          row.get("control_mode", String.class))).one();
  }

  private Mono<Order> order(UUID r, UUID conversationId, String requestedCode, boolean lock, boolean includeSettled) {
    String query = "SELECT o.id,o.status,o.fulfillment_mode,p.id payment_id,p.method,p.status payment_status,p.amount,p.attempt_no,p.notice_attempt_no,p.bank_snapshot "
      + "FROM customer_order o JOIN payment p ON p.order_id=o.id AND p.restaurante_id=o.restaurante_id "
      + "JOIN order_conversation_link link ON link.order_id=o.id AND link.restaurante_id=o.restaurante_id "
      + "WHERE link.conversation_id=:c AND link.restaurante_id=:r "
      + (includeSettled ? "" : "AND o.status NOT IN ('REJECTED','COMPLETED','CANCELLED','EXPIRED') AND p.status<>'CONFIRMED' ")
      + "ORDER BY o.created_at DESC LIMIT 10";
    return db.sql(query).bind("r", r).bind("c", conversationId).map((row, meta) -> mapOrder(row)).all().collectList()
      .flatMap(orders -> {
        List<Order> matches = requestedCode == null || requestedCode.isBlank() ? orders : orders.stream().filter(o -> code(o.id()).equalsIgnoreCase(requestedCode.trim())).toList();
        if (matches.isEmpty()) return Mono.error(bad("PAYMENT_ORDER_NOT_FOUND", "No encuentro un pedido pendiente con ese código."));
        if (matches.size() != 1) return Mono.error(bad("PAYMENT_ORDER_AMBIGUOUS", "Indica el código del pedido al que corresponde el pago."));
        return lock ? loadLocked(r, matches.getFirst().id()) : Mono.just(matches.getFirst());
      });
  }

  private Mono<Order> load(UUID r, UUID orderId) { return loadQuery(r, orderId, false); }
  private Mono<Order> loadLocked(UUID r, UUID orderId) { return loadQuery(r, orderId, true); }
  private Mono<Order> loadQuery(UUID r, UUID orderId, boolean lock) {
    return db.sql("SELECT o.id,o.status,o.fulfillment_mode,p.id payment_id,p.method,p.status payment_status,p.amount,p.attempt_no,p.notice_attempt_no,p.bank_snapshot "
      + "FROM customer_order o JOIN payment p ON p.order_id=o.id AND p.restaurante_id=o.restaurante_id WHERE o.id=:o AND o.restaurante_id=:r" + (lock ? " FOR UPDATE OF p" : ""))
      .bind("o", orderId).bind("r", r).map((row, meta) -> mapOrder(row)).one();
  }

  private static Order mapOrder(io.r2dbc.spi.Readable row) {
    return new Order(row.get("id", UUID.class), row.get("status", String.class), row.get("fulfillment_mode", String.class),
      row.get("payment_id", UUID.class), row.get("method", String.class), row.get("payment_status", String.class),
      row.get("amount", BigDecimal.class), row.get("attempt_no", Integer.class), row.get("notice_attempt_no", Integer.class),
      row.get("bank_snapshot", String.class));
  }

  private Mono<Order> reconcile(UUID r, UUID orderId) {
    return load(r, orderId).flatMap(o -> hasReceipt(r, o).flatMap(receipt -> {
      String next = receipt ? "PENDING_VERIFICATION" : "PENDING";
      return db.sql("UPDATE payment SET status=:s WHERE id=:id AND restaurante_id=:r AND status<>'CONFIRMED'")
        .bind("s", next).bind("id", o.paymentId()).bind("r", r).fetch().rowsUpdated()
        .then(db.sql("UPDATE customer_order SET payment_status=:s WHERE id=:o AND restaurante_id=:r")
          .bind("s", next).bind("o", orderId).bind("r", r).fetch().rowsUpdated())
        .then(load(r, orderId));
    }));
  }

  private Mono<Boolean> hasReceipt(UUID r, Order o) {
    return db.sql("SELECT count(*) n FROM payment_receipt WHERE restaurante_id=:r AND payment_id=:p AND attempt_no=:attempt")
      .bind("r", r).bind("p", o.paymentId()).bind("attempt", o.attempt())
      .map((row, meta) -> row.get("n", Long.class) > 0).one();
  }

  private static boolean showAccounts(Order o) {
    return "TRANSFER".equals(o.method()) && List.of("ACCEPTED", "PREPARING", "READY").contains(o.status())
      && !"CONFIRMED".equals(o.paymentStatus());
  }

  private Mono<State> state(UUID r, Order o, String bankName) {
    Mono<List<Bank>> options = !showAccounts(o) ? Mono.just(List.of())
      : o.bankSnapshot() == null ? banks(r) : Mono.just(readAccounts(o.bankSnapshot()));
    return Mono.zip(hasReceipt(r, o), options).map(parts -> {
      List<Bank> accounts = parts.getT2();
      if (bankName != null && !bankName.isBlank() && !accounts.isEmpty()) {
        String search = normalize(bankName);
        accounts = accounts.stream().filter(bank -> normalize(bank.bankName()).contains(search)).toList();
        if (accounts.isEmpty()) throw bad("TRANSFER_BANK_NOT_FOUND", "No hay una cuenta para ese banco en este pedido.");
      }
      Bank legacy = o.bankSnapshot() != null && !o.bankSnapshot().stripLeading().startsWith("[") && !accounts.isEmpty()
        ? accounts.getFirst() : null;
      return new State(o.paymentId(), code(o.id()), o.status(), o.method(), o.paymentStatus(),
        o.amount(), legacy, accounts, parts.getT1(), o.noticeAttempt() != null && o.noticeAttempt() == o.attempt());
    });
  }

  private static String normalize(String value) {
    return Normalizer.normalize(value.trim().toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
  }

  private Mono<List<Bank>> banks(UUID r) {
    return db.sql("SELECT a.id,b.name bank_name,a.account_type,a.account_number,a.holder_name,a.holder_document,a.contact_email "
      + "FROM bank_transfer_account a JOIN bank_catalog b ON b.id=a.bank_catalog_id AND b.restaurante_id=a.restaurante_id "
      + "WHERE a.restaurante_id=:r ORDER BY a.created_at,a.id").bind("r", r)
      .map((row, meta) -> new Bank(row.get("id", UUID.class), row.get("bank_name", String.class),
        row.get("account_type", String.class), row.get("account_number", String.class), row.get("holder_name", String.class),
        row.get("holder_document", String.class), row.get("contact_email", String.class))).all().collectList();
  }

  /** Conserva lo ofrecido, sin suponer a cuál de las cuentas se transfirió. */
  private Mono<Order> freezeAccounts(UUID r, Order o) {
    if (!showAccounts(o) || o.bankSnapshot() != null) return Mono.just(o);
    return banks(r).flatMap(accounts -> {
      if (accounts.isEmpty()) return Mono.just(o);
      return Mono.fromCallable(() -> json.writeValueAsString(accounts))
        .flatMap(snapshot -> db.sql("UPDATE payment SET bank_snapshot=:snapshot WHERE id=:id AND restaurante_id=:r AND bank_snapshot IS NULL AND method='TRANSFER'")
          .bind("snapshot", snapshot).bind("id", o.paymentId()).bind("r", r).fetch().rowsUpdated())
        .then(load(r, o.id()));
    });
  }

  private List<Bank> readAccounts(String snapshot) {
    if (snapshot == null) return List.of();
    try {
      if (snapshot.stripLeading().startsWith("[")) return List.of(json.readValue(snapshot, Bank[].class));
      return List.of(json.readValue(snapshot, Bank.class));
    } catch (Exception error) { throw new IllegalStateException("Datos bancarios guardados inválidos", error); }
  }

  private static String transferText(Order o, List<Bank> accounts) {
    String accepted = "Aceptamos tu pedido " + code(o.id()) + " y ya pasó a cocina.";
    if (accounts.isEmpty()) return accepted + " Una persona te indicará cómo realizar el pago.";
    StringBuilder text = new StringBuilder(accepted).append("\n\nPor favor, transfiere $").append(o.amount().toPlainString())
      .append(accounts.size() == 1 ? " a esta cuenta." : " a cualquiera de estas cuentas.");
    for (Bank bank : accounts) {
      text.append("\n\n").append(bank.bankName())
        .append("\n").append("AHORROS".equals(bank.accountType()) ? "Cuenta de ahorros" : "Cuenta corriente")
        .append(" · ").append(bank.accountNumber())
        .append("\nTitular · ").append(bank.holderName());
      if (bank.holderDocument() != null && !bank.holderDocument().isBlank()) text.append("\nIdentificación · ").append(bank.holderDocument());
      if (bank.contactEmail() != null && !bank.contactEmail().isBlank()) text.append("\nCorreo · ").append(bank.contactEmail());
    }
    return text.append("\n\nCuando termines, envíanos el comprobante por este chat. Nuestro equipo verificará el pago.").toString();
  }

  private static void requireTransfer(Order o) {
    if (!"ACCEPTED".equals(o.status()) && !"PREPARING".equals(o.status()) && !"READY".equals(o.status()))
      throw bad("ORDER_NOT_ACCEPTED", "Espera a que el restaurante acepte el pedido antes de pagar.");
    if (!"TRANSFER".equals(o.method()) || "CONFIRMED".equals(o.paymentStatus()))
      throw bad("PAYMENT_NOT_PENDING", "Este pedido no tiene una transferencia pendiente.");
  }
  private static boolean terminal(Order o) { return List.of("REJECTED","CANCELLED","EXPIRED","COMPLETED").contains(o.status()); }
  private static String code(UUID id) { return "PED-" + id.toString().substring(0, 8).toUpperCase(); }
  private static ApiException bad(String code, String message) { return new ApiException(HttpStatus.CONFLICT, code, message); }

  public static void validateFile(String mime, byte[] bytes) {
    if (bytes == null || bytes.length == 0 || bytes.length > 5 * 1024 * 1024)
      throw bad("PAYMENT_RECEIPT_INVALID", "El comprobante debe pesar entre 1 byte y 5 MB.");
    boolean pdf = "application/pdf".equals(mime) && bytes.length > 4 && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F';
    boolean png = "image/png".equals(mime) && bytes.length > 8 && (bytes[0] & 0xff) == 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G';
    boolean jpeg = "image/jpeg".equals(mime) && bytes.length > 3 && (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xd8 && (bytes[2] & 0xff) == 0xff;
    if (!pdf && !png && !jpeg) throw bad("PAYMENT_RECEIPT_INVALID", "Envía un comprobante PDF, PNG o JPEG válido.");
  }

  private static byte[] digest(byte[] bytes) {
    try { return MessageDigest.getInstance("SHA-256").digest(bytes); }
    catch (Exception error) { throw new IllegalStateException(error); }
  }
}
