package ec.edu.ups.restaurant.agente;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ec.edu.ups.restaurant.agente.LanguageModelPort.AgentContext;
import ec.edu.ups.restaurant.support.IntegrationTest;
import java.time.OffsetDateTime;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.mock.mockito.MockBean;
import reactor.core.publisher.Mono;

// Orquestador anterior: se conserva en verde hasta reemplazar estas pruebas por el ciclo con funciones (paso d).
@org.springframework.test.context.TestPropertySource(properties = "app.agent.mode=legacy")
class RagTestChatIntegrationTest extends IntegrationTest {
  @MockBean LanguageModelPort languageModel;

  @Test
  void adminCanTestTheSameAgentAndRagWithoutUsingWhatsApp() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();

    when(languageModel.reply(any())).thenReturn(Mono.just("Tenemos encebollado clásico con pescado."));
    var state = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations/{id}/messages", conversation.id())
      .bodyValue(Map.of("body", "¿Tienen algo con pescado?")).exchange()
      .expectStatus().isOk().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();

    assertThat(state).isNotNull();
    assertThat(state.messages()).extracting(RagTestChatController.Message::authorType).containsExactly("CUSTOMER", "AGENT");
    assertThat(state.messages().get(1).body()).isEqualTo("Tenemos encebollado clásico con pescado.");
    ArgumentCaptor<AgentContext> context = ArgumentCaptor.forClass(AgentContext.class);
    verify(languageModel).reply(context.capture());
    assertThat(context.getValue().menuFacts()).extracting(LanguageModelPort.MenuFact::name).contains("Encebollado clásico").doesNotContain("Sopa serrana");
  }

  @Test
  void removableIngredientsAnswerUsesCurrentMenuAndIncludesFish() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();

    var state = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations/{id}/messages", conversation.id())
      .bodyValue(Map.of("body", "Quisiera un encebollado, dime qué puedo quitarle"))
      .exchange().expectStatus().isOk().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();

    assertThat(state).isNotNull();
    assertThat(state.messages().getLast().body()).contains("Cebolla", "Pescado");
    var followUp = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations/{id}/messages", conversation.id())
      .bodyValue(Map.of("body", "¿Solo la cebolla?"))
      .exchange().expectStatus().isOk().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(followUp).isNotNull();
    assertThat(followUp.messages().getLast().body()).contains("Cebolla", "Pescado");
    verify(languageModel, never()).reply(any());
  }

  @Test
  void customizationQuestionsDoNotCreateOrDuplicateCartItems() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();

    var first = send(conversation.id(), "hola quiero un encebollado pero quiero personalizarle que puedo quitarle");
    assertThat(first.messages().getLast().body()).contains("Cebolla", "Pescado");
    assertThat(first.cart().items()).isEmpty();

    var followUp = send(conversation.id(), "pero quiero editar el encebollado que se le puede quitar");
    assertThat(followUp.messages().getLast().body()).contains("Cebolla", "Pescado");
    assertThat(followUp.cart().items()).isEmpty();
    verify(languageModel, never()).reply(any());
  }

  @Test
  void customizationQuestionDuringCheckoutKeepsTheExistingItemAndStep() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();

    var ordered = send(conversation.id(), "Quiero un encebollado");
    assertThat(ordered.cart().items()).hasSize(1);
    assertThat(ordered.cart().checkoutStep()).isEqualTo("FULFILLMENT");

    var question = send(conversation.id(), "quiero personalizarlo, qué se le puede quitar al encebollado");
    assertThat(question.messages().getLast().body()).contains("Cebolla", "Pescado");
    assertThat(question.cart().items()).hasSize(1);
    assertThat(question.cart().checkoutStep()).isEqualTo("FULFILLMENT");
    verify(languageModel, never()).reply(any());
  }

  @Test
  void allergyCreatesAHandoffAndStopsFurtherAgentResponses() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();

    var state = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations/{id}/messages", conversation.id())
      .bodyValue(Map.of("body", "Tengo alergia al maní, ¿qué me recomiendan?")).exchange()
      .expectStatus().isOk().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();

    assertThat(state).isNotNull();
    assertThat(state.controlMode()).isEqualTo("HUMAN");
    assertThat(state.messages()).extracting(RagTestChatController.Message::authorType).containsExactly("CUSTOMER", "AGENT");
    verify(languageModel, never()).reply(any());
    Long handoffs = db.sql("SELECT count(*) total FROM human_handoff WHERE restaurante_id='11111111-1111-1111-1111-111111111111' AND conversation_id=:id")
      .bind("id", conversation.id()).map((row, metadata) -> row.get("total", Long.class)).one().block();
    assertThat(handoffs).isEqualTo(1L);
  }

  @Test
  void greetingThatAsksWhatTheRestaurantSellsBrowsesTheVisibleMenu() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();
    when(languageModel.reply(any())).thenReturn(Mono.just("Estas son las opciones disponibles."));

    as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations/{id}/messages", conversation.id())
      .bodyValue(Map.of("body", "Hola que vendes")).exchange().expectStatus().isOk();

    ArgumentCaptor<AgentContext> context = ArgumentCaptor.forClass(AgentContext.class);
    verify(languageModel).reply(context.capture());
    assertThat(context.getValue().menuFacts()).extracting(LanguageModelPort.MenuFact::name)
      .contains("Encebollado clásico", "Limonada").doesNotContain("Sopa serrana");
  }

  @Test
  void greetingShowsEveryAvailableDishAndEllipticFollowUpDoesNotOrder() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();
    when(languageModel.reply(any())).thenReturn(Mono.just("Hola, tenemos Limonada por $1.50."));

    var greeting = send(conversation.id(), "hola como vas");
    assertThat(greeting.messages().getLast().body()).contains("Limonada", "Encebollado clásico");
    assertThat(greeting.cart().items()).isEmpty();

    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "ADD", java.util.List.of(new LanguageModelPort.IntentItem("Encebollado clásico", 1, java.util.List.of())),
      null, null, null, null, null, null)));
    when(languageModel.reply(any())).thenReturn(Mono.just("El encebollado clásico cuesta $5.50. ¿Quieres conocer sus ingredientes?"));
    var followUp = send(conversation.id(), "y el encebollado");
    assertThat(followUp.messages().getLast().body()).contains("encebollado");
    assertThat(followUp.cart().items()).isEmpty();
    verify(languageModel, never()).interpret(any());
  }

  @Test
  void freeFormMealRequestFallsBackToTheAvailableMenu() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();
    when(languageModel.reply(any())).thenReturn(Mono.just("Te ayudo a elegir una opción."));

    as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations/{id}/messages", conversation.id())
      .bodyValue(Map.of("body", "Quiero ver algo rico para almorzar")).exchange().expectStatus().isOk();

    ArgumentCaptor<AgentContext> context = ArgumentCaptor.forClass(AgentContext.class);
    verify(languageModel).reply(context.capture());
    assertThat(context.getValue().menuFacts()).extracting(LanguageModelPort.MenuFact::name)
      .contains("Encebollado clásico", "Limonada").doesNotContain("Sopa serrana");
  }

  @Test
  void generalQuestionReusesTheLastSpecificCustomerTopic() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();
    when(languageModel.reply(any())).thenReturn(Mono.just("Tenemos opciones con pescado."));

    as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations/{id}/messages", conversation.id())
      .bodyValue(Map.of("body", "¿Tienen algo con pescado?")).exchange().expectStatus().isOk();
    as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations/{id}/messages", conversation.id())
      .bodyValue(Map.of("body", "¿Qué tienen?")).exchange().expectStatus().isOk();

    ArgumentCaptor<AgentContext> context = ArgumentCaptor.forClass(AgentContext.class);
    verify(languageModel, times(2)).reply(context.capture());
    assertThat(context.getAllValues().get(1).menuFacts()).extracting(LanguageModelPort.MenuFact::name)
      .contains("Encebollado clásico").doesNotContain("Limonada", "Sopa serrana");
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
  void naturalOrderRecognizesAConfiguredRemovableIngredientWithoutCallingTheModel() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();

    var state = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations/{id}/messages", conversation.id())
      .bodyValue(Map.of("body", "Quiero un encebollado clásico sin cebolla"))
      .exchange().expectStatus().isOk().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();

    assertThat(state).isNotNull();
    assertThat(state.messages().getLast().body()).contains("agregué").contains("sin Cebolla");
    assertThat(state.cart().items()).hasSize(1);
    assertThat(state.cart().items().getFirst().options()).anySatisfy(option -> {
      assertThat(option.type()).isEqualTo("REMOVED_INGREDIENT");
      assertThat(option.name()).isEqualTo("Cebolla");
    });
    verify(languageModel, never()).reply(any());
  }

  @Test
  void naturalOrderAppliesTheRemovalOnlyToItsDishAndAddsTheSecondItem() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();

    var state = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations/{id}/messages", conversation.id())
      .bodyValue(Map.of("body", "Sí, quiero un encebollado sin cebolla y una limonada"))
      .exchange().expectStatus().isOk().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();

    assertThat(state).isNotNull();
    assertThat(state.messages().getLast().body()).contains("Encebollado clásico sin Cebolla").contains("Limonada").doesNotContain("Limonada sin");
    assertThat(state.cart().items()).extracting(ConversationCartService.CartItem::dish).containsExactly("Encebollado clásico", "Limonada");
    var encebollado = state.cart().items().getFirst();
    assertThat(encebollado.options()).extracting(ConversationCartService.CartOption::name).containsExactly("Cebolla");
    assertThat(state.cart().items().get(1).options()).isEmpty();
    verify(languageModel, never()).reply(any());
  }

  @Test
  void conversationCollectsFulfillmentDetailsAndUsesItsOwnPhoneBeforeCreatingTheOrder() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();

    var ordered = send(conversation.id(), "Quiero un encebollado sin cebolla y una limonada");
    assertThat(ordered.messages().getLast().body()).contains("retiro", "entrega");
    assertThat(ordered.cart().checkoutStep()).isEqualTo("FULFILLMENT");

    var delivered = send(conversation.id(), "Entrega; Nombre: Ariel Solano; Dirección: Calle Ficticia 123, Cuenca; Referencia: junto al parque");
    assertThat(delivered.cart().status()).isEqualTo("CHECKOUT");
    assertThat(delivered.cart().checkoutStep()).isEqualTo("CONFIRMATION");
    assertThat(delivered.cart().customerName()).isEqualTo("Ariel Solano");
    assertThat(delivered.cart().customerPhone()).startsWith("RAG-");
    assertThat(delivered.cart().deliveryFee()).isEqualByComparingTo("2.00");
    assertThat(delivered.messages().getLast().body()).contains("Resumen", "2.00", "confirmar").doesNotContain("Zona");

    var confirmed = send(conversation.id(), "Confirmar pedido");
    assertThat(confirmed.cart().status()).isEqualTo("SUBMITTED");
    assertThat(confirmed.cart().submittedOrderId()).isNotNull();
    verify(languageModel, never()).reply(any());
  }

  @Test
  void incompleteDeliveryAddressDoesNotSetCheckoutOrCreateOrder() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();
    send(conversation.id(), "Quiero un encebollado");
    var state = send(conversation.id(), "Entrega; Nombre: Ana Pérez; Dirección: abc");
    assertThat(state.cart().status()).isEqualTo("ACTIVE");
    assertThat(state.cart().submittedOrderId()).isNull();
    assertThat(state.messages().getLast().body()).contains("dirección completa");
  }

  @Test
  void naturalPreferenceRemovesOnionAndChangingMindReplacesTheCart() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();
    var first = send(conversation.id(), "quiero un encebollado pero no me gusta la cebolla");
    assertThat(first.cart().items()).hasSize(1);
    assertThat(first.cart().items().getFirst().options())
      .extracting(ConversationCartService.CartOption::name).containsExactly("Cebolla");
    assertThat(first.messages().getLast().body()).contains("sin Cebolla", "retiro", "entrega");

    var changed = send(conversation.id(), "me arrepentí, solo quiero una limonada");
    assertThat(changed.cart().items()).extracting(ConversationCartService.CartItem::dish).containsExactly("Limonada");
    assertThat(changed.messages().getLast().body()).contains("ahora solo tienes Limonada");
    var correctedAgain = send(conversation.id(), "ya no quiero encebollado, solo quiero una limonada");
    assertThat(correctedAgain.cart().items()).extracting(ConversationCartService.CartItem::dish).containsExactly("Limonada");
    verify(languageModel, never()).reply(any());
  }

  @Test
  void asksFulfillmentFirstAndAcceptsNaturalNameAndPickupTimeTogether() {
    when(languageModel.reply(any())).thenReturn(Mono.just("El encebollado lleva pescado."));
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();
    var question = send(conversation.id(), "quiero saber que tiene el encebollado");
    assertThat(question.cart().items()).isEmpty();
    send(conversation.id(), "quiero un encebollado");
    var mode = send(conversation.id(), "lo retiro en el local");
    assertThat(mode.messages().getLast().body()).contains("nombre", "hora");
    var reviewed = send(conversation.id(), "Soy Ana Pérez y paso a las 14:30");
    assertThat(reviewed.cart().status()).isEqualTo("CHECKOUT");
    assertThat(reviewed.cart().customerName()).isEqualTo("Ana Pérez");
    assertThat(reviewed.messages().getLast().body()).contains("Resumen", "confirmar");
  }

  @Test
  void deliveryDetailsAcceptNaturalPhraseAfterChoosingTheMode() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();
    send(conversation.id(), "quiero una limonada");
    send(conversation.id(), "a domicilio");
    var reviewed = send(conversation.id(), "Soy Ana Pérez, mi dirección es Calle Ficticia 123, Cuenca, referencia: junto al parque");
    assertThat(reviewed.cart().status()).isEqualTo("CHECKOUT");
    assertThat(reviewed.cart().customerName()).isEqualTo("Ana Pérez");
    assertThat(reviewed.cart().deliveryReference()).isEqualTo("junto al parque");
    assertThat(reviewed.messages().getLast().body()).contains("2.00", "confirmar");
  }

  @Test
  void interpretedQuestionDoesNotMutateAndInterpretedCorrectionReplacesTheCart() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();
    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "QUERY", java.util.List.of(), null, null, null, null, null, null)));
    when(languageModel.reply(any())).thenReturn(Mono.just("El encebollado lleva pescado y cebolla."));
    var question = send(conversation.id(), "Me interesa el encebollado, ¿qué lleva?");
    assertThat(question.cart().items()).isEmpty();
    assertThat(question.messages().getLast().body()).contains("pescado");

    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "ADD", java.util.List.of(new LanguageModelPort.IntentItem("Encebollado clásico", 1, java.util.List.of("Cebolla"))),
      null, null, null, null, null, null)));
    var ordered = send(conversation.id(), "Me pones el encebollado y sin la cebolla, porfa");
    assertThat(ordered.cart().items()).hasSize(1);
    assertThat(ordered.cart().items().getFirst().options()).extracting(ConversationCartService.CartOption::name).containsExactly("Cebolla");

    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "REPLACE", java.util.List.of(new LanguageModelPort.IntentItem("Limonada", 1, java.util.List.of())),
      null, null, null, null, null, null)));
    var corrected = send(conversation.id(), "Mejor déjame únicamente la limonada");
    assertThat(corrected.cart().items()).extracting(ConversationCartService.CartItem::dish).containsExactly("Limonada");
    assertThat(corrected.messages().getLast().body()).contains("cambié tu pedido");
  }

  @Test
  void interpretedUnknownCustomizationCannotAlterTheCart() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();
    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "ADD", java.util.List.of(new LanguageModelPort.IntentItem("Encebollado clásico", 1, java.util.List.of("Pimienta"))),
      null, null, null, null, null, null)));
    var state = send(conversation.id(), "Pónmelo sin pimienta");
    assertThat(state.cart().items()).isEmpty();
    assertThat(state.messages().getLast().body()).contains("consultar con una persona");
  }

  @Test
  void optionalExtraExclusionUsesVerifiedMenuFactBeforeAndAfterAddingTheDish() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();
    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "QUERY", java.util.List.of(), null, null, null, null, null, null)));
    when(languageModel.reply(any())).thenReturn(Mono.just("La yuca es un extra opcional del encebollado; si no la quieres, no la agregamos."));
    send(conversation.id(), "Qué tiene el encebollado");
    var beforeCart = send(conversation.id(), "quiero que no tenga yuca");
    assertThat(beforeCart.cart().items()).isEmpty();
    assertThat(beforeCart.messages().getLast().body()).contains("yuca", "extra opcional");

    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "ADD", java.util.List.of(new LanguageModelPort.IntentItem("Encebollado clásico", 1, java.util.List.of())),
      null, null, null, null, null, null)));
    send(conversation.id(), "quiero encebollado");
    var withoutExtra = send(conversation.id(), "pero sin yuca");
    assertThat(withoutExtra.cart().items()).hasSize(1);
    assertThat(withoutExtra.cart().items().getFirst().options()).isEmpty();
    assertThat(withoutExtra.messages().getLast().body()).contains("yuca", "extra opcional");
    ArgumentCaptor<AgentContext> context = ArgumentCaptor.forClass(AgentContext.class);
    verify(languageModel, org.mockito.Mockito.atLeastOnce()).reply(context.capture());
    assertThat(context.getAllValues().stream().map(AgentContext::toolResult).filter(java.util.Objects::nonNull).toList()).anySatisfy(result -> {
      assertThat(result.type()).isEqualTo("OPTIONAL_EXTRA");
      assertThat(result.data()).containsEntry("optionType", "EXTRA").containsEntry("changed", false);
    });
  }

  @Test
  void availabilityFollowUpUsesTheCompleteVerifiedMenu() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();
    // Otras clases crean platos vendibles en la base compartida: la respuesta simulada nombra todos los disponibles.
    var availableDishes = conversation.menu().stream()
      .filter(dish -> dish.variants().stream().anyMatch(ConversationCartService.CatalogVariant::available))
      .map(ConversationCartService.CatalogDish::name).toList();
    long availableVariants = conversation.menu().stream().flatMap(dish -> dish.variants().stream())
      .filter(ConversationCartService.CatalogVariant::available).count();
    when(languageModel.reply(any())).thenReturn(Mono.just("Correcto, ahora tenemos " + String.join(", ", availableDishes) + ". ¿Cuál te gustaría?"));
    var answer = send(conversation.id(), "solo tiene eso disponible");
    assertThat(answer.messages().getLast().body()).contains("Encebollado clásico", "Limonada");
    ArgumentCaptor<AgentContext> context = ArgumentCaptor.forClass(AgentContext.class);
    verify(languageModel).reply(context.capture());
    assertThat(context.getValue().toolResult().type()).isEqualTo("MENU_AVAILABILITY");
    assertThat(context.getValue().toolResult().data()).containsEntry("completeCatalog", true)
      .containsEntry("availableCount", (int) availableVariants);
  }

  @Test
  void optionalExtraExclusionRemovesOnlyTheExtraAlreadyInTheCart() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();
    var dish = conversation.menu().stream().filter(item -> item.name().equals("Encebollado clásico")).findFirst().orElseThrow();
    var yuca = dish.extras().stream().filter(option -> option.name().toLowerCase().contains("yuca")).findFirst().orElseThrow();
    var withExtra = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations/{id}/cart/items", conversation.id())
      .bodyValue(Map.of("variantId", dish.variants().getFirst().id(), "quantity", 1,
        "extraOptionIds", java.util.List.of(yuca.id()), "removedIngredientIds", java.util.List.of(), "instructionIds", java.util.List.of()))
      .exchange().expectStatus().isOk().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(withExtra.cart().items().getFirst().options()).extracting(ConversationCartService.CartOption::name).contains(yuca.name());
    when(languageModel.reply(any())).thenReturn(Mono.just("Quité el extra yuca del encebollado. ¿Lo quieres para entrega o retiro?"));
    var changed = send(conversation.id(), "pero sin yuca");
    assertThat(changed.cart().items()).hasSize(1);
    assertThat(changed.cart().items().getFirst().options()).isEmpty();
    assertThat(changed.cart().subtotal()).isEqualByComparingTo("5.50");
  }

  @Test
  void addingDrinkAndExcludingOptionalYucaInOneMessageKeepsTheDeliverySummary() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();
    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "ADD", java.util.List.of(new LanguageModelPort.IntentItem("Encebollado clásico", 1, java.util.List.of("Cebolla"))),
      null, null, null, null, null, null)));
    send(conversation.id(), "Un encebollado sin cebolla");
    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "CHECKOUT", java.util.List.of(), null, "DELIVERY", "Ariel Solano", "Av. de las Carretas y Calle Vieja, Cuenca",
      null, null)));
    send(conversation.id(), "Domicilio, Ariel Solano, av de las carretas y calle vieja, Cuenca");

    when(languageModel.reply(any())).thenReturn(Mono.just(
      "Agregué la Limonada. La yuca es un extra opcional y tu Encebollado clásico no la incluye. "
        + "El total actualizado para domicilio es $9.00. ¿Confirmas el pedido?"));
    var combined = send(conversation.id(), "me gustaria agregar una limonada y quitarle la yuca al encebollado");
    assertThat(combined.cart().items()).extracting(ConversationCartService.CartItem::dish)
      .containsExactly("Encebollado clásico", "Limonada");
    assertThat(combined.cart().items().getFirst().options()).extracting(ConversationCartService.CartOption::name)
      .containsExactly("Cebolla");
    assertThat(combined.cart().status()).isEqualTo("CHECKOUT");
    assertThat(combined.cart().fulfillmentMode()).isEqualTo("DELIVERY");
    assertThat(combined.cart().customerName()).isEqualTo("Ariel Solano");
    assertThat(combined.cart().total()).isEqualByComparingTo("9.00");
    assertThat(combined.messages().getLast().body()).contains("Limonada", "yuca")
      .doesNotContain("consultar", "¿Quieres información de un plato");

    when(languageModel.reply(any())).thenReturn(Mono.just(
      "Tu Encebollado clásico no tiene yuca: es un extra opcional y no se añadió. "
        + "La Limonada sigue en el pedido. ¿Confirmas el resumen?"));
    var repeated = send(conversation.id(), "quiero quitarle la yuca al encebollado también");
    assertThat(repeated.cart().items()).hasSize(2);
    assertThat(repeated.cart().total()).isEqualByComparingTo("9.00");
    assertThat(repeated.messages().getLast().body()).contains("yuca")
      .doesNotContain("consultar", "¿Quieres información de un plato");

    when(languageModel.reply(any())).thenReturn(Mono.just("Necesito consultar si se puede preparar sin yuca."));
    var fallback = send(conversation.id(), "sin yuca, por favor");
    assertThat(fallback.messages().getLast().body()).contains("extra opcional", "Limonada", "confirmar")
      .doesNotContain("consultar");
    assertThat(fallback.cart().total()).isEqualByComparingTo("9.00");
  }

  @Test
  void acceptingAnOfferedCustomizationConsultationOpensHumanHandoff() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();
    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "ADD", java.util.List.of(new LanguageModelPort.IntentItem("Encebollado clásico", 1, java.util.List.of("Cilantro"))),
      null, null, null, null, null, null)));
    var offered = send(conversation.id(), "Quiero un encebollado sin cilantro");
    assertThat(offered.messages().getLast().body()).contains("¿Quieres que lo consulte?");
    assertThat(offered.cart().items()).isEmpty();

    var accepted = send(conversation.id(), "sí");
    assertThat(accepted.controlMode()).isEqualTo("HUMAN");
    assertThat(accepted.messages().getLast().body()).contains("una persona del restaurante revisará");
    Long handoffs = db.sql("SELECT count(*) total FROM human_handoff WHERE restaurante_id='11111111-1111-1111-1111-111111111111' AND conversation_id=:id AND status='OPEN'")
      .bind("id", conversation.id()).map((row, metadata) -> row.get("total", Long.class)).one().block();
    assertThat(handoffs).isEqualTo(1L);
  }

  @Test
  void orderingAPlatedDishWithoutAnOptionalExtraAddsOneBaseUnit() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();
    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "ADD", java.util.List.of(new LanguageModelPort.IntentItem("Encebollado clásico", 1, java.util.List.of("Yuca"))),
      null, null, null, null, null, null)));
    var order = send(conversation.id(), "quiero un encebollado sin yuca");
    assertThat(order.cart().items()).hasSize(1);
    assertThat(order.cart().items().getFirst().options()).isEmpty();
    assertThat(order.cart().subtotal()).isEqualByComparingTo("5.50");
  }

  @Test
  void interpretedCheckoutStillRequiresAnExplicitPositiveConfirmation() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();
    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "ADD", java.util.List.of(new LanguageModelPort.IntentItem("Limonada", 1, java.util.List.of())),
      null, null, null, null, null, null)));
    send(conversation.id(), "Una limonada, por favor");
    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "CHECKOUT", java.util.List.of(), null, "PICKUP", "Ana Pérez", null, null, "14:30")));
    var summary = send(conversation.id(), "Me llamo Ana Pérez y retiro a las dos y media");
    assertThat(summary.cart().status()).isEqualTo("CHECKOUT");
    assertThat(summary.cart().customerName()).isEqualTo("Ana Pérez");
    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "CONFIRM", java.util.List.of(), null, null, null, null, null, null)));
    var rejected = send(conversation.id(), "No confirmo todavía");
    assertThat(rejected.cart().status()).isEqualTo("CHECKOUT");
    var confirmed = send(conversation.id(), "Confirmar pedido");
    assertThat(confirmed.cart().status()).isEqualTo("SUBMITTED");
  }

  @Test
  void oneMessageEditsAddsAndChoosesDeliveryWithoutDuplicatingTheDish() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();
    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "ADD", java.util.List.of(new LanguageModelPort.IntentItem("Encebollado clásico", 1, java.util.List.of("Cebolla"))),
      null, null, null, null, null, null)));
    send(conversation.id(), "Quiero un encebollado sin cebolla");

    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "EDIT", java.util.List.of(new LanguageModelPort.IntentItem("Encebollado clásico", 1,
        java.util.List.of("Pescado"))), "Encebollado clásico", null, null, null, null, null)));
    when(languageModel.reply(any())).thenReturn(Mono.just(
      "Dejé el Encebollado clásico sin cebolla ni pescado, agregué una Limonada y será a domicilio. ¿Cuál es tu nombre y dirección?"));
    var combined = send(conversation.id(), "lo quiero para domicilio pero tambien lo quiero sin pescado y una limonada");
    assertThat(combined.cart().items()).extracting(ConversationCartService.CartItem::dish)
      .containsExactly("Encebollado clásico", "Limonada");
    assertThat(combined.cart().items().getFirst().options()).extracting(ConversationCartService.CartOption::name)
      .containsExactlyInAnyOrder("Cebolla", "Pescado");
    assertThat(combined.cart().fulfillmentMode()).isEqualTo("DELIVERY");
    assertThat(combined.messages().getLast().body()).contains("Limonada", "domicilio");

    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "CHECKOUT", java.util.List.of(), null, null, "Ariel Solano", "Av. Américas y Calle Vieja, Cuenca",
      "frente a la UPS", null)));
    var summary = send(conversation.id(), "Ariel Solano av americas y calle vieja frente a la UPS");
    assertThat(summary.cart().status()).isEqualTo("CHECKOUT");
    assertThat(summary.cart().total()).isEqualByComparingTo("9.00");
    assertThat(summary.messages().getLast().body()).contains("Encebollado", "Limonada", "confirmar");
  }

  @Test
  void addingOmittedDrinkDuringConfirmationKeepsDeliveryDetailsAndRefreshesSummary() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();
    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "ADD", java.util.List.of(new LanguageModelPort.IntentItem("Encebollado clásico", 1, java.util.List.of())),
      null, null, null, null, null, null)));
    send(conversation.id(), "Un encebollado");
    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "CHECKOUT", java.util.List.of(), null, "DELIVERY", "Ariel Solano", "Av. Américas y Calle Vieja, Cuenca",
      "frente a la UPS", null)));
    send(conversation.id(), "A domicilio, Ariel Solano, av americas y calle vieja frente a la UPS");

    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "EDIT", java.util.List.of(new LanguageModelPort.IntentItem("Limonada", 1, java.util.List.of())),
      "Limonada", null, null, null, null, null)));
    var corrected = send(conversation.id(), "falta la limonada");
    assertThat(corrected.cart().items()).extracting(ConversationCartService.CartItem::dish)
      .containsExactly("Encebollado clásico", "Limonada");
    assertThat(corrected.cart().fulfillmentMode()).isEqualTo("DELIVERY");
    assertThat(corrected.cart().customerName()).isEqualTo("Ariel Solano");
    assertThat(corrected.cart().deliveryAddress()).isEqualTo("Av. Américas y Calle Vieja, Cuenca");
    assertThat(corrected.cart().status()).isEqualTo("CHECKOUT");
    assertThat(corrected.cart().total()).isEqualByComparingTo("9.00");
    assertThat(corrected.messages().getLast().body()).contains("Limonada", "confirmar")
      .doesNotContain("¿Lo quieres para entrega");
  }

  @Test
  void editsOneUnitSwitchesFromDeliveryToPickupAndOnlyThenCreatesAnOrder() {
    var conversation = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
      .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();
    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "ADD", java.util.List.of(new LanguageModelPort.IntentItem("Encebollado clásico", 1, java.util.List.of("Cebolla"))),
      null, null, null, null, null, null)));
    send(conversation.id(), "Me gustaría comer un encebollado sin cebolla");
    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "ADD", java.util.List.of(new LanguageModelPort.IntentItem("Encebollado clásico", 1, java.util.List.of("Pescado"))),
      null, null, null, null, null, null)));
    var edited = send(conversation.id(), "Sí, lo quiero sin pescado también");
    assertThat(edited.cart().items()).hasSize(1);
    assertThat(edited.cart().items().getFirst().options()).extracting(ConversationCartService.CartOption::name)
      .containsExactlyInAnyOrder("Cebolla", "Pescado");

    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "CHECKOUT", java.util.List.of(), null, "DELIVERY", "Ariel Solano", "Av. Américas y Calle Vieja, Cuenca", "frente a la UPS", null)));
    var delivery = send(conversation.id(), "Ariel Solano av Americas y calle vieja es frente a la UPS");
    assertThat(delivery.cart().status()).isEqualTo("CHECKOUT");
    assertThat(delivery.cart().deliveryFee()).isEqualByComparingTo("2.00");

    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "CHECKOUT", java.util.List.of(), null, "PICKUP", "Ariel Solano", null, null, null)));
    var pickup = send(conversation.id(), "Bueno, mejor para retirar");
    assertThat(pickup.cart().status()).isEqualTo("ACTIVE");
    assertThat(pickup.cart().fulfillmentMode()).isEqualTo("PICKUP");
    assertThat(pickup.cart().customerName()).isEqualTo("Ariel Solano");
    assertThat(pickup.cart().deliveryAddress()).isNull();
    assertThat(pickup.messages().getLast().body()).contains("hora").doesNotContain("dirección");

    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "QUERY", java.util.List.of(), null, null, null, null, null, null)));
    when(languageModel.reply(any())).thenReturn(Mono.just("Perfecto, tu pedido queda confirmado para retiro."));
    var premature = send(conversation.id(), "No, así está bien");
    assertThat(premature.cart().status()).isEqualTo("ACTIVE");
    assertThat(premature.messages().getLast().body()).contains("Aún no he enviado tu pedido");

    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "CHECKOUT", java.util.List.of(), null, null, null, null, null, "14:30")));
    var summary = send(conversation.id(), "Pasaré a las 14:30");
    assertThat(summary.cart().status()).isEqualTo("CHECKOUT");
    assertThat(summary.cart().deliveryFee()).isEqualByComparingTo("0.00");
    assertThat(summary.messages().getLast().body()).contains("Resumen", "confirmar");

    when(languageModel.interpret(any())).thenReturn(Mono.just(new LanguageModelPort.IntentDecision(
      "CONFIRM", java.util.List.of(), null, null, null, null, null, null)));
    var confirmed = send(conversation.id(), "Confirmar pedido");
    assertThat(confirmed.cart().status()).isEqualTo("SUBMITTED");
    String orders = as(ADMIN).get().uri("/api/v1/orders").exchange().expectStatus().isOk()
      .expectBody(String.class).returnResult().getResponseBody();
    assertThat(orders).contains(confirmed.cart().submittedOrderId().toString());
  }

  private RagTestChatController.ChatState send(java.util.UUID conversationId, String body) {
    return as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations/{id}/messages", conversationId)
      .bodyValue(Map.of("body", body)).exchange().expectStatus().isOk()
      .expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
  }
}
