package ec.edu.ups.restaurant.agente;

import static ec.edu.ups.restaurant.agente.ScriptedModel.call;
import static ec.edu.ups.restaurant.agente.ScriptedModel.lastOutput;
import static ec.edu.ups.restaurant.agente.ScriptedModel.text;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import ec.edu.ups.restaurant.agente.ConversationCartService.CartOption;
import ec.edu.ups.restaurant.agente.RagTestChatController.ChatState;
import ec.edu.ups.restaurant.agente.RagTestChatController.ToolCallView;
import ec.edu.ups.restaurant.support.IntegrationTest;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.core.ParameterizedTypeReference;

/**
 * Los 10 casos acordados para el agente con funciones, por el endpoint de Pruebas RAG y con un modelo guionado que
 * pide las funciones que indica la guía. Verifica lo que el backend guarda y lo que entrega al modelo.
 */
class AgentConversationCasesIntegrationTest extends IntegrationTest {
  private static final String ORDER_AND_DELIVERY = "Quiero un encebollado sin cebolla y una limonada, para domicilio. Soy Ana, vivo en la Av. Solano y 12 de Abril.";

  @MockBean LanguageModelPort languageModel;
  private ScriptedModel model;

  @BeforeEach
  void scriptedModel() {
    model = new ScriptedModel(languageModel);
    openEveryDay(UUID.fromString("11111111-1111-1111-1111-111111111111"));
  }

  @Test
  void case01OneMessageAddsTwoUnitsChoosesDeliveryAndShowsTheSummary() {
    ChatState state = orderWithDelivery(start());

    assertThat(state.cart().items()).extracting(ConversationCartService.CartItem::dish).containsExactly("Encebollado clásico", "Limonada");
    assertThat(state.cart().items().get(0).options()).extracting(CartOption::type, CartOption::name).containsExactly(org.assertj.core.groups.Tuple.tuple("REMOVED_INGREDIENT", "Cebolla"));
    assertThat(state.cart().items().get(1).options()).isEmpty();
    assertThat(state.cart().fulfillmentMode()).isEqualTo("DELIVERY");
    assertThat(state.cart().customerName()).isEqualTo("Ana");
    assertThat(state.cart().deliveryAddress()).isEqualTo("Av. Solano y 12 de Abril");
    assertThat(state.cart().status()).isEqualTo("CHECKOUT");
    assertThat(state.cart().total()).isEqualByComparingTo("9.00");
    assertThat(codes(state)).containsExactly("OK", "LISTO_PARA_CONFIRMAR");
    assertThat(state.messages().getLast().body()).contains("Total: $9.00");
  }

  @Test
  void case02DeliveryAndADrinkOnAnEmptyCartAsksOnlyForWhatIsMissing() {
    model.script(
        request -> call("agregar_unidades", item("Limonada", List.of())),
        request -> call("registrar_entrega", fulfillment("ENTREGA", null, null, null)),
        request -> {
          JsonNode output = lastOutput(request);
          assertThat(output.path("codigo").asText()).isEqualTo("FALTAN_DATOS");
          assertThat(output.path("datos").path("faltan").toString()).isEqualTo("[\"nombre\",\"direccion\"]");
          return text("Agregué una limonada de $1.50 para entrega a domicilio. Me faltan tu nombre y dirección completa. Si puedes, añade una referencia para encontrar el lugar; es opcional.");
        });
    ChatState state = send(start().id(), "A domicilio y agrégame una limonada");

    assertThat(state.cart().items()).extracting(ConversationCartService.CartItem::dish).containsExactly("Limonada");
    assertThat(state.cart().fulfillmentMode()).isEqualTo("DELIVERY");
    assertThat(state.cart().status()).isEqualTo("ACTIVE");
    assertThat(state.cart().customerName()).isNull();
    assertThat(codes(state)).containsExactly("OK", "FALTAN_DATOS");
    assertThat(state.messages().getLast().body()).contains("nombre", "dirección completa", "referencia", "opcional");
  }

  @Test
  void deliveryWithKnownAddressAsksOnlyForTheMissingName() {
    model.script(
        request -> call("agregar_unidades", item("Limonada", List.of())),
        request -> call("registrar_entrega", fulfillment("ENTREGA", null, "Av. Solano y 12 de Abril", null)),
        request -> {
          JsonNode output = lastOutput(request);
          assertThat(output.path("codigo").asText()).isEqualTo("FALTAN_DATOS");
          assertThat(output.path("datos").path("faltan").toString()).isEqualTo("[\"nombre\"]");
          assertThat(output.path("datos").path("carrito").path("direccion").asText()).isEqualTo("Av. Solano y 12 de Abril");
          return text("Ya tengo la dirección de entrega. Solo me falta tu nombre para preparar el resumen.");
        });
    ChatState state = send(start().id(), "Una limonada a domicilio para la Av. Solano y 12 de Abril");

    assertThat(state.cart().deliveryAddress()).isEqualTo("Av. Solano y 12 de Abril");
    assertThat(state.cart().customerName()).isNull();
    assertThat(state.messages().getLast().body()).contains("Solo me falta tu nombre").doesNotContain("referencia");
  }

  @Test
  void case03RemovingTheDrinkAndSwitchingToPickupNeverAsksForTheAddress() {
    UUID conversation = start().id();
    orderWithDelivery(conversation);
    model.script(
        request -> call("quitar_unidades", "{\"unidades\":[2]}"),
        request -> call("registrar_entrega", fulfillment("RETIRO", null, null, "13:30")),
        request -> {
          JsonNode output = lastOutput(request);
          assertThat(output.path("codigo").asText()).isEqualTo("LISTO_PARA_CONFIRMAR");
          assertThat(output.path("datos").path("resumen").has("direccion")).isFalse();
          return text("Quité la limonada y cambié a retiro a las 13:30 a nombre de Ana. Total: $5.50. Responde «confirmo».");
        });
    ChatState state = send(conversation, "Quítale la limonada y mejor para retirar a las 13:30");

    assertThat(state.cart().items()).extracting(ConversationCartService.CartItem::dish).containsExactly("Encebollado clásico");
    assertThat(state.cart().fulfillmentMode()).isEqualTo("PICKUP");
    assertThat(state.cart().deliveryAddress()).isNull();
    assertThat(state.cart().deliveryFee()).isEqualByComparingTo("0.00");
    assertThat(state.cart().customerName()).isEqualTo("Ana");
    assertThat(state.cart().pickupTime().atZoneSameInstant(ZoneId.of("America/Guayaquil")).toLocalTime()).hasToString("13:30");
    assertThat(state.cart().status()).isEqualTo("CHECKOUT");
  }

  @Test
  void case04AQuestionAboutTheDishNeverChangesTheCart() {
    model.script(
        request -> call("ver_plato", "{\"plato\":\"encebollado\"}"),
        request -> {
          JsonNode dish = lastOutput(request).path("datos").path("plato");
          assertThat(dish.path("retirables").toString()).contains("Cebolla", "Pescado");
          return text("El encebollado clásico cuesta $5.50 y se puede pedir sin cebolla o sin pescado.");
        });
    ChatState state = send(start().id(), "¿Qué lleva el encebollado?");

    assertThat(state.cart().items()).isEmpty();
    assertThat(codes(state)).containsExactly("OK");
  }

  @Test
  void case05WithoutAnOptionalExtraIsNotARemovedIngredient() {
    model.script(
        request -> call("agregar_unidades", item("Encebollado clásico", List.of("yuca"))),
        request -> {
          assertThat(lastOutput(request).path("datos").path("avisos").get(0).path("codigo").asText()).isEqualTo("EXTRA_NO_INCLUIDO");
          return text("Agregué un encebollado clásico de $5.50. La porción de yuca es un extra y no viene incluida.");
        });
    ChatState state = send(start().id(), "Quiero un encebollado sin yuca");

    assertThat(state.cart().items()).singleElement().satisfies(unit -> assertThat(unit.options()).isEmpty());
    assertThat(state.cart().total()).isEqualByComparingTo("5.50");
  }

  @Test
  void case06TwoUnitsOfTheSameDishKeepTheirOwnConfiguration() {
    model.script(
        request -> call("agregar_unidades", """
            {"items":[{"plato":"Encebollado clásico","variante":null,"cantidad":1,"extras":[],"sin":["Cebolla"]},
                      {"plato":"Encebollado clásico","variante":null,"cantidad":1,"extras":[],"sin":[]}]}"""),
        request -> text("Agregué dos encebollados clásicos: uno sin cebolla y otro normal, $11.00."));
    ChatState state = send(start().id(), "Dos encebollados, uno sin cebolla y otro normal");

    assertThat(state.cart().items()).hasSize(2);
    assertThat(state.cart().items().get(0).options()).extracting(CartOption::name).containsExactly("Cebolla");
    assertThat(state.cart().items().get(1).options()).isEmpty();
    assertThat(state.cart().items()).extracting(ConversationCartService.CartItem::unitNumber).containsExactly(1, 2);
  }

  @Test
  void case07AMissingOrSoldOutDishIsNeverInventedAndAlternativesAreOffered() {
    String soldOut = "Corviche agotado " + UUID.randomUUID().toString().substring(0, 6);
    Map<String, Object> created = as(ADMIN).post().uri("/api/v1/admin/dishes").bodyValue(Map.of(
            "categoryId", "11111111-1111-1111-1111-111111111202", "name", soldOut, "description", "Prueba", "active", true,
            "variants", List.of(Map.of("presentationId", "11111111-1111-1111-1111-111111113002", "price", 2.50, "active", true))))
        .exchange().expectStatus().isCreated().expectBody(new ParameterizedTypeReference<Map<String, Object>>() {}).returnResult().getResponseBody();
    db.sql("UPDATE availability SET sold_out=true WHERE variant_id IN (SELECT id FROM sellable_variant WHERE dish_id=:d)")
        .bind("d", UUID.fromString((String) created.get("id"))).fetch().rowsUpdated().block();
    model.script(
        request -> call("agregar_unidades", item("Pizza hawaiana", List.of())),
        request -> {
          assertThat(lastOutput(request).path("codigo").asText()).isEqualTo("PLATO_NO_ENCONTRADO");
          return call("agregar_unidades", item(soldOut, List.of()));
        },
        request -> {
          JsonNode error = lastOutput(request).path("errores").get(0);
          assertThat(error.path("codigo").asText()).isEqualTo("NO_DISPONIBLE");
          assertThat(error.path("candidatos").toString()).contains("Encebollado clásico").doesNotContain(soldOut);
          return text("No tenemos pizza y el corviche está agotado. Te puedo ofrecer " + error.path("candidatos").get(0).asText() + ".");
        });
    ChatState state = send(start().id(), "Quiero una pizza hawaiana o un corviche");

    assertThat(state.cart().items()).isEmpty();
    assertThat(codes(state)).containsExactly("PLATO_NO_ENCONTRADO", "NO_DISPONIBLE");
    assertThat(state.messages().getLast().body()).contains("Te puedo ofrecer");
  }

  @Test
  void case08AYesWithoutSummaryDoesNotConfirmAndConfirmoCreatesTheOrderOnce() {
    UUID conversation = start().id();
    model.script(request -> call("agregar_unidades", item("Limonada", List.of())),
        request -> call("registrar_entrega", fulfillment("RETIRO", "Luis", null, "14:00")),
        request -> text("Agregué la limonada para retiro a las 14:00. ¿Algo más?"));
    send(conversation, "Una limonada para retirar a las 14:00, soy Luis");

    model.script(request -> call("confirmar_pedido", "{}"),
        request -> {
          assertThat(lastOutput(request).path("codigo").asText()).isEqualTo("RESUMEN_NO_MOSTRADO");
          return text("Antes de enviarlo, revisa tu resumen: una limonada, retiro a las 14:00, total $1.50. Responde «confirmo».");
        });
    ChatState notYet = send(conversation, "Sí");
    assertThat(notYet.cart().status()).isEqualTo("CHECKOUT");
    assertThat(notYet.cart().submittedOrderId()).isNull();

    Long before = orders();
    model.script(request -> call("confirmar_pedido", "{}"),
        request -> text("¡Gracias, Luis! Enviamos tu pedido " + lastOutput(request).path("datos").path("pedido").asText() + " al restaurante."));
    ChatState confirmed = send(conversation, "Confirmo");
    assertThat(confirmed.cart().status()).isEqualTo("SUBMITTED");
    assertThat(codes(confirmed)).containsExactly("PEDIDO_CREADO");

    model.script(request -> call("confirmar_pedido", "{}"), request -> text("Tu pedido ya fue enviado."));
    ChatState again = send(conversation, "confirmo");
    assertThat(codes(again)).containsExactly("YA_CONFIRMADO");
    assertThat(again.cart().submittedOrderId()).isEqualTo(confirmed.cart().submittedOrderId());
    assertThat(orders()).isEqualTo(before + 1);
  }

  @Test
  void case09AnAllergyHandsOffWithoutCallingTheModel() {
    model.script(request -> text("No debería llamarse."));
    ChatState state = send(start().id(), "Mi hijo es alérgico a los mariscos, ¿el encebollado tiene camarón?");

    assertThat(state.controlMode()).isEqualTo("HUMAN");
    assertThat(state.messages().getLast().trace()).isNull();
    assertThat(model.requests).isEmpty();
  }

  @Test
  void case10AGreetingGetsAWelcomeWithVerifiedOptions() {
    model.script(request -> text("¡Hola! Bienvenido. Hoy tenemos:\n- Encebollado clásico $5.50\n- Limonada $1.50\n¿Qué te provoca?"));
    ChatState state = send(start().id(), "hola");

    assertThat(model.context()).contains("Encebollado clásico: Clásico grande $5.50", "Limonada: Vaso $1.50", "Mensaje actual del cliente: hola");
    assertThat(state.messages().getLast().body()).contains("Encebollado clásico", "Limonada");
    assertThat(state.messages().getLast().trace().calls()).isEmpty();
    assertThat(state.cart().items()).isEmpty();
  }

  private ChatState orderWithDelivery(ChatState chat) {
    return orderWithDelivery(chat.id());
  }

  private ChatState orderWithDelivery(UUID conversation) {
    model.script(
        request -> call("agregar_unidades", """
            {"items":[{"plato":"encebollado","variante":null,"cantidad":1,"extras":[],"sin":["cebolla"]},
                      {"plato":"limonada","variante":null,"cantidad":1,"extras":[],"sin":[]}]}"""),
        request -> call("registrar_entrega", fulfillment("ENTREGA", "Ana", "Av. Solano y 12 de Abril", null)),
        request -> text("Tu resumen: encebollado sin cebolla y limonada, entrega para Ana en Av. Solano y 12 de Abril. Total: $"
            + lastOutput(request).path("datos").path("resumen").path("total").asText() + ". Responde «confirmo»."));
    return send(conversation, ORDER_AND_DELIVERY);
  }

  private static String item(String dish, List<String> without) {
    return "{\"items\":[{\"plato\":\"" + dish + "\",\"variante\":null,\"cantidad\":1,\"extras\":[],\"sin\":"
        + without.stream().map(name -> "\"" + name + "\"").toList() + "}]}";
  }

  private static String fulfillment(String mode, String name, String address, String hour) {
    return "{\"modalidad\":" + quoted(mode) + ",\"nombre\":" + quoted(name) + ",\"direccion\":" + quoted(address)
        + ",\"referencia\":null,\"hora_retiro\":" + quoted(hour) + "}";
  }

  private static String quoted(String value) {
    return value == null ? "null" : "\"" + value + "\"";
  }

  private static List<String> codes(ChatState state) {
    return state.messages().getLast().trace().calls().stream().map(ToolCallView::code).toList();
  }

  private Long orders() {
    return db.sql("SELECT count(*) n FROM customer_order").map((row, meta) -> row.get("n", Long.class)).one().block();
  }

  private ChatState start() {
    ChatState state = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
        .expectStatus().isCreated().expectBody(ChatState.class).returnResult().getResponseBody();
    assertThat(state).isNotNull();
    return state;
  }

  private ChatState send(UUID conversation, String body) {
    ChatState state = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations/{id}/messages", conversation)
        .bodyValue(Map.of("body", body)).exchange().expectStatus().isOk().expectBody(ChatState.class).returnResult().getResponseBody();
    assertThat(state).isNotNull();
    return state;
  }
}
