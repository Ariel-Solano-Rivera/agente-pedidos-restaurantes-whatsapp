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
import java.time.Duration;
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
    assertThat(first.tools()).hasSize(13);
    assertThat(first.toolsEnabled()).isTrue();
    assertThat(first.instructions()).contains("asistente de ventas");
    String context = ((UserInput) first.transcript().getFirst()).text();
    assertThat(context).contains("Menú vigente", "Encebollado clásico", "se puede quitar: Cebolla, Pescado", "Mensaje actual del cliente: Quiero un encebollado")
        .doesNotContain("11111111-1111-1111-1111-111111111111");

    model.script(
        request -> call("confirmar_pedido", "{}"),
        request -> text("¡Gracias, Ana! Enviamos tu pedido " + lastOutput(request).path("datos").path("pedido").asText() + " al restaurante."));
    var confirmed = send(chat.id(), "confirmo");
    assertThat(confirmed.cart().status()).isEqualTo("SUBMITTED");
    assertThat(confirmed.messages().getLast().body()).contains("PED-");
    assertThat(confirmed.messages().getLast().trace().calls()).extracting(RagTestChatController.ToolCallView::code).containsExactly("PEDIDO_CREADO");
    String historyContext = ((UserInput) model.requests.getFirst().transcript().getFirst()).text();
    assertThat(historyContext).contains("Resumen vigente ya mostrado al cliente: sí", "Asistente: Tu resumen");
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
  void theRoundLimitForcesAFinalAnswerWithoutFunctions() {
    model.script(request -> request.toolsEnabled() ? call("ver_carrito", "{}") : text("Tu carrito está vacío. ¿Qué te gustaría pedir?"));
    var state = send(start().id(), "¿qué tengo?");
    assertThat(model.requests).hasSize(7);
    assertThat(model.requests.getLast().toolsEnabled()).isFalse();
    assertThat(state.messages().getLast().trace().calls()).hasSize(6);
    assertThat(state.messages().getLast().body()).startsWith("Tu carrito está vacío");
  }

  @Test
  void aFalseConfirmationClaimIsRewrittenOnceAndThenReplaced() {
    model.script(request -> text("¡Listo! Tu pedido quedó confirmado."));
    var state = send(start().id(), "sí");
    assertThat(model.requests).hasSize(2);
    assertThat(model.requests.getLast().toolsEnabled()).isFalse();
    assertThat(((UserInput) model.requests.getLast().transcript().getLast()).text()).startsWith("Corrección interna");
    assertThat(state.messages().getLast().body()).isEqualTo(ConversationAgentLoop.NOT_CONFIRMED_NOTICE);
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
