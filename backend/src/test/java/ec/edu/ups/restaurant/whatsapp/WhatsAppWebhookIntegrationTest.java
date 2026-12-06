package ec.edu.ups.restaurant.whatsapp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static ec.edu.ups.restaurant.agente.ScriptedModel.call;
import static ec.edu.ups.restaurant.agente.ScriptedModel.text;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ec.edu.ups.restaurant.agente.LanguageModelPort;
import ec.edu.ups.restaurant.agente.ScriptedModel;
import ec.edu.ups.restaurant.common.ApiException;
import ec.edu.ups.restaurant.support.IntegrationTest;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import reactor.core.publisher.Mono;

class WhatsAppWebhookIntegrationTest extends IntegrationTest {
  private static final String SECRET = "webhook-integration-secret";
  private static final String VERIFY = "webhook-integration-verify";
  private static final String PHONE = "test-phone-1";
  private static final String ACCOUNT = "test-account-1";
  private static final String RESTAURANT = "11111111-1111-1111-1111-111111111111";
  private static final String FROM = "593999111222";
  private static final String FROM_ALLERGY = "593999111223";

  @MockBean LanguageModelPort languageModel;
  @MockBean WhatsAppMessageSender sender;
  private ScriptedModel model;

  @BeforeEach
  void scriptedModel() {
    model = new ScriptedModel(languageModel);
  }

  @DynamicPropertySource
  static void whatsapp(DynamicPropertyRegistry registry) {
    registry.add("app.whatsapp.verify-token", () -> VERIFY);
    registry.add("app.whatsapp.app-secret", () -> SECRET);
    registry.add("app.whatsapp.phone-number-id", () -> PHONE);
    registry.add("app.whatsapp.business-account-id", () -> ACCOUNT);
    registry.add("app.whatsapp.restaurant-id", () -> RESTAURANT);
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

    verify(sender).sendText(PHONE, from, reply);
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
}
