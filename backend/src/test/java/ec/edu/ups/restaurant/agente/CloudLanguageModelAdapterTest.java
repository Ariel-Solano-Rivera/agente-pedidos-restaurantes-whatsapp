package ec.edu.ups.restaurant.agente;

import static org.assertj.core.api.Assertions.assertThat;

import ec.edu.ups.restaurant.agente.LanguageModelPort.AgentContext;
import ec.edu.ups.restaurant.common.ApiException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class CloudLanguageModelAdapterTest {

  @Test
  void usesGroqResponsesEndpointAndExtractsText() {
    AtomicReference<ClientRequest> captured = new AtomicReference<>();
    WebClient.Builder builder = WebClient.builder().exchangeFunction(request -> {
      captured.set(request);
      return Mono.just(ClientResponse.create(HttpStatus.OK)
          .header(HttpHeaders.CONTENT_TYPE, "application/json")
          .body("{\"output\":[{\"content\":[{\"type\":\"output_text\",\"text\":\"Tenemos encebollado disponible.\"}]}]}")
          .build());
    });
    var adapter = new CloudLanguageModelAdapter(properties("groq", "groq-test-key", ""), builder);

    StepVerifier.create(adapter.reply(context()))
        .expectNext("Tenemos encebollado disponible.")
        .verifyComplete();

    assertThat(captured.get().url().toString()).isEqualTo("https://api.groq.com/openai/v1/responses");
    assertThat(captured.get().headers().getFirst(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer groq-test-key");
  }

  @Test
  void serializesStructuredToolResultWithoutCastingJsonToText() {
    WebClient.Builder builder = WebClient.builder().exchangeFunction(request -> Mono.just(ClientResponse.create(HttpStatus.OK)
      .header(HttpHeaders.CONTENT_TYPE, "application/json")
      .body("{\"output\":[{\"content\":[{\"type\":\"output_text\",\"text\":\"Tenemos ambas opciones.\"}]}]}")
      .build()));
    var adapter = new CloudLanguageModelAdapter(properties("groq", "test-key", ""), builder);
    var withMenu = new AgentContext("Mar Azul", "Cliente de prueba", "hola como vas", List.of(), List.of(),
      "Recepción activa.", new LanguageModelPort.ToolResult("MENU_AVAILABILITY", Map.of(
        "offers", List.of(Map.of("dish", "Encebollado clásico", "price", "5.50"),
          Map.of("dish", "Limonada", "price", "1.50")), "completeCatalog", true)));

    StepVerifier.create(adapter.reply(withMenu)).expectNext("Tenemos ambas opciones.").verifyComplete();
  }

  @Test
  void canSwitchToOpenAiWithoutChangingThePort() {
    var properties = properties("openai", "", "openai-test-key");

    assertThat(properties.activeProvider().displayName()).isEqualTo("OpenAI");
    assertThat(properties.activeProvider().baseUrl()).isEqualTo("https://api.openai.com/v1");
    assertThat(properties.activeProvider().apiKey()).isEqualTo("openai-test-key");
  }

  @Test
  void reportsMissingKeyForTheSelectedProvider() {
    var adapter = new CloudLanguageModelAdapter(properties("groq", "", ""), WebClient.builder());

    StepVerifier.create(adapter.reply(context()))
        .expectErrorSatisfies(error -> {
          assertThat(error).isInstanceOf(ApiException.class);
          assertThat(((ApiException) error).code()).isEqualTo("LLM_NOT_CONFIGURED");
          assertThat(error.getMessage()).contains("GROQ_API_KEY");
        })
        .verify();
  }

  @Test
  void interpretsStructuredActionFromResponsesApi() {
    WebClient.Builder builder = WebClient.builder().exchangeFunction(request -> Mono.just(ClientResponse.create(HttpStatus.OK)
      .header(HttpHeaders.CONTENT_TYPE, "application/json")
      .body("{\"output\":[{\"content\":[{\"type\":\"output_text\",\"text\":\"{\\\"action\\\":\\\"REPLACE\\\",\\\"items\\\":[{\\\"dish\\\":\\\"Limonada\\\",\\\"quantity\\\":1,\\\"removedIngredients\\\":[]}]}\"}]}]}")
      .build()));
    var adapter = new CloudLanguageModelAdapter(properties("groq", "test-key", ""), builder);
    var context = new LanguageModelPort.IntentContext("Mejor solo una limonada", List.of(),
      List.of("Limonada"), List.of("Encebollado clásico"), "FULFILLMENT", null);
    StepVerifier.create(adapter.interpret(context))
      .assertNext(decision -> {
        assertThat(decision.action()).isEqualTo("REPLACE");
        assertThat(decision.items()).extracting(LanguageModelPort.IntentItem::dish).containsExactly("Limonada");
      }).verifyComplete();
  }

  @Test
  void interpretsSeveralActionsEvenWhenTopLevelActionIsOmitted() throws Exception {
    String proposed = """
      {"actions":[
        {"action":"EDIT","targetDish":"Encebollado clásico","items":[{"dish":"Encebollado clásico","quantity":1,"removedIngredients":["Pescado"]}]},
        {"action":"ADD","items":[{"dish":"Limonada","quantity":1,"removedIngredients":[]}]},
        {"action":"CHECKOUT","mode":"DELIVERY"}
      ]}
      """;
    String envelope = new ObjectMapper().writeValueAsString(Map.of("output", List.of(
      Map.of("content", List.of(Map.of("type", "output_text", "text", proposed))))));
    WebClient.Builder builder = WebClient.builder().exchangeFunction(request -> Mono.just(ClientResponse.create(HttpStatus.OK)
      .header(HttpHeaders.CONTENT_TYPE, "application/json").body(envelope).build()));
    var adapter = new CloudLanguageModelAdapter(properties("groq", "test-key", ""), builder);
    var context = new LanguageModelPort.IntentContext("Sin pescado y una limonada para domicilio", List.of(),
      List.of("Encebollado clásico", "Limonada"), List.of("Encebollado clásico"), "FULFILLMENT", null);
    StepVerifier.create(adapter.interpret(context)).assertNext(decision -> {
      assertThat(decision.actions()).extracting(LanguageModelPort.IntentAction::action)
        .containsExactly("EDIT", "ADD", "CHECKOUT");
      assertThat(decision.actions().getLast().mode()).isEqualTo("DELIVERY");
    }).verifyComplete();
  }

  private static LanguageModelProperties properties(String provider, String groqKey, String openAiKey) {
    return properties(provider, groqKey, openAiKey, "low", null);
  }

  private static LanguageModelProperties properties(String provider, String groqKey, String openAiKey,
      String effort, Double temperature) {
    return new LanguageModelProperties(
        provider,
        1200,
        effort,
        temperature,
        groqKey,
        "openai/gpt-oss-120b",
        "https://api.groq.com/openai/v1/",
        openAiKey,
        "gpt-6-luna",
        "https://api.openai.com/v1/");
  }

  private static AgentContext context() {
    return new AgentContext(
        "Mar Azul",
        "Cliente de prueba",
        "¿Qué platos con pescado tienen?",
        List.of(),
        List.of(),
        "Recepción activa.");
  }
}
