package ec.edu.ups.restaurant.agente;

import static ec.edu.ups.restaurant.agente.ScriptedModel.call;
import static ec.edu.ups.restaurant.agente.ScriptedModel.lastOutput;
import static ec.edu.ups.restaurant.agente.ScriptedModel.text;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import ec.edu.ups.restaurant.support.IntegrationTest;
import ec.edu.ups.restaurant.whatsapp.WhatsAppMessageSender;
import java.time.OffsetDateTime;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.mock.mockito.MockBean;

/**
 * Canal privado de ADMIN sobre el mismo ciclo con funciones de WhatsApp. Los casos de conversación viven en
 * {@link AgentConversationCasesIntegrationTest}; aquí quedan permisos, aislamiento, alergia, formulario y derivación.
 */
class RagTestChatIntegrationTest extends IntegrationTest {
  @MockBean LanguageModelPort languageModel;
  @MockBean WhatsAppMessageSender sender;
  private ScriptedModel model;

  @BeforeEach
  void scriptedModel() {
    model = new ScriptedModel(languageModel);
  }

  @Test
  void adminCanTestTheSameAgentAndRagWithoutUsingWhatsApp() {
    var conversation = start();
    model.script(request -> call("buscar_menu", "{\"consulta\":\"pescado\"}"),
        request -> text("Tenemos " + lastOutput(request).path("datos").path("platos").get(0).path("nombre").asText() + " con pescado."));

    var state = send(conversation.id(), "¿Tienen algo con pescado?");

    assertThat(state.messages()).extracting(RagTestChatController.Message::authorType).containsExactly("CUSTOMER", "AGENT");
    assertThat(state.messages().get(1).body()).isEqualTo("Tenemos Encebollado clásico con pescado.");
    assertThat(state.messages().get(1).trace().calls()).singleElement().satisfies(call -> assertThat(call.name()).isEqualTo("buscar_menu"));
    assertThat(model.context()).contains("Encebollado clásico").doesNotContain("Sopa serrana");
    verify(sender, never()).sendText(any(), any(), any());
  }

  @Test
  void allergyCreatesAHandoffAndStopsFurtherAgentResponses() {
    var conversation = start();
    model.script(request -> text("No debería llamarse."));

    var state = send(conversation.id(), "Tengo alergia al maní, ¿qué me recomiendan?");

    assertThat(state.controlMode()).isEqualTo("HUMAN");
    assertThat(state.messages()).extracting(RagTestChatController.Message::authorType).containsExactly("CUSTOMER", "AGENT");
    assertThat(state.messages().get(1).trace()).isNull();
    Long handoffs = db.sql("SELECT count(*) total FROM human_handoff WHERE restaurante_id='11111111-1111-1111-1111-111111111111' AND conversation_id=:id")
      .bind("id", conversation.id()).map((row, metadata) -> row.get("total", Long.class)).one().block();
    assertThat(handoffs).isEqualTo(1L);

    var later = send(conversation.id(), "¿Sigues ahí?");
    assertThat(later.messages()).extracting(RagTestChatController.Message::authorType).containsExactly("CUSTOMER", "AGENT", "CUSTOMER");
    String status = db.sql("SELECT agent_status FROM conversation_message WHERE conversation_id=:id AND body='¿Sigues ahí?'")
      .bind("id", conversation.id()).map((row, metadata) -> row.get("agent_status", String.class)).one().block();
    assertThat(status).isEqualTo("SKIPPED");
    assertThat(model.requests).isEmpty();
  }

  @Test
  void onlyAdminsCanOpenPrivateRagTests() {
    as(CAJA).post().uri("/api/v1/admin/rag-test/conversations").exchange().expectStatus().isForbidden();
    as(OTHER_ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange().expectStatus().isCreated();
  }

  @Test
  void confirmedConversationCartCreatesAPendingOrderForTheRestaurant() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();
    var variantId = conversation.menu().stream().flatMap(dish -> dish.variants().stream()).filter(ConversationCartService.CatalogVariant::available).findFirst().orElseThrow().id();

    var withItem = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations/{id}/cart/items", conversation.id())
      .bodyValue(Map.of("variantId", variantId, "quantity", 1, "extraOptionIds", java.util.List.of(), "removedIngredientIds", java.util.List.of(), "instructionIds", java.util.List.of()))
      .exchange().expectStatus().isOk().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(withItem).isNotNull();
    assertThat(withItem.cart().items()).hasSize(1);

    as(ADMIN).put().uri("/api/v1/admin/rag-test/conversations/{id}/cart/checkout", conversation.id())
      .bodyValue(Map.of("fulfillmentMode", "PICKUP", "customerName", "Cliente de prueba", "customerPhone", "0999999999", "pickupTime", OffsetDateTime.now().plusHours(1).withNano(0).toString()))
      .exchange().expectStatus().isOk();

    var confirmed = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations/{id}/cart/confirm", conversation.id())
      .exchange().expectStatus().isOk().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(confirmed).isNotNull();
    assertThat(confirmed.cart().status()).isEqualTo("SUBMITTED");
    assertThat(confirmed.cart().submittedOrderId()).isNotNull();
    Long created = db.sql("SELECT count(*) n FROM customer_order WHERE id=:id AND restaurante_id='11111111-1111-1111-1111-111111111111' AND status='PENDING_DECISION'")
      .bind("id", confirmed.cart().submittedOrderId()).map((row, metadata) -> row.get("n", Long.class)).one().block();
    assertThat(created).isEqualTo(1L);
  }

  @Test
  void optionalExtraExclusionRemovesOnlyTheExtraAlreadyInTheCart() {
    var conversation = start();
    var dish = conversation.menu().stream().filter(item -> item.name().equals("Encebollado clásico")).findFirst().orElseThrow();
    var yuca = dish.extras().stream().filter(option -> option.name().toLowerCase().contains("yuca")).findFirst().orElseThrow();
    var withExtra = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations/{id}/cart/items", conversation.id())
      .bodyValue(Map.of("variantId", dish.variants().getFirst().id(), "quantity", 1,
        "extraOptionIds", java.util.List.of(yuca.id()), "removedIngredientIds", java.util.List.of(), "instructionIds", java.util.List.of()))
      .exchange().expectStatus().isOk().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(withExtra.cart().items().getFirst().options()).extracting(ConversationCartService.CartOption::name).contains(yuca.name());
    model.script(request -> call("editar_unidad", """
        {"unidad":1,"agregar_extras":[],"quitar_extras":[],"sin":["yuca"],"restaurar":[]}"""),
        request -> text("Quité la porción de yuca. Tu encebollado queda en $" + lastOutput(request).path("datos").path("carrito").path("total").asText() + "."));

    var changed = send(conversation.id(), "pero sin yuca");

    assertThat(changed.cart().items()).hasSize(1);
    assertThat(changed.cart().items().getFirst().options()).isEmpty();
    assertThat(changed.cart().subtotal()).isEqualByComparingTo("5.50");
    assertThat(changed.messages().getLast().body()).contains("$5.50");
  }

  @Test
  void acceptingAnOfferedCustomizationConsultationOpensHumanHandoff() {
    var conversation = start();
    model.script(request -> call("agregar_unidades", """
        {"items":[{"plato":"Encebollado clásico","variante":null,"cantidad":1,"extras":[],"sin":["cilantro"]}]}"""),
        request -> text("No puedo confirmar el encebollado sin cilantro. ¿Quieres que una persona del restaurante lo revise?"));
    var offered = send(conversation.id(), "Quiero un encebollado sin cilantro");
    assertThat(offered.cart().items()).isEmpty();
    assertThat(offered.messages().getLast().trace().calls()).singleElement().satisfies(call -> assertThat(call.code()).isEqualTo("OPCION_NO_PERMITIDA"));

    model.script(request -> call("derivar_a_persona", "{\"motivo\":\"Personalización no configurada: sin cilantro\"}"),
        request -> text("Listo, una persona del restaurante revisará tu solicitud y continuará contigo por este chat."));
    var accepted = send(conversation.id(), "sí");
    assertThat(accepted.controlMode()).isEqualTo("HUMAN");
    assertThat(accepted.messages().getLast().body()).contains("una persona del restaurante revisará");
    Long handoffs = db.sql("SELECT count(*) total FROM human_handoff WHERE restaurante_id='11111111-1111-1111-1111-111111111111' AND conversation_id=:id AND status='OPEN'")
      .bind("id", conversation.id()).map((row, metadata) -> row.get("total", Long.class)).one().block();
    assertThat(handoffs).isEqualTo(1L);
  }

  private RagTestChatController.ChatState start() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();
    return conversation;
  }

  private RagTestChatController.ChatState send(java.util.UUID conversationId, String body) {
    return as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations/{id}/messages", conversationId)
      .bodyValue(Map.of("body", body)).exchange().expectStatus().isOk()
      .expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
  }
}
