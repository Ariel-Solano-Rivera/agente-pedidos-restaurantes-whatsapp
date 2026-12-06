package ec.edu.ups.restaurant.agente;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.doAnswer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ModelOutput;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ModelRequest;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ModelTurn;
import ec.edu.ups.restaurant.agente.LanguageModelPort.TokenUsage;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ToolCall;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ToolOutput;
import ec.edu.ups.restaurant.agente.LanguageModelPort.UserInput;
import ec.edu.ups.restaurant.support.IntegrationTest;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.mock.mockito.MockBean;
import reactor.core.publisher.Mono;

/** Ciclo con funciones a través de Pruebas RAG, con un modelo guionado que reacciona a lo que el backend le devuelve. */
class ConversationAgentLoopIntegrationTest extends IntegrationTest {
  private static final ObjectMapper JSON = new ObjectMapper();

  @MockBean LanguageModelPort languageModel;
  private final List<ModelRequest> requests = new CopyOnWriteArrayList<>();

  @Test
  void severalCallsUpdateTheCartShowTheSummaryAndConfirmOnce() {
    script(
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

    ModelRequest first = requests.getFirst();
    assertThat(first.tools()).hasSize(12);
    assertThat(first.toolsEnabled()).isTrue();
    assertThat(first.instructions()).contains("asistente de ventas");
    String context = ((UserInput) first.transcript().getFirst()).text();
    assertThat(context).contains("Menú vigente", "Encebollado clásico", "se puede quitar: Cebolla, Pescado", "Mensaje actual del cliente: Quiero un encebollado")
        .doesNotContain("11111111-1111-1111-1111-111111111111");

    requests.clear();
    script(
        request -> call("confirmar_pedido", "{}"),
        request -> text("¡Gracias, Ana! Enviamos tu pedido " + lastOutput(request).path("datos").path("pedido").asText() + " al restaurante."));
    var confirmed = send(chat.id(), "confirmo");
    assertThat(confirmed.cart().status()).isEqualTo("SUBMITTED");
    assertThat(confirmed.messages().getLast().body()).contains("PED-");
    assertThat(confirmed.messages().getLast().trace().calls()).extracting(RagTestChatController.ToolCallView::code).containsExactly("PEDIDO_CREADO");
    String historyContext = ((UserInput) requests.getFirst().transcript().getFirst()).text();
    assertThat(historyContext).contains("Resumen vigente ya mostrado al cliente: sí", "Asistente: Tu resumen");
  }

  @Test
  void functionErrorsReachTheModelAsDataAndNothingChanges() {
    script(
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
    script(request -> request.toolsEnabled() ? call("ver_carrito", "{}") : text("Tu carrito está vacío. ¿Qué te gustaría pedir?"));
    var state = send(start().id(), "¿qué tengo?");
    assertThat(requests).hasSize(7);
    assertThat(requests.getLast().toolsEnabled()).isFalse();
    assertThat(state.messages().getLast().trace().calls()).hasSize(6);
    assertThat(state.messages().getLast().body()).startsWith("Tu carrito está vacío");
  }

  @Test
  void aFalseConfirmationClaimIsRewrittenOnceAndThenReplaced() {
    script(request -> text("¡Listo! Tu pedido quedó confirmado."));
    var state = send(start().id(), "sí");
    assertThat(requests).hasSize(2);
    assertThat(requests.getLast().toolsEnabled()).isFalse();
    assertThat(((UserInput) requests.getLast().transcript().getLast()).text()).startsWith("Corrección interna");
    assertThat(state.messages().getLast().body()).isEqualTo(ConversationAgentLoop.NOT_CONFIRMED_NOTICE);
    assertThat(state.cart().status()).isNotEqualTo("SUBMITTED");
  }

  @Test
  void aRepeatedMutationInTheSameMessageIsNotAppliedTwice() {
    String lemonade = """
        {"items":[{"plato":"Limonada","variante":null,"cantidad":1,"extras":[],"sin":[]}]}""";
    script(request -> call("agregar_unidades", lemonade), request -> call("agregar_unidades", lemonade), request -> text("Agregué una limonada de $1.50."));
    var state = send(start().id(), "una limonada");
    assertThat(state.cart().items()).hasSize(1);
    assertThat(state.messages().getLast().trace().calls()).extracting(RagTestChatController.ToolCallView::code).containsExactly("OK", "YA_APLICADO");
  }

  @Test
  void handoffSuspendsFunctionsAndAllergyNeverCallsTheModel() {
    script(request -> call("derivar_a_persona", "{\"motivo\":\"El cliente pidió hablar con una persona\"}"),
        request -> text("Claro, una persona del restaurante continuará contigo por este chat."));
    var handedOff = send(start().id(), "quiero hablar con una persona");
    assertThat(handedOff.controlMode()).isEqualTo("HUMAN");
    assertThat(requests).hasSize(2);
    assertThat(requests.getLast().toolsEnabled()).isFalse();

    requests.clear();
    var allergy = send(start().id(), "Soy alérgico al maní, ¿el encebollado tiene?");
    assertThat(allergy.controlMode()).isEqualTo("HUMAN");
    assertThat(allergy.messages().getLast().trace()).isNull();
    assertThat(requests).isEmpty();
    verify(languageModel, org.mockito.Mockito.times(2)).next(any());
  }

  @Test
  void detectsConfirmationClaimsButNotInvitationsToConfirm() {
    assertThat(ConversationAgentLoop.claimsConfirmed("Tu pedido quedó confirmado.")).isTrue();
    assertThat(ConversationAgentLoop.claimsConfirmed("Ya enviamos tu pedido al restaurante.")).isTrue();
    assertThat(ConversationAgentLoop.claimsConfirmed("Tu pedido está listo para confirmar. Responde «confirmo».")).isFalse();
    assertThat(ConversationAgentLoop.claimsConfirmed("Tu pedido aún no está confirmado.")).isFalse();
    assertThat(ConversationAgentLoop.showsTotal("Total: $9,00", new java.math.BigDecimal("9.00"))).isTrue();
  }

  @SafeVarargs
  private void script(Function<ModelRequest, ModelTurn>... steps) {
    AtomicInteger index = new AtomicInteger();
    doAnswer(invocation -> {
      ModelRequest request = invocation.getArgument(0);
      requests.add(request);
      return Mono.just(steps[Math.min(index.getAndIncrement(), steps.length - 1)].apply(request));
    }).when(languageModel).next(any());
  }

  private static ModelTurn call(String name, String arguments) {
    String id = "call_" + UUID.randomUUID();
    return new ModelTurn("", List.of(new ToolCall(id, name, arguments)), new ModelOutput("openai", List.of()), new TokenUsage(1000, 500, 40, 10), false);
  }

  private static ModelTurn text(String text) {
    return new ModelTurn(text, List.of(), new ModelOutput("openai", List.of()), new TokenUsage(1000, 500, 60, 0), false);
  }

  private static JsonNode lastOutput(ModelRequest request) {
    ToolOutput output = (ToolOutput) request.transcript().stream().filter(ToolOutput.class::isInstance).reduce((first, second) -> second).orElseThrow();
    try {
      return JSON.readTree(output.output());
    } catch (Exception invalid) {
      throw new IllegalStateException(invalid);
    }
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
