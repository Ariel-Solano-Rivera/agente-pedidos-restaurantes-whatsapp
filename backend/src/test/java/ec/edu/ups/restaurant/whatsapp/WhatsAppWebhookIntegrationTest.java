package ec.edu.ups.restaurant.whatsapp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static ec.edu.ups.restaurant.agente.ScriptedModel.call;
import static ec.edu.ups.restaurant.agente.ScriptedModel.text;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ec.edu.ups.restaurant.agente.LanguageModelPort;
import ec.edu.ups.restaurant.agente.ConversationCartService;
import ec.edu.ups.restaurant.agente.OrderConfirmationButtonService;
import ec.edu.ups.restaurant.agente.ScriptedModel;
import ec.edu.ups.restaurant.common.ApiException;
import ec.edu.ups.restaurant.support.IntegrationTest;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;

class WhatsAppWebhookIntegrationTest extends IntegrationTest {
  private static final String SECRET = "webhook-integration-secret";
  private static final String VERIFY = "webhook-integration-verify";
  private static final String PHONE = "test-phone-1";
  private static final String ACCOUNT = "test-account-1";
  private static final String KAPSO_PHONE = "597907523413541";
  private static final String KAPSO_SECRET = "kapso-webhook-test-secret";
  private static final String RESTAURANT = "11111111-1111-1111-1111-111111111111";
  private static final String FROM = "593999111222";
  private static final String FROM_ALLERGY = "593999111223";

  @MockBean LanguageModelPort languageModel;
  @MockBean WhatsAppMessageSender sender;
  @Autowired ConversationCartService carts;
  private ScriptedModel model;

  @BeforeEach
  void scriptedModel() {
    model = new ScriptedModel(languageModel);
    db.sql("UPDATE operation_settings SET bot_enabled=true WHERE restaurante_id=:r")
      .bind("r", UUID.fromString(RESTAURANT)).fetch().rowsUpdated().block();
    openEveryDay(java.util.UUID.fromString(RESTAURANT));
  }

  @Test
  void manualModeReceivesAndSendsThroughCrmWithoutCallingDinia() throws Exception {
    String from = "593999" + (100000 + new java.util.Random().nextInt(800000));
    String inbound = "wamid.manual." + UUID.randomUUID();
    String outbound = "wamid.staff." + UUID.randomUUID();
    String idempotency = UUID.randomUUID().toString();
    try {
      as(CAJA).put().uri("/api/v1/admin/operation/bot").bodyValue(Map.of("enabled", false))
        .exchange().expectStatus().isForbidden();
      as(ADMIN).put().uri("/api/v1/admin/operation/bot").bodyValue(Map.of("enabled", false))
        .exchange().expectStatus().isOk().expectBody().jsonPath("$.enabled").isEqualTo(false);
      as(OTHER_ADMIN).get().uri("/api/v1/operation/bot").exchange().expectStatus().isOk()
        .expectBody().jsonPath("$.enabled").isEqualTo(true);
      post(payload(inbound, "Hola, quisiera consultar el menú", "text", from)).expectStatus().isOk();
      assertThat(status(inbound)).isEqualTo("SKIPPED");
      assertThat(model.requests).isEmpty();

      UUID conversation = db.sql("SELECT id FROM conversation WHERE restaurante_id=:r AND external_thread_id=:thread")
        .bind("r", UUID.fromString(RESTAURANT)).bind("thread", from)
        .map((row, meta) -> row.get("id", UUID.class)).one().block();
      UUID handoff = db.sql("SELECT id FROM human_handoff WHERE restaurante_id=:r AND conversation_id=:c AND status='OPEN'")
        .bind("r", UUID.fromString(RESTAURANT)).bind("c", conversation)
        .map((row, meta) -> row.get("id", UUID.class)).one().block();
      assertThat(handoff).isNotNull();
      as(ADMIN).post().uri("/api/v1/handoffs/" + handoff + "/claim").exchange().expectStatus().isNoContent();
      when(sender.sendText(eq(PHONE), eq(from), eq("Hola, tenemos encebollado y limonada.")))
        .thenReturn(Mono.just(new WhatsAppMessageSender.SentMessage(outbound)));
      String route = "/api/v1/crm/conversations/" + conversation + "/messages";
      as(ADMIN).post().uri(route).header("Idempotency-Key", idempotency)
        .bodyValue(Map.of("body", "Hola, tenemos encebollado y limonada."))
        .exchange().expectStatus().isCreated().expectBody().jsonPath("$.deliveryStatus").isEqualTo("SENT");
      as(ADMIN).post().uri(route).header("Idempotency-Key", idempotency)
        .bodyValue(Map.of("body", "Hola, tenemos encebollado y limonada."))
        .exchange().expectStatus().isCreated().expectBody().jsonPath("$.deliveryStatus").isEqualTo("SENT");
      verify(sender, times(1)).sendText(eq(PHONE), eq(from), eq("Hola, tenemos encebollado y limonada."));
      as(ADMIN).post().uri("/api/v1/handoffs/" + handoff + "/release").exchange()
        .expectStatus().isEqualTo(409).expectBody().jsonPath("$.code").isEqualTo("BOT_DISABLED");
    } finally {
      as(ADMIN).put().uri("/api/v1/admin/operation/bot").bodyValue(Map.of("enabled", true))
        .exchange().expectStatus().isOk();
    }
  }

  @DynamicPropertySource
  static void whatsapp(DynamicPropertyRegistry registry) {
    registry.add("app.whatsapp.verify-token", () -> VERIFY);
    registry.add("app.whatsapp.app-secret", () -> SECRET);
    registry.add("app.whatsapp.phone-number-id", () -> PHONE);
    registry.add("app.whatsapp.business-account-id", () -> ACCOUNT);
    registry.add("app.whatsapp.restaurant-id", () -> RESTAURANT);
    registry.add("app.kapso.phone-number-id", () -> KAPSO_PHONE);
    registry.add("app.kapso.restaurant-id", () -> RESTAURANT);
    registry.add("app.kapso.webhook-secret", () -> KAPSO_SECRET);
  }

  @Test
  void kapsoRawMetaWebhookValidatesItsOwnSignatureAndDeduplicatesMessages() throws Exception {
    String from = "593999" + (100000 + new java.util.Random().nextInt(800000));
    String inbound = "wamid.kapso." + UUID.randomUUID();
    String payload = payload(inbound, "Hola desde Kapso", "text", from)
      .replace("\"phone_number_id\":\"" + PHONE + "\"", "\"phone_number_id\":\"" + KAPSO_PHONE + "\"");
    try {
      as(ADMIN).put().uri("/api/v1/admin/operation/bot").bodyValue(Map.of("enabled", false))
        .exchange().expectStatus().isOk();
      client.post().uri("/webhooks/kapso").contentType(MediaType.APPLICATION_JSON)
        .header("X-Webhook-Signature", kapsoSignature(payload)).bodyValue(payload).exchange().expectStatus().isOk();
      client.post().uri("/webhooks/kapso").contentType(MediaType.APPLICATION_JSON)
        .header("X-Webhook-Signature", kapsoSignature(payload)).bodyValue(payload).exchange().expectStatus().isOk();
      Integer count = db.sql("SELECT count(*) AS count FROM conversation_message WHERE external_message_id=:id")
        .bind("id", inbound).map((row, meta) -> row.get("count", Long.class).intValue()).one().block();
      assertThat(count).isEqualTo(1);
      String kapsoId = "wamid.kapso.v2." + UUID.randomUUID();
      String kapsoEvent = "{\"phone_number_id\":\"" + KAPSO_PHONE + "\",\"message\":{\"id\":\"" + kapsoId
        + "\",\"from\":\"" + from + "\",\"type\":\"text\",\"text\":{\"body\":\"Hola en v2\"},"
        + "\"kapso\":{\"direction\":\"inbound\"}},\"conversation\":{\"phone_number\":\"" + from
        + "\",\"contact_name\":\"Cliente Kapso\"}}";
      client.post().uri("/webhooks/kapso").contentType(MediaType.APPLICATION_JSON)
        .header("X-Webhook-Event", "whatsapp.message.received")
        .header("X-Webhook-Signature", kapsoSignature(kapsoEvent)).bodyValue(kapsoEvent).exchange().expectStatus().isOk();
      Integer v2Count = db.sql("SELECT count(*) AS count FROM conversation_message WHERE external_message_id=:id")
        .bind("id", kapsoId).map((row, meta) -> row.get("count", Long.class).intValue()).one().block();
      assertThat(v2Count).isEqualTo(1);
      assertThat(model.requests).isEmpty();
      client.post().uri("/webhooks/kapso").contentType(MediaType.APPLICATION_JSON)
        .header("X-Webhook-Signature", "00".repeat(32)).bodyValue(payload).exchange().expectStatus().isUnauthorized();
      String wrongPhone = payload.replace("\"phone_number_id\":\"" + KAPSO_PHONE + "\"", "\"phone_number_id\":\"other\"");
      client.post().uri("/webhooks/kapso").contentType(MediaType.APPLICATION_JSON)
        .header("X-Webhook-Signature", kapsoSignature(wrongPhone)).bodyValue(wrongPhone).exchange()
        .expectStatus().isBadRequest().expectBody().jsonPath("$.code").isEqualTo("KAPSO_PHONE_MISMATCH");
    } finally {
      as(ADMIN).put().uri("/api/v1/admin/operation/bot").bodyValue(Map.of("enabled", true))
        .exchange().expectStatus().isOk();
    }
  }

  private static String kapsoSignature(String payload) throws Exception {
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(KAPSO_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void verifiesTheCallbackWithoutBasicAuthentication() {
    client.get().uri(builder -> builder.path("/webhooks/whatsapp")
        .queryParam("hub.mode", "subscribe").queryParam("hub.verify_token", VERIFY).queryParam("hub.challenge", "12345").build())
      .exchange().expectStatus().isOk().expectBody(String.class).isEqualTo("12345");
    client.get().uri(builder -> builder.path("/webhooks/whatsapp")
        .queryParam("hub.mode", "subscribe").queryParam("hub.verify_token", "wrong").queryParam("hub.challenge", "12345").build())
      .exchange().expectStatus().isForbidden();
  }

  @Test
  void rejectsAnInvalidSignature() {
    String payload = payload("wamid.invalid." + UUID.randomUUID(), "Hola", "text");
    client.post().uri("/webhooks/whatsapp").contentType(MediaType.APPLICATION_JSON)
      .header("X-Hub-Signature-256", "sha256=00").bodyValue(payload).exchange()
      .expectStatus().isUnauthorized().expectBody().jsonPath("$.code").isEqualTo("WHATSAPP_SIGNATURE_INVALID");
  }

  @Test
  void customerCanRestartTheSameWhatsAppChatWithoutErasingOrdersOrUsingOldContext() throws Exception {
    String from = "593999" + (100000 + new java.util.Random().nextInt(800000));
    model.script(request -> call("agregar_unidades", """
        {"items":[{"plato":"Encebollado clásico","variante":null,"cantidad":1,"extras":[],"sin":[]}]}
        """), request -> text("Agregué tu encebollado."), request -> text("¿Qué deseas consultar?"));
    when(sender.sendText(eq(PHONE), eq(from), anyString())).thenAnswer(invocation ->
      Mono.just(new WhatsAppMessageSender.SentMessage("wamid.restart.reply." + UUID.randomUUID())));

    post(payload("wamid.restart.before." + UUID.randomUUID(), "Quiero un encebollado", "text", from)).expectStatus().isOk();
    assertThat(cartUnits(from)).hasSize(1);
    post(payload("wamid.restart.command." + UUID.randomUUID(), "reiniciar conversación", "text", from)).expectStatus().isOk();
    assertThat(cartUnits(from)).isEmpty();
    post(payload("wamid.restart.after." + UUID.randomUUID(), "Hola de nuevo", "text", from)).expectStatus().isOk();

    assertThat(model.requests).hasSize(3);
    String context = ((LanguageModelPort.UserInput) model.requests.get(2).transcript().getFirst()).text();
    assertThat(context).contains("Carrito: vacío").doesNotContain("Quiero un encebollado");
  }

  @Test
  void storesRetrievesRepliesAndDeduplicatesAnInboundMessage() throws Exception {
    String inbound = "wamid.in." + UUID.randomUUID();
    String outbound = "wamid.out." + UUID.randomUUID();
    String payload = payload(inbound, "¿Tienen algo con pescado?", "text");
    model.script(request -> text("Tenemos encebollado clásico con pescado."));
    when(sender.sendText(eq(PHONE), eq(FROM), anyString())).thenReturn(Mono.just(new WhatsAppMessageSender.SentMessage(outbound)));

    post(payload).expectStatus().isOk();
    post(payload).expectStatus().isOk();

    Long inboundRows = db.sql("SELECT count(*) c FROM conversation_message WHERE restaurante_id=:r AND external_message_id=:m AND author_type='CUSTOMER'")
      .bind("r", UUID.fromString(RESTAURANT)).bind("m", inbound).map((row, metadata) -> row.get("c", Long.class)).one().block();
    Long outboundRows = db.sql("SELECT count(*) c FROM conversation_message WHERE restaurante_id=:r AND external_message_id=:m AND author_type='AGENT'")
      .bind("r", UUID.fromString(RESTAURANT)).bind("m", outbound).map((row, metadata) -> row.get("c", Long.class)).one().block();
    String status = db.sql("SELECT agent_status FROM conversation_message WHERE restaurante_id=:r AND external_message_id=:m")
      .bind("r", UUID.fromString(RESTAURANT)).bind("m", inbound).map((row, metadata) -> row.get("agent_status", String.class)).one().block();
    assertThat(inboundRows).isEqualTo(1L);
    assertThat(outboundRows).isEqualTo(1L);
    assertThat(status).isEqualTo("RESPONDED");
    assertThat(model.requests).hasSize(1);
    assertThat(model.context()).contains("Encebollado clásico").doesNotContain("Sopa serrana");
    verify(sender, times(1)).sendText(eq(PHONE), eq(FROM), anyString());
  }

  @Test
  void anAllergyCreatesAHandoffWithoutCallingTheModel() throws Exception {
    String inbound = "wamid.allergy." + UUID.randomUUID();
    String outbound = "wamid.handoff." + UUID.randomUUID();
    String payload = payload(inbound, "Soy alérgico al maní, ¿qué puedo comer?", "text", FROM_ALLERGY);
    model.script(request -> text("No debería llamarse."));
    when(sender.sendText(eq(PHONE), eq(FROM_ALLERGY), anyString())).thenReturn(Mono.just(new WhatsAppMessageSender.SentMessage(outbound)));

    post(payload).expectStatus().isOk();

    Long handoffs = db.sql("SELECT count(*) c FROM human_handoff h JOIN conversation c ON c.id=h.conversation_id AND c.restaurante_id=h.restaurante_id "
        + "WHERE h.restaurante_id=:r AND c.external_channel='WHATSAPP' AND c.external_thread_id=:thread AND h.reason='Mención de alergia'")
      .bind("r", UUID.fromString(RESTAURANT)).bind("thread", FROM_ALLERGY).map((row, metadata) -> row.get("c", Long.class)).one().block();
    assertThat(handoffs).isEqualTo(1L);
    assertThat(model.requests).isEmpty();
    verify(sender).sendText(eq(PHONE), eq(FROM_ALLERGY), anyString());
  }

  @Test
  void whatsappUsesTheSameFunctionLoopAndSendsOnlyTheReply() throws Exception {
    String from = "593999111225";
    String outbound = "wamid.loop.reply." + UUID.randomUUID();
    String reply = "Agregué un encebollado clásico sin cebolla y una limonada. ¿Lo retiras o te lo enviamos a domicilio?";
    model.script(request -> call("agregar_unidades", """
        {"items":[{"plato":"Encebollado clásico","variante":null,"cantidad":1,"extras":[],"sin":["Cebolla"]},
                  {"plato":"Limonada","variante":null,"cantidad":1,"extras":[],"sin":[]}]}"""),
        request -> text(reply));
    when(sender.sendText(eq(PHONE), eq(from), anyString())).thenReturn(Mono.just(new WhatsAppMessageSender.SentMessage(outbound)));

    post(payload("wamid.loop." + UUID.randomUUID(), "Quiero un encebollado sin cebolla y una limonada", "text", from)).expectStatus().isOk();

    verify(sender).sendText(eq(PHONE), eq(from), argThat(body -> body.startsWith("Hola, soy Dinia, tu mesera virtual") && body.endsWith(reply)));
    assertThat(cartUnits(from)).containsExactly("Encebollado clásico:Cebolla", "Limonada:");
    Long linked = db.sql("SELECT count(*) c FROM agent_tool_call t JOIN conversation_message m ON m.id=t.reply_message_id "
        + "WHERE t.restaurante_id=:r AND m.external_message_id=:m AND t.tool_name='agregar_unidades' AND t.result_code='OK'")
      .bind("r", UUID.fromString(RESTAURANT)).bind("m", outbound).map((row, metadata) -> row.get("c", Long.class)).one().block();
    Long turns = db.sql("SELECT count(*) c FROM agent_turn t JOIN conversation_message m ON m.id=t.reply_message_id WHERE t.restaurante_id=:r AND m.external_message_id=:m")
      .bind("r", UUID.fromString(RESTAURANT)).bind("m", outbound).map((row, metadata) -> row.get("c", Long.class)).one().block();
    assertThat(linked).isEqualTo(1L);
    assertThat(turns).isEqualTo(1L);
  }

  @Test
  void sendsSummaryAsOneButtonAndConfirmsTheMatchingClickOnlyOnce() throws Exception {
    String from = "593999" + (100000 + new java.util.Random().nextInt(800000));
    when(sender.sendText(eq(PHONE), eq(from), anyString()))
      .thenAnswer(inv -> Mono.just(new WhatsAppMessageSender.SentMessage("wamid.text." + UUID.randomUUID())));
    when(sender.sendConfirmation(eq(PHONE), eq(from), anyString(), anyString()))
      .thenAnswer(inv -> Mono.just(new WhatsAppMessageSender.SentMessage("wamid.button." + UUID.randomUUID())));
    model.script(request -> text("Hola, ¿qué deseas pedir?"));
    post(payload("wamid.hello." + UUID.randomUUID(), "Hola", "text", from)).expectStatus().isOk();
    UUID conversationId = db.sql("SELECT id FROM conversation WHERE restaurante_id=:r AND external_thread_id=:thread")
      .bind("r", UUID.fromString(RESTAURANT)).bind("thread", from)
      .map((row, meta) -> row.get("id", UUID.class)).one().block();
    var variant = carts.catalog(UUID.fromString(RESTAURANT)).block().stream().flatMap(dish -> dish.variants().stream())
      .filter(ConversationCartService.CatalogVariant::available).findFirst().orElseThrow();
    carts.add(UUID.fromString(RESTAURANT), conversationId,
      new ConversationCartService.AddItem(variant.id(), 1, List.of(), List.of(), List.of())).block();
    var ready = carts.checkout(UUID.fromString(RESTAURANT), conversationId,
      new ConversationCartService.Checkout("PICKUP", "Cliente de prueba", "+593999111222",
        java.time.OffsetDateTime.now(carts.restaurantZone(UUID.fromString(RESTAURANT)).block()).plusMinutes(5).withNano(0),
        null, null, null)).block();
    String total = ready.total().setScale(2).toPlainString();
    model.script(request -> text("Resumen de tu pedido. Total $" + total + ". ¿Confirmas?"));
    post(payload("wamid.summary." + UUID.randomUUID(), "Muéstrame el resumen", "text", from)).expectStatus().isOk();
    ArgumentCaptor<String> action = ArgumentCaptor.forClass(String.class);
    verify(sender).sendConfirmation(eq(PHONE), eq(from), argThat(body -> body.startsWith("Para confirmar, pulsa el botón «Confirmar pedido» de este mensaje.\n\n") && body.contains(total)), action.capture());
    UUID summaryId = OrderConfirmationButtonService.summaryId(action.getValue());
    assertThat(summaryId).isNotNull();
    int callsBeforeClick = model.requests.size();

    String click = buttonPayload("wamid.click." + UUID.randomUUID(), from, action.getValue());
    post(click).expectStatus().isOk();
    post(click).expectStatus().isOk();
    var confirmed = carts.cart(UUID.fromString(RESTAURANT), conversationId).block();
    assertThat(confirmed.status()).isEqualTo("SUBMITTED");
    assertThat(model.requests).hasSize(callsBeforeClick);
    Long count = db.sql("SELECT count(*) n FROM customer_order WHERE id=:id AND status='PENDING_DECISION'")
      .bind("id", confirmed.submittedOrderId()).map((row, meta) -> row.get("n", Long.class)).one().block();
    assertThat(count).isEqualTo(1L);
    verify(sender).sendText(eq(PHONE), eq(from), argThat(body -> body.contains("pendiente de aceptación")));
  }

  @Test
  void aRetriedMessageDoesNotRepeatTheFunctionsItAlreadyApplied() throws Exception {
    String from = "593999111226";
    String inbound = "wamid.retry." + UUID.randomUUID();
    String lemonade = """
        {"items":[{"plato":"Limonada","variante":null,"cantidad":1,"extras":[],"sin":[]}]}""";
    AtomicInteger calls = new AtomicInteger();
    doAnswer(invocation -> switch (calls.incrementAndGet()) {
      case 1, 3 -> Mono.just(call("agregar_unidades", lemonade));
      case 2 -> Mono.error(new ApiException(HttpStatus.BAD_GATEWAY, "LLM_REQUEST_FAILED", "Fallo simulado del proveedor"));
      default -> Mono.just(text("Agregué una limonada de $1.50. ¿Algo más?"));
    }).when(languageModel).next(any());
    when(sender.sendText(eq(PHONE), eq(from), anyString())).thenReturn(Mono.just(new WhatsAppMessageSender.SentMessage("wamid.retry.reply." + UUID.randomUUID())));
    String payload = payload(inbound, "Agrégame una limonada", "text", from);

    post(payload).expectStatus().is5xxServerError();
    assertThat(status(inbound)).isEqualTo("FAILED_RETRYABLE");
    assertThat(cartUnits(from)).containsExactly("Limonada:");

    post(payload).expectStatus().isOk();
    assertThat(status(inbound)).isEqualTo("RESPONDED");
    assertThat(cartUnits(from)).containsExactly("Limonada:");
    List<String> codes = db.sql("SELECT t.result_code FROM agent_tool_call t JOIN conversation_message m ON m.id=t.message_id WHERE m.external_message_id=:m ORDER BY t.seq")
      .bind("m", inbound).map((row, metadata) -> row.get("result_code", String.class)).all().collectList().block();
    assertThat(codes).containsExactly("OK", "YA_APLICADO");
  }

  private String status(String inbound) {
    return db.sql("SELECT agent_status FROM conversation_message WHERE restaurante_id=:r AND external_message_id=:m")
      .bind("r", UUID.fromString(RESTAURANT)).bind("m", inbound).map((row, metadata) -> row.get("agent_status", String.class)).one().block();
  }

  /** Unidades del carrito de un número, como «plato:retirados». */
  private List<String> cartUnits(String from) {
    return db.sql("SELECT i.dish_name_snapshot dish, COALESCE(string_agg(o.name_snapshot, ',' ORDER BY o.name_snapshot) FILTER (WHERE o.option_type='REMOVED_INGREDIENT'),'') removed "
        + "FROM conversation_cart_item i JOIN conversation_cart cc ON cc.id=i.cart_id JOIN conversation c ON c.id=cc.conversation_id AND c.restaurante_id=cc.restaurante_id "
        + "LEFT JOIN conversation_cart_item_option o ON o.cart_item_id=i.id WHERE cc.restaurante_id=:r AND c.external_channel='WHATSAPP' AND c.external_thread_id=:thread "
        + "GROUP BY i.id,i.dish_name_snapshot,i.unit_number ORDER BY i.unit_number")
      .bind("r", UUID.fromString(RESTAURANT)).bind("thread", from)
      .map((row, metadata) -> row.get("dish", String.class) + ":" + row.get("removed", String.class)).all().collectList().block();
  }

  private org.springframework.test.web.reactive.server.WebTestClient.ResponseSpec post(String payload) throws Exception {
    return client.post().uri("/webhooks/whatsapp").contentType(MediaType.APPLICATION_JSON)
      .header("X-Hub-Signature-256", signature(payload)).bodyValue(payload).exchange();
  }

  private static String signature(String payload) throws Exception {
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    return "sha256=" + HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
  }

  private static String payload(String id, String body, String type) {
    return payload(id, body, type, FROM);
  }

  private static String payload(String id, String body, String type, String from) {
    String content = "text".equals(type) ? "\"text\":{\"body\":\"" + body + "\"}" : "\"" + type + "\":{\"id\":\"media-1\"}";
    return "{\"object\":\"whatsapp_business_account\",\"entry\":[{\"id\":\"" + ACCOUNT + "\",\"changes\":[{\"field\":\"messages\",\"value\":{"
      + "\"messaging_product\":\"whatsapp\",\"metadata\":{\"display_phone_number\":\"15551862865\",\"phone_number_id\":\"" + PHONE + "\"},"
      + "\"contacts\":[{\"profile\":{\"name\":\"Cliente de prueba\"},\"wa_id\":\"" + from + "\"}],"
      + "\"messages\":[{\"from\":\"" + from + "\",\"id\":\"" + id + "\",\"timestamp\":\"1758254144\",\"type\":\"" + type + "\"," + content + "}]}}]}]}";
  }

  private static String buttonPayload(String id, String from, String actionId) {
    return "{\"object\":\"whatsapp_business_account\",\"entry\":[{\"id\":\"" + ACCOUNT + "\",\"changes\":[{\"field\":\"messages\",\"value\":{"
      + "\"metadata\":{\"phone_number_id\":\"" + PHONE + "\"},\"contacts\":[{\"wa_id\":\"" + from + "\",\"profile\":{\"name\":\"Cliente de prueba\"}}],"
      + "\"messages\":[{\"from\":\"" + from + "\",\"id\":\"" + id + "\",\"type\":\"interactive\","
      + "\"interactive\":{\"type\":\"button_reply\",\"button_reply\":{\"id\":\"" + actionId + "\",\"title\":\"Confirmar pedido\"}}}]}}]}]}";
  }
}
