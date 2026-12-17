package ec.edu.ups.restaurant.agente;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static ec.edu.ups.restaurant.agente.ScriptedModel.call;
import static ec.edu.ups.restaurant.agente.ScriptedModel.lastOutput;
import static ec.edu.ups.restaurant.agente.ScriptedModel.text;

import com.fasterxml.jackson.databind.JsonNode;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ModelRequest;
import ec.edu.ups.restaurant.agente.LanguageModelPort.UserInput;
import ec.edu.ups.restaurant.support.IntegrationTest;
import java.util.List;
import java.util.UUID;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.mock.mockito.MockBean;
import reactor.core.publisher.Mono;

/** Ciclo con funciones a través de Pruebas RAG, con un modelo guionado que reacciona a lo que el backend le devuelve. */
class ConversationAgentLoopIntegrationTest extends IntegrationTest {
  @MockBean LanguageModelPort languageModel;
  private ScriptedModel model;

  @BeforeEach
  void scriptedModel() {
    model = new ScriptedModel(languageModel);
    openEveryDay(UUID.fromString("11111111-1111-1111-1111-111111111111"));
  }

  @Test
  void unrelatedConversationStillEndsWithCurrentPaymentReminder() {
    UUID restaurant = UUID.fromString("11111111-1111-1111-1111-111111111111");
    UUID order = UUID.randomUUID();
    UUID payment = UUID.randomUUID();
    var chat = start();
    db.sql("INSERT INTO customer_order(id,restaurante_id,customer_name,status,payment_status,fulfillment_mode,delivery_fee,subtotal,total,correlation_id) "
        + "VALUES(:id,:r,'Cliente de prueba','ACCEPTED','PENDING','PICKUP',0,5.50,5.50,:corr)")
      .bind("id", order).bind("r", restaurant).bind("corr", UUID.randomUUID()).fetch().rowsUpdated().block();
    db.sql("INSERT INTO order_conversation_link(order_id,restaurante_id,conversation_id) VALUES(:o,:r,:c)")
      .bind("o", order).bind("r", restaurant).bind("c", chat.id()).fetch().rowsUpdated().block();
    db.sql("INSERT INTO payment(id,restaurante_id,order_id,method,amount,status) VALUES(:id,:r,:o,'CASH',5.50,'PENDING')")
      .bind("id", payment).bind("r", restaurant).bind("o", order).fetch().rowsUpdated().block();

    model.script(request -> text("Nuestro horario está publicado en la carta."));
    assertThat(send(chat.id(), "¿Cuál es el horario?").messages().getLast().body())
      .endsWith("Recordatorio: falta pagar $5.50 del pedido PED-" + order.toString().substring(0, 8).toUpperCase() + " al retirar en el local.");

    db.sql("UPDATE payment SET status='PENDING_VERIFICATION' WHERE id=:id").bind("id", payment).fetch().rowsUpdated().block();
    model.script(request -> text("Te puedo contar sobre nuestros platos."));
    assertThat(send(chat.id(), "¿Qué platos tienen?").messages().getLast().body())
      .endsWith("está en revisión. No necesitas enviar otro comprobante.");

    db.sql("UPDATE payment SET status='CONFIRMED' WHERE id=:id").bind("id", payment).fetch().rowsUpdated().block();
    model.script(request -> text("Te puedo contar sobre nuestros platos."));
    assertThat(send(chat.id(), "¿Y las bebidas?").messages().getLast().body()).doesNotContain("Recordatorio:");
  }

  @Test
  void pickupQuestionUsesTheCurrentRestaurantAddressWithOrWithoutAToolCall() {
    UUID restaurant = UUID.fromString("11111111-1111-1111-1111-111111111111");
    var previous = db.sql("SELECT coalesce(address,'') address, delivery_latitude, delivery_longitude FROM restaurant WHERE id=:id")
        .bind("id", restaurant).map((row, meta) -> new Object[] { row.get("address", String.class),
          row.get("delivery_latitude", BigDecimal.class), row.get("delivery_longitude", BigDecimal.class) }).one().block();
    var chat = start();
    try {
      setAddress(restaurant, "Av. Demo 100, Cuenca");
      setPoint(restaurant, new BigDecimal("-2.896924"), new BigDecimal("-79.004418"));
      String mapsUrl = "https://www.google.com/maps/search/?api=1&query=-2.896924%2C-79.004418";
      model.script(request -> {
        assertThat(request.transcript().getFirst()).isInstanceOf(UserInput.class);
        assertThat(((UserInput) request.transcript().getFirst()).text()).contains(mapsUrl);
        return text("Estamos en Av. Demo 100, Cuenca.");
      });
      var reply = send(chat.id(), "donde puedo retirar el pedido");
      assertThat(model.context()).contains("Dirección del local para retiro: \"Av. Demo 100, Cuenca\"");
      assertThat(model.context()).contains("Enlace de Google Maps del local: " + mapsUrl);
      assertThat(reply.messages().getLast().body()).contains("Av. Demo 100, Cuenca", mapsUrl);
      assertThat(reply.messages().getLast().trace().calls()).isEmpty();
      assertThat(reply.cart().items()).isEmpty();

      setAddress(restaurant, "Calle de Prueba 234, Cuenca");
      model.script(request -> call("estado_operativo", "{}"), request -> {
        assertThat(lastOutput(request).path("datos").path("direccion_local").asText()).isEqualTo("Calle de Prueba 234, Cuenca");
        assertThat(lastOutput(request).path("datos").path("enlace_google_maps_local").asText()).isEqualTo(mapsUrl);
        return text("Estamos en Calle de Prueba 234, Cuenca.");
      });
      var second = send(chat.id(), "¿Dónde retirar el pedido?");
      assertThat(second.messages().getLast().body()).contains("Calle de Prueba 234, Cuenca", mapsUrl);
      assertThat(model.context()).contains("Dirección del local para retiro: \"Calle de Prueba 234, Cuenca\"");

      setAddress(restaurant, "");
      setPoint(restaurant, null, null);
      model.script(request -> call("estado_operativo", "{}"), request -> {
        assertThat(lastOutput(request).path("datos").has("direccion_local")).isFalse();
        assertThat(lastOutput(request).path("datos").has("enlace_google_maps_local")).isFalse();
        return text("¿Quieres que consulte la dirección con el equipo?");
      });
      send(chat.id(), "¿Dónde están?");
      assertThat(model.context()).contains("Dirección del local para retiro: sin registrar");
      assertThat(model.context()).contains("Enlace de Google Maps del local: sin punto configurado");
    } finally {
      setAddress(restaurant, (String) previous[0]);
      setPoint(restaurant, (BigDecimal) previous[1], (BigDecimal) previous[2]);
    }
  }

  private void setAddress(UUID restaurant, String address) {
    db.sql("UPDATE restaurant SET address=NULLIF(:address,'') WHERE id=:id").bind("address", address)
        .bind("id", restaurant).fetch().rowsUpdated().block();
  }

  private void setPoint(UUID restaurant, BigDecimal latitude, BigDecimal longitude) {
    var query = db.sql("UPDATE restaurant SET delivery_latitude=:latitude, delivery_longitude=:longitude WHERE id=:id")
      .bind("id", restaurant);
    query = latitude == null ? query.bindNull("latitude", BigDecimal.class).bindNull("longitude", BigDecimal.class)
      : query.bind("latitude", latitude).bind("longitude", longitude);
    query.fetch().rowsUpdated().block();
  }

  @Test
  void severalCallsUpdateTheCartShowTheSummaryAndConfirmOnce() {
    model.script(
        request -> call("agregar_unidades", """
            {"items":[{"plato":"Encebollado clásico","variante":null,"cantidad":1,"extras":[],"sin":["cebolla"]},
                      {"plato":"Limonada","variante":null,"cantidad":1,"extras":[],"sin":[]}]}"""),
        request -> call("registrar_entrega", """
            {"modalidad":"ENTREGA","nombre":"Ana","direccion":"Av. Solano y 12 de Abril","referencia":null,"hora_retiro":null}"""),
        request -> text("Tu resumen: Encebollado clásico sin cebolla y Limonada, entrega en Av. Solano y 12 de Abril para Ana. Total: $9.00. Responde «confirmo»."));
    var chat = start();
    var state = send(chat.id(), "Quiero un encebollado sin cebolla y una limonada, para domicilio. Soy Ana, vivo en la Av. Solano y 12 de Abril.");

    var reply = state.messages().getLast();
    assertThat(reply.authorType()).isEqualTo("AGENT");
    assertThat(reply.trace().calls()).extracting(RagTestChatController.ToolCallView::name).containsExactly("agregar_unidades", "registrar_entrega");
    assertThat(reply.trace().calls()).extracting(RagTestChatController.ToolCallView::code).containsExactly("OK", "LISTO_PARA_CONFIRMAR");
    assertThat(reply.trace().rounds()).isEqualTo(3);
    assertThat(reply.trace().inputTokens()).isEqualTo(3000);
    assertThat(reply.trace().cachedTokens()).isEqualTo(1500);
    assertThat(state.messages().getFirst().trace()).isNull();
    assertThat(state.cart().status()).isEqualTo("CHECKOUT");
    assertThat(state.cart().items()).hasSize(2);
    UUID shown = db.sql("SELECT summary_message_id FROM conversation_cart WHERE conversation_id=:c").bind("c", chat.id())
        .map((row, meta) -> row.get("summary_message_id", UUID.class)).one().block();
    assertThat(shown).isEqualTo(reply.id());

    ModelRequest first = model.requests.getFirst();
    assertThat(first.tools()).extracting(LanguageModelPort.ToolDefinition::name)
      .containsExactlyInAnyOrder("buscar_menu", "ver_plato", "ver_carrito", "agregar_unidades", "editar_unidad",
        "quitar_unidades", "reemplazar_carrito", "registrar_entrega", "preparar_resumen", "confirmar_pedido",
        "derivar_a_persona", "estado_operativo", "estado_pedido", "consultar_pago", "elegir_pago", "avisar_pago");
    assertThat(first.toolsEnabled()).isTrue();
    assertThat(first.instructions()).contains("asistente de ventas");
    String context = ((UserInput) first.transcript().getFirst()).text();
    assertThat(context).contains("Menú vigente", "Encebollado clásico", "se puede quitar: Cebolla, Pescado", "Mensaje actual del cliente: Quiero un encebollado")
        .doesNotContain("11111111-1111-1111-1111-111111111111");

    model.script(
        request -> call("confirmar_pedido", "{}"),
        request -> text("¡Gracias, Ana! Enviamos tu pedido " + lastOutput(request).path("datos").path("pedido").asText() + " al restaurante."));
    // El domicilio exige una cuenta configurada. La prueba no depende de otros casos de pagos.
    UUID bank = UUID.randomUUID();
    db.sql("""
        WITH bank AS (
          INSERT INTO bank_catalog(id,restaurante_id,name) VALUES(:id,:r,'Banco Domicilio de Prueba')
          RETURNING id,restaurante_id
        )
        INSERT INTO bank_transfer_account(id,restaurante_id,bank_catalog_id,account_type,account_number,holder_name)
        SELECT gen_random_uuid(),restaurante_id,id,'AHORROS','12345678','Restaurante de prueba' FROM bank
        """).bind("id", bank).bind("r", UUID.fromString("11111111-1111-1111-1111-111111111111")).fetch().rowsUpdated().block();
    RagTestChatController.ChatState confirmed;
    try {
      confirmed = send(chat.id(), "confirmo");
    } finally {
      db.sql("DELETE FROM bank_transfer_account WHERE bank_catalog_id=:id").bind("id", bank).fetch().rowsUpdated().block();
      db.sql("DELETE FROM bank_catalog WHERE id=:id").bind("id", bank).fetch().rowsUpdated().block();
    }
    assertThat(confirmed.cart().status()).isEqualTo("SUBMITTED");
    assertThat(confirmed.messages().getLast().body()).contains("PED-");
    assertThat(confirmed.messages().getLast().trace().calls()).extracting(RagTestChatController.ToolCallView::code).containsExactly("PEDIDO_CREADO");
    String historyContext = ((UserInput) model.requests.getFirst().transcript().getFirst()).text();
    assertThat(historyContext).contains("Resumen vigente ya mostrado al cliente: sí", "Asistente: Hola, soy Dinia", "Tu resumen");
  }

  @Test
  void functionErrorsReachTheModelAsDataAndNothingChanges() {
    model.script(
        request -> call("agregar_unidades", """
            {"items":[{"plato":"Pizza hawaiana","variante":null,"cantidad":1,"extras":[],"sin":[]}]}"""),
        request -> {
          JsonNode output = lastOutput(request);
          assertThat(output.path("ok").asBoolean()).isFalse();
          assertThat(output.path("codigo").asText()).isEqualTo("PLATO_NO_ENCONTRADO");
          return text("No tenemos pizza. Te puedo ofrecer " + output.path("errores").get(0).path("candidatos").get(0).asText() + ".");
        });
    var state = send(start().id(), "Una pizza hawaiana");
    assertThat(state.cart().items()).isEmpty();
    assertThat(state.messages().getLast().trace().calls()).singleElement()
        .satisfies(call -> assertThat(call.ok()).isFalse());
  }

  @Test
  void outsideOpeningHoursDoesNotTakeAnOrderAndStillAllowsInformation() {
    UUID closed = UUID.randomUUID();
    int today = ZonedDateTime.now(ZoneId.of("America/Guayaquil")).getDayOfWeek().getValue() % 7;
    db.sql("INSERT INTO opening_hours(id,restaurante_id,day_of_week,closed) VALUES(:id,:r,:day,true)")
        .bind("id", closed).bind("r", UUID.fromString("11111111-1111-1111-1111-111111111111"))
        .bind("day", today).fetch().rowsUpdated().block();
    try {
      model.script(
          request -> call("agregar_unidades", """
              {"items":[{"plato":"Limonada","variante":null,"cantidad":1,"extras":[],"sin":[]}]}"""),
          request -> {
            assertThat(lastOutput(request).path("codigo").asText()).isEqualTo("FUERA_DE_HORARIO");
            return text("Estamos fuera del horario de atención, pero agregué una limonada.");
          },
          request -> text("Ahora estamos fuera del horario de atención y no podemos tomar pedidos. Puedo contarte qué lleva la limonada o mostrarte el menú."));
      var state = send(start().id(), "Quiero una limonada");
      assertThat(state.cart().items()).isEmpty();
      assertThat(state.messages().getLast().body()).contains("no podemos tomar pedidos", "mostrarte el menú").doesNotContain("agregué");
      assertThat(model.requests).hasSize(3);
      assertThat(model.requests.getLast().toolsEnabled()).isFalse();
    } finally {
      db.sql("DELETE FROM opening_hours WHERE id=:id").bind("id", closed).fetch().rowsUpdated().block();
    }
  }

  @Test
  void firstGreetingPresentsDiniaAsVirtualWaitressEvenWithOldModelWording() {
    model.script(request -> text("Hola, soy Dinia, el bot del restaurante. ¿Qué te gustaría pedir?"));
    String answer = send(start().id(), "hola").messages().getLast().body();
    assertThat(answer).contains("soy Dinia, tu mesera virtual")
      .doesNotContain("bot", ConversationAgentLoop.FIRST_REPLY_INTRO);
  }

  @Test
  void firstGreetingOutsideOpeningHoursMentionsInformationIsStillAvailable() {
    UUID closed = UUID.randomUUID();
    int today = ZonedDateTime.now(ZoneId.of("America/Guayaquil")).getDayOfWeek().getValue() % 7;
    db.sql("INSERT INTO opening_hours(id,restaurante_id,day_of_week,closed) VALUES(:id,:r,:day,true)")
        .bind("id", closed).bind("r", UUID.fromString("11111111-1111-1111-1111-111111111111"))
        .bind("day", today).fetch().rowsUpdated().block();
    try {
      model.script(request -> text("Hola, tenemos encebollado y limonada. ¿Quieres información de alguno?"));
      var state = send(start().id(), "hola");
      assertThat(state.messages().getLast().body()).contains("soy Dinia, tu mesera virtual", "no podemos tomar pedidos", "información del menú").doesNotContain("Soy un bot");
      assertThat(state.cart().items()).isEmpty();
    } finally {
      db.sql("DELETE FROM opening_hours WHERE id=:id").bind("id", closed).fetch().rowsUpdated().block();
    }
  }

  @Test
  void theRoundLimitForcesAFinalAnswerWithoutFunctions() {
    model.script(request -> request.toolsEnabled() ? call("ver_carrito", "{}") : text("Tu carrito está vacío. ¿Qué te gustaría pedir?"));
    var state = send(start().id(), "¿qué tengo?");
    assertThat(model.requests).hasSize(7);
    assertThat(model.requests.getLast().toolsEnabled()).isFalse();
    assertThat(state.messages().getLast().trace().calls()).hasSize(6);
    assertThat(state.messages().getLast().body()).startsWith(ConversationAgentLoop.FIRST_REPLY_INTRO).contains("Tu carrito está vacío");
  }

  @Test
  void aFalseConfirmationClaimIsRewrittenOnceAndThenReplaced() {
    model.script(request -> text("¡Listo! Tu pedido quedó confirmado."));
    var state = send(start().id(), "sí");
    assertThat(model.requests).hasSize(2);
    assertThat(model.requests.getLast().toolsEnabled()).isFalse();
    assertThat(((UserInput) model.requests.getLast().transcript().getLast()).text()).startsWith("Corrección interna");
    assertThat(state.messages().getLast().body()).isEqualTo(ConversationAgentLoop.FIRST_REPLY_INTRO + "\n\n" + ConversationAgentLoop.NOT_CONFIRMED_NOTICE);
    assertThat(state.cart().status()).isNotEqualTo("SUBMITTED");
  }

  @Test
  void aRepeatedMutationInTheSameMessageIsNotAppliedTwice() {
    String lemonade = """
        {"items":[{"plato":"Limonada","variante":null,"cantidad":1,"extras":[],"sin":[]}]}""";
    model.script(request -> call("agregar_unidades", lemonade), request -> call("agregar_unidades", lemonade), request -> text("Agregué una limonada de $1.50."));
    var state = send(start().id(), "una limonada");
    assertThat(state.cart().items()).hasSize(1);
    assertThat(state.messages().getLast().trace().calls()).extracting(RagTestChatController.ToolCallView::code).containsExactly("OK", "YA_APLICADO");
  }

  @Test
  void handoffSuspendsFunctionsAndAllergyNeverCallsTheModel() {
    model.script(request -> call("derivar_a_persona", "{\"motivo\":\"El cliente pidió hablar con una persona\"}"),
        request -> text("Claro, una persona del restaurante continuará contigo por este chat."));
    var handedOff = send(start().id(), "quiero hablar con una persona");
    assertThat(handedOff.controlMode()).isEqualTo("HUMAN");
    assertThat(model.requests).hasSize(2);
    assertThat(model.requests.getLast().toolsEnabled()).isFalse();

    model.requests.clear();
    var allergy = send(start().id(), "Soy alérgico al maní, ¿el encebollado tiene?");
    assertThat(allergy.controlMode()).isEqualTo("HUMAN");
    assertThat(allergy.messages().getLast().trace()).isNull();
    assertThat(model.requests).isEmpty();
    verify(languageModel, org.mockito.Mockito.times(2)).next(any());
  }

  @Test
  void twoMessagesSentAtOnceToTheSameConversationAreAnsweredInOrder() throws Exception {
    AtomicInteger inFlight = new AtomicInteger();
    AtomicInteger peak = new AtomicInteger();
    org.mockito.Mockito.doAnswer(invocation -> Mono.defer(() -> {
      peak.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
      return Mono.delay(Duration.ofMillis(300)).thenReturn(text("Listo, te leo."));
    }).doFinally(signal -> inFlight.decrementAndGet())).when(languageModel).next(any());
    UUID conversation = start().id();

    var first = CompletableFuture.supplyAsync(() -> send(conversation, "una limonada"));
    var second = CompletableFuture.supplyAsync(() -> send(conversation, "y un encebollado"));
    CompletableFuture.allOf(first, second).get(20, TimeUnit.SECONDS);

    assertThat(peak.get()).isEqualTo(1);
    var state = as(ADMIN).get().uri("/api/v1/admin/rag-test/conversations/{id}", conversation).exchange()
        .expectStatus().isOk().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(state.messages()).extracting(RagTestChatController.Message::authorType).containsExactly("CUSTOMER", "AGENT", "CUSTOMER", "AGENT");
  }

  @Test
  void detectsConfirmationClaimsButNotInvitationsToConfirm() {
    assertThat(ConversationAgentLoop.claimsConfirmed("Tu pedido quedó confirmado.")).isTrue();
    assertThat(ConversationAgentLoop.claimsConfirmed("Ya enviamos tu pedido al restaurante.")).isTrue();
    assertThat(ConversationAgentLoop.claimsConfirmed("Tu pedido está listo para confirmar. Responde «confirmo».")).isFalse();
    assertThat(ConversationAgentLoop.claimsConfirmed("Tu pedido aún no está confirmado.")).isFalse();
    assertThat(ConversationAgentLoop.showsTotal("Total: $9,00", new java.math.BigDecimal("9.00"))).isTrue();
  }

  private RagTestChatController.ChatState start() {
    var state = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations").exchange()
        .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(state).isNotNull();
    return state;
  }

  private RagTestChatController.ChatState send(UUID conversation, String body) {
    var state = as(ADMIN).post().uri("/api/v1/admin/rag-test/conversations/{id}/messages", conversation)
        .bodyValue(java.util.Map.of("body", body)).exchange()
        .expectStatus().isOk().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(state).isNotNull();
    return state;
  }
}
