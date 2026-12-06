package ec.edu.ups.restaurant.whatsapp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ec.edu.ups.restaurant.agente.LanguageModelPort;
import ec.edu.ups.restaurant.agente.LanguageModelPort.AgentContext;
import ec.edu.ups.restaurant.support.IntegrationTest;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import reactor.core.publisher.Mono;

// Orquestador anterior: se conserva en verde hasta reemplazar estas pruebas por el ciclo con funciones (paso d).
@org.springframework.test.context.TestPropertySource(properties = "app.agent.mode=legacy")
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
    when(languageModel.reply(any())).thenReturn(Mono.just("Tenemos encebollado clásico con pescado."));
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
    ArgumentCaptor<AgentContext> context = ArgumentCaptor.forClass(AgentContext.class);
    verify(languageModel, times(1)).reply(context.capture());
    assertThat(context.getValue().menuFacts()).extracting(LanguageModelPort.MenuFact::name).contains("Encebollado clásico").doesNotContain("Sopa serrana");
    verify(sender, times(1)).sendText(eq(PHONE), eq(FROM), anyString());
  }

  @Test
  void anAllergyCreatesAHandoffWithoutCallingTheModel() throws Exception {
    String inbound = "wamid.allergy." + UUID.randomUUID();
    String outbound = "wamid.handoff." + UUID.randomUUID();
    String payload = payload(inbound, "Soy alérgico al maní, ¿qué puedo comer?", "text", FROM_ALLERGY);
    when(sender.sendText(eq(PHONE), eq(FROM_ALLERGY), anyString())).thenReturn(Mono.just(new WhatsAppMessageSender.SentMessage(outbound)));

    post(payload).expectStatus().isOk();

    Long handoffs = db.sql("SELECT count(*) c FROM human_handoff h JOIN conversation c ON c.id=h.conversation_id AND c.restaurante_id=h.restaurante_id "
        + "WHERE h.restaurante_id=:r AND c.external_channel='WHATSAPP' AND c.external_thread_id=:thread AND h.reason='Mención de alergia'")
      .bind("r", UUID.fromString(RESTAURANT)).bind("thread", FROM_ALLERGY).map((row, metadata) -> row.get("c", Long.class)).one().block();
    assertThat(handoffs).isEqualTo(1L);
    verify(languageModel, never()).reply(any());
    verify(sender).sendText(eq(PHONE), eq(FROM_ALLERGY), anyString());
  }

  @Test
  void whatsappOrderStartsTheConversationalCheckoutWithoutCallingTheModel() throws Exception {
    String inbound = "wamid.order." + UUID.randomUUID();
    String outbound = "wamid.order.reply." + UUID.randomUUID();
    String payload = payload(inbound, "Quiero un encebollado sin cebolla y una limonada", "text");
    when(sender.sendText(eq(PHONE), eq(FROM), anyString())).thenReturn(Mono.just(new WhatsAppMessageSender.SentMessage(outbound)));

    post(payload).expectStatus().isOk();

    String response = db.sql("SELECT body FROM conversation_message WHERE restaurante_id=:r AND external_message_id=:m")
      .bind("r", UUID.fromString(RESTAURANT)).bind("m", outbound).map((row, metadata) -> row.get("body", String.class)).one().block();
    String phone = db.sql("SELECT COALESCE(cc.customer_phone,'') phone FROM conversation_cart cc JOIN conversation c ON c.id=cc.conversation_id AND c.restaurante_id=cc.restaurante_id WHERE cc.restaurante_id=:r AND c.external_channel='WHATSAPP' AND c.external_thread_id=:thread")
      .bind("r", UUID.fromString(RESTAURANT)).bind("thread", FROM).map((row, metadata) -> row.get("phone", String.class)).one().block();
    assertThat(response).contains("retiro").contains("entrega");
    assertThat(phone).isEmpty();
    verify(languageModel, never()).reply(any());
  }

  @Test
  void whatsappExecutesValidatedStructuredIntent() throws Exception {
    String from = "593999111224";
    String outbound = "wamid.structured.reply." + UUID.randomUUID();
    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "ADD", java.util.List.of(new LanguageModelPort.IntentItem("Encebollado clásico", 1, java.util.List.of("Cebolla"))),
      null, null, null, null, null, null)));
    when(sender.sendText(eq(PHONE), eq(from), anyString())).thenReturn(Mono.just(new WhatsAppMessageSender.SentMessage(outbound)));
    post(payload("wamid.structured." + UUID.randomUUID(), "Me pones el encebollado sin la cebolla", "text", from)).expectStatus().isOk();

    String option = db.sql("SELECT o.name_snapshot FROM conversation_cart_item_option o JOIN conversation_cart_item i ON i.id=o.cart_item_id "
        + "JOIN conversation_cart cc ON cc.id=i.cart_id JOIN conversation c ON c.id=cc.conversation_id "
        + "WHERE cc.restaurante_id=:r AND c.external_channel='WHATSAPP' AND c.external_thread_id=:thread AND o.option_type='REMOVED_INGREDIENT'")
      .bind("r", UUID.fromString(RESTAURANT)).bind("thread", from)
      .map((row, metadata) -> row.get("name_snapshot", String.class)).one().block();
    assertThat(option).isEqualTo("Cebolla");
    verify(languageModel).interpret(any());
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
