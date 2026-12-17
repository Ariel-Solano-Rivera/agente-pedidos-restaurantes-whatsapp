package ec.edu.ups.restaurant.pagos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.edu.ups.restaurant.agente.RagTestChatController;
import ec.edu.ups.restaurant.common.ApiException;
import ec.edu.ups.restaurant.support.IntegrationTest;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.web.reactive.function.BodyInserters;

class ConversationPaymentIntegrationTest extends IntegrationTest {
  private static final UUID RESTAURANT = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final ParameterizedTypeReference<List<Map<String, Object>>> LIST = new ParameterizedTypeReference<>() {};
  private static final ParameterizedTypeReference<Map<String, Object>> MAP = new ParameterizedTypeReference<>() {};
  @Autowired PaymentWorkflowService workflow;

  @Test
  void bankCatalogAndTransferAccountsAreIsolatedWithoutADefault() {
    List<Map<String, Object>> before = transferAccounts();
    Map<String, Object> firstBank = createBank("Banco de prueba uno");
    Map<String, Object> secondBank = createBank("Banco de prueba dos");
    String firstBankId = (String) firstBank.get("id");
    String secondBankId = (String) secondBank.get("id");
    Map<String, Object> first = createAccount(firstBankId, "11112222");
    Map<String, Object> second = createAccount(secondBankId, "33334444");
    String firstId = (String) first.get("id");
    String secondId = (String) second.get("id");
    try {
      assertThat(transferAccounts()).hasSize(before.size() + 2);
      assertThat(first).doesNotContainKey("isDefault");
      as(ADMIN).delete().uri("/api/v1/admin/catalog/banks/{id}", firstBankId)
        .exchange().expectStatus().isEqualTo(409).expectBody().jsonPath("$.code").isEqualTo("BANK_IN_USE");
      as(OTHER_ADMIN).put().uri("/api/v1/admin/transfer-accounts/{id}", firstId)
        .bodyValue(accountInput(firstBankId, "55556666"))
        .exchange().expectStatus().isBadRequest().expectBody().jsonPath("$.code").isEqualTo("TRANSFER_BANK_INVALID");
      as(OTHER_ADMIN).delete().uri("/api/v1/admin/transfer-accounts/{id}", firstId)
        .exchange().expectStatus().isNotFound();
      as(COCINA).get().uri("/api/v1/admin/transfer-accounts").exchange().expectStatus().isForbidden();

      as(ADMIN).put().uri("/api/v1/admin/transfer-accounts/{id}", secondId)
        .bodyValue(accountInput(firstBankId, "33334444"))
        .exchange().expectStatus().isOk().expectBody().jsonPath("$.bankName").isEqualTo("Banco de prueba uno");
      as(ADMIN).delete().uri("/api/v1/admin/transfer-accounts/{id}", secondId)
        .exchange().expectStatus().isNoContent();
      as(ADMIN).put().uri("/api/v1/admin/catalog/banks/{id}", secondBankId)
        .bodyValue(Map.of("name", "Banco renombrado", "active", true))
        .exchange().expectStatus().isOk();
    } finally {
      as(ADMIN).delete().uri("/api/v1/admin/transfer-accounts/{id}", firstId).exchange().expectStatus().isNoContent();
      as(ADMIN).delete().uri("/api/v1/admin/catalog/banks/{id}", firstBankId).exchange().expectStatus().isNoContent();
      as(ADMIN).delete().uri("/api/v1/admin/catalog/banks/{id}", secondBankId).exchange().expectStatus().isNoContent();
    }
  }

  private List<Map<String, Object>> transferAccounts() {
    return as(ADMIN).get().uri("/api/v1/admin/transfer-accounts").exchange().expectStatus().isOk()
      .expectBody(LIST).returnResult().getResponseBody();
  }

  private Map<String, Object> createBank(String name) {
    return as(ADMIN).post().uri("/api/v1/admin/catalog/banks").bodyValue(Map.of("name", name, "active", true))
      .exchange().expectStatus().isCreated().expectBody(MAP).returnResult().getResponseBody();
  }

  private Map<String, Object> createAccount(String bankId, String number) {
    return as(ADMIN).post().uri("/api/v1/admin/transfer-accounts").bodyValue(accountInput(bankId, number))
      .exchange().expectStatus().isOk().expectBody(MAP).returnResult().getResponseBody();
  }

  private Map<String, Object> accountInput(String bankId, String number) {
    return Map.of("bankId", bankId, "accountType", "AHORROS", "accountNumber", number,
      "holderName", "Negocio ficticio", "holderDocument", "", "contactEmail", "");
  }

  private void assertCrmAction(UUID conversation, UUID order, String action) {
    var detail = as(CAJA).get().uri("/api/v1/crm/conversations/{id}", conversation)
      .exchange().expectStatus().isOk().expectBody()
      .jsonPath("$.linkedOrders.length()").isEqualTo(1)
      .jsonPath("$.linkedOrders[0].id").isEqualTo(order.toString());
    if (action == null) {
      detail.jsonPath("$.conversation.pendingAction").isEmpty().jsonPath("$.linkedOrders[0].pendingAction").isEmpty();
    } else {
      detail.jsonPath("$.conversation.pendingAction").isEqualTo(action).jsonPath("$.linkedOrders[0].pendingAction").isEqualTo(action);
      as(CAJA).get().uri("/api/v1/crm/conversations?tab=PENDING&size=100").exchange().expectStatus().isOk()
        .expectBody().jsonPath("$.items[?(@.id == '" + conversation + "')].pendingAction").value(org.hamcrest.Matchers.hasItem(action));
    }
  }

  @Test
  void pickupRemainsPendingUntilStaffAcceptsAndCashIsConfirmedManually() {
    var chat = order("PICKUP");
    UUID orderId = chat.cart().submittedOrderId();
    assertThat(status(orderId)).isEqualTo("PENDING_DECISION");
    assertCrmAction(chat.id(), orderId, "ORDER");
    as(OTHER_ADMIN).get().uri("/api/v1/crm/conversations/{id}", chat.id()).exchange().expectStatus().isNotFound();
    Long onBoard = db.sql("SELECT count(*) n FROM customer_order WHERE id=:o AND status IN ('ACCEPTED','PREPARING','READY')")
      .bind("o", orderId).map((row, meta) -> row.get("n", Long.class)).one().block();
    assertThat(onBoard).isZero();

    var chosen = workflow.choose(RESTAURANT, chat.id(), null, "CASH").block();
    assertThat(chosen.method()).isEqualTo("CASH");
    var beforeAcceptance = payment(orderId);
    as(CAJA).post().uri("/api/v1/payments/{id}/confirm", beforeAcceptance.get("id"))
      .header("Idempotency-Key", key()).exchange().expectStatus().isEqualTo(409)
      .expectBody().jsonPath("$.code").isEqualTo("ORDER_NOT_ACCEPTED");
    as(ADMIN).post().uri("/api/v1/orders/{id}/transitions", orderId).header("Idempotency-Key", key())
      .bodyValue(Map.of("targetStatus", "ACCEPTED")).exchange().expectStatus().isOk();
    assertThat(status(orderId)).isEqualTo("ACCEPTED");
    var payment = payment(orderId);
    assertCrmAction(chat.id(), orderId, "CASH");
    assertThat(payment.get("method")).isEqualTo("CASH");
    assertThat(payment.get("status")).isEqualTo("PENDING");
    as(CAJA).post().uri("/api/v1/payments/{id}/confirm", payment.get("id"))
      .header("Idempotency-Key", key()).exchange().expectStatus().isOk().expectBody().jsonPath("$.status").isEqualTo("CONFIRMED");
    assertThat(status(orderId)).isEqualTo("ACCEPTED");
    assertCrmAction(chat.id(), orderId, null);
  }

  @Test
  void proofAloneOpensReviewWithoutSelectingAnAccountEvenAfterRejection() {
    String bankId = (String) createBank("Banco Ficticio").get("id");
    String accountId = (String) createAccount(bankId, "1234567890").get("id");
    String alternateBankId = (String) createBank("Banco Alternativo").get("id");
    String alternateAccountId = (String) createAccount(alternateBankId, "9876543210").get("id");
    as(COCINA).get().uri("/api/v1/admin/transfer-accounts").exchange().expectStatus().isForbidden();
    var chat = order("PICKUP");
    UUID orderId = chat.cart().submittedOrderId();
    assertThat(workflow.choose(RESTAURANT, chat.id(), null, "TRANSFER").block().bankOptions()).isEmpty();
    byte[] pdf = "%PDF-1.4\ncomprobante de prueba".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    assertThatThrownBy(() -> workflow.receipt(RESTAURANT, chat.id(), null, UUID.randomUUID(), "prueba.pdf", "application/pdf", pdf).block())
      .isInstanceOf(ApiException.class).satisfies(error -> assertThat(((ApiException) error).code()).isEqualTo("ORDER_NOT_ACCEPTED"));
    as(ADMIN).post().uri("/api/v1/orders/{id}/transitions", orderId).header("Idempotency-Key", key())
      .bodyValue(Map.of("targetStatus", "ACCEPTED")).exchange().expectStatus().isOk();
    var payment = payment(orderId);
    assertThat(payment.get("notificationStatus")).isEqualTo("SENT");
    var offered = workflow.current(RESTAURANT, chat.id(), null).block();
    assertThat(offered.bank()).isNull();
    assertThat(offered.bankOptions()).extracting(PaymentWorkflowService.Bank::accountId)
      .contains(UUID.fromString(accountId), UUID.fromString(alternateAccountId));
    assertThat(offered.bankOptions()).extracting(PaymentWorkflowService.Bank::bankName)
      .contains("Banco Ficticio", "Banco Alternativo");
    String invitation = db.sql("SELECT body FROM payment_notification WHERE order_id=:o")
      .bind("o", orderId).map((row, meta) -> row.get("body", String.class)).one().block();
    assertThat(invitation).contains("Banco Ficticio\nCuenta de ahorros · 1234567890", "Banco Alternativo\nCuenta de ahorros · 9876543210",
      "$" + offered.amount().toPlainString(), "envíanos el comprobante")
      .doesNotContain("elige una cuenta", "Responde con el número", "pago realizado", "1. Banco");
    assertThat(workflow.current(RESTAURANT, chat.id(), null, "alternativo").block().bankOptions())
      .extracting(PaymentWorkflowService.Bank::accountId).containsExactly(UUID.fromString(alternateAccountId));
    assertThatThrownBy(() -> workflow.current(RESTAURANT, chat.id(), null, "Banco inexistente").block())
      .isInstanceOf(ApiException.class).satisfies(error -> assertThat(((ApiException) error).code()).isEqualTo("TRANSFER_BANK_NOT_FOUND"));
    as(ADMIN).put().uri("/api/v1/admin/catalog/banks/{id}", bankId)
      .bodyValue(Map.of("name", "Banco renombrado después del aviso", "active", true))
      .exchange().expectStatus().isOk();
    assertThat(workflow.current(RESTAURANT, chat.id(), null).block().bankOptions()).isEqualTo(offered.bankOptions());
    as(CAJA).post().uri("/api/v1/payments/{id}/confirm", payment.get("id"))
      .header("Idempotency-Key", key()).exchange().expectStatus().isEqualTo(409)
      .expectBody().jsonPath("$.code").isEqualTo("PAYMENT_PROOF_REQUIRED");

    var multipart = new MultipartBodyBuilder();
    multipart.part("file", new ByteArrayResource(pdf) { @Override public String getFilename() { return "prueba.pdf"; } })
      .contentType(MediaType.APPLICATION_PDF);
    as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations/{id}/payment-receipt", chat.id())
      .body(BodyInserters.fromMultipartData(multipart.build())).exchange().expectStatus().isOk();
    assertThat(workflow.current(RESTAURANT, chat.id(), null).block().noticePresent()).isFalse();
    String reply = db.sql("SELECT body FROM conversation_message WHERE conversation_id=:c AND author_type='AGENT' ORDER BY created_at DESC LIMIT 1")
      .bind("c", chat.id()).map((row, meta) -> row.get("body", String.class)).one().block();
    assertThat(reply).contains("verificará").doesNotContain("pago realizado", "elige una cuenta");
    assertThat(payment(orderId).get("status")).isEqualTo("PENDING_VERIFICATION");
    assertCrmAction(chat.id(), orderId, "TRANSFER");
    as(CAJA).get().uri("/api/v1/payments/{id}/receipt", payment.get("id")).exchange().expectStatus().isOk();
    as(OTHER_ADMIN).get().uri("/api/v1/payments/{id}/receipt", payment.get("id")).exchange().expectStatus().isNotFound();

    as(CAJA).post().uri("/api/v1/payments/{id}/reject", payment.get("id"))
      .header("Idempotency-Key", key()).bodyValue(Map.of("reason", "No se lee el valor"))
      .exchange().expectStatus().isOk().expectBody().jsonPath("$.status").isEqualTo("REJECTED");
    assertCrmAction(chat.id(), orderId, null);
    workflow.receipt(RESTAURANT, chat.id(), null, inbound(chat.id()), "nuevo.pdf", "application/pdf", pdf).block();
    assertThat(payment(orderId).get("status")).isEqualTo("PENDING_VERIFICATION");
    assertCrmAction(chat.id(), orderId, "TRANSFER");
    as(CAJA).post().uri("/api/v1/payments/{id}/confirm", payment.get("id"))
      .header("Idempotency-Key", key()).exchange().expectStatus().isOk().expectBody().jsonPath("$.status").isEqualTo("CONFIRMED");
    assertThat(status(orderId)).isEqualTo("ACCEPTED");
    as(ADMIN).delete().uri("/api/v1/admin/transfer-accounts/{id}", accountId).exchange().expectStatus().isNoContent();
    as(ADMIN).delete().uri("/api/v1/admin/transfer-accounts/{id}", alternateAccountId).exchange().expectStatus().isNoContent();
    as(ADMIN).delete().uri("/api/v1/admin/catalog/banks/{id}", bankId).exchange().expectStatus().isNoContent();
    as(ADMIN).delete().uri("/api/v1/admin/catalog/banks/{id}", alternateBankId).exchange().expectStatus().isNoContent();
  }

  @Test
  void optionalTextNoticeDoesNotVerifyOrRequireAnAccountChoice() {
    String bank = (String) createBank("Banco Aviso Opcional").get("id");
    String account = (String) createAccount(bank, "00012345").get("id");
    try {
      var chat = order("PICKUP");
      UUID id = chat.cart().submittedOrderId();
      as(CAJA).post().uri("/api/v1/orders/{id}/transitions", id).header("Idempotency-Key", key())
        .bodyValue(Map.of("targetStatus", "ACCEPTED")).exchange().expectStatus().isOk();
      var transfer = workflow.choose(RESTAURANT, chat.id(), null, "TRANSFER").block();
      assertThat(transfer.bankOptions()).extracting(PaymentWorkflowService.Bank::accountNumber).contains("00012345");
      var notice = workflow.notice(RESTAURANT, chat.id(), null, inbound(chat.id())).block();
      assertThat(notice.noticePresent()).isTrue();
      assertThat(notice.receiptPresent()).isFalse();
      assertThat(notice.status()).isEqualTo("PENDING");
      db.sql("UPDATE payment SET bank_snapshot=(bank_snapshot::jsonb -> 0)::text WHERE order_id=:id")
        .bind("id", id).fetch().rowsUpdated().block();
      var old = workflow.current(RESTAURANT, chat.id(), null).block();
      assertThat(old.bankOptions()).containsExactly(transfer.bankOptions().getFirst());
      assertThat(old.bank()).isEqualTo(transfer.bankOptions().getFirst());
    } finally {
      as(ADMIN).delete().uri("/api/v1/admin/transfer-accounts/{id}", account).exchange().expectStatus().isNoContent();
      as(ADMIN).delete().uri("/api/v1/admin/catalog/banks/{id}", bank).exchange().expectStatus().isNoContent();
    }
  }

  private RagTestChatController.ChatState order(String mode) {
    var chat = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange().expectStatus().isCreated()
      .expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(chat).isNotNull();
    var variant = chat.menu().stream().flatMap(dish -> dish.variants().stream()).filter(v -> v.available()).findFirst().orElseThrow();
    as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations/{id}/cart/items", chat.id())
      .bodyValue(Map.of("variantId", variant.id(), "quantity", 1, "extraOptionIds", List.of(), "removedIngredientIds", List.of(), "instructionIds", List.of()))
      .exchange().expectStatus().isOk();
    as(ADMIN).put().uri("/api/v1/admin/rag-test/conversations/{id}/cart/checkout", chat.id())
      .bodyValue(Map.of("fulfillmentMode", mode, "customerName", "Cliente ficticio", "customerPhone", "0999999999",
        "pickupTime", OffsetDateTime.now().plusHours(1).withNano(0).toString()))
      .exchange().expectStatus().isOk();
    return as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations/{id}/cart/confirm", chat.id())
      .exchange().expectStatus().isOk().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
  }

  private UUID inbound(UUID conversationId) {
    UUID id = UUID.randomUUID();
    db.sql("INSERT INTO conversation_message(id,restaurante_id,conversation_id,author_type,body,correlation_id) VALUES(:id,:r,:c,'CUSTOMER','pago realizado',:corr)")
      .bind("id", id).bind("r", RESTAURANT).bind("c", conversationId).bind("corr", UUID.randomUUID()).fetch().rowsUpdated().block();
    return id;
  }

  private Map<String, Object> payment(UUID orderId) {
    return as(ADMIN).get().uri("/api/v1/payments?orderId=" + orderId).exchange().expectStatus().isOk()
      .expectBody(LIST).returnResult().getResponseBody().getFirst();
  }

  private String status(UUID orderId) {
    return db.sql("SELECT status FROM customer_order WHERE id=:o").bind("o", orderId)
      .map((row, meta) -> row.get("status", String.class)).one().block();
  }
}
