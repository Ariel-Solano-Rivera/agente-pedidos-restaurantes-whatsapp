package ec.edu.ups.restaurant.agente;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ModelOutput;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ModelRequest;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ToolDefinition;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ToolOutput;
import ec.edu.ups.restaurant.agente.LanguageModelPort.TranscriptItem;
import ec.edu.ups.restaurant.agente.LanguageModelPort.UserInput;
import ec.edu.ups.restaurant.common.ApiException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.codec.HttpMessageWriter;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.mock.http.client.reactive.MockClientHttpRequest;
import org.springframework.web.reactive.function.BodyInserter;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/** Formatos verificados en la documentación oficial: OpenAI Responses sin estado y Groq Chat Completions. */
class ToolCallingAdapterTest {
  private static final ObjectMapper JSON = new ObjectMapper();

  @Test
  void openAiSendsStatelessStrictToolsAndParsesTheFunctionCallWithUsage() throws Exception {
    var provider = new FakeProvider().ok("""
        {"id":"resp_1","status":"completed","output":[
          {"id":"rs_1","type":"reasoning","summary":[],"encrypted_content":"cifrado-1"},
          {"id":"fc_1","type":"function_call","call_id":"call_1","name":"ver_carrito","arguments":"{}","status":"completed"}],
         "usage":{"input_tokens":1500,"input_tokens_details":{"cached_tokens":1024},"output_tokens":90,
                  "output_tokens_details":{"reasoning_tokens":40},"total_tokens":1590}}
        """);
    var adapter = new CloudLanguageModelAdapter(properties("openai", "low", null), provider.builder());

    StepVerifier.create(adapter.next(request(true, new UserInput("Hola")))).assertNext(turn -> {
      assertThat(turn.calls()).singleElement().satisfies(call -> {
        assertThat(call.callId()).isEqualTo("call_1");
        assertThat(call.name()).isEqualTo("ver_carrito");
        assertThat(call.arguments()).isEqualTo("{}");
      });
      assertThat(turn.text()).isEmpty();
      assertThat(turn.incomplete()).isFalse();
      assertThat(turn.usage()).isEqualTo(new LanguageModelPort.TokenUsage(1500, 1024, 90, 40));
      assertThat(turn.replay().provider()).isEqualTo("openai");
      assertThat(turn.replay().items()).extracting(item -> item.path("type").asText()).containsExactly("reasoning", "function_call");
    }).verifyComplete();

    assertThat(provider.urls).containsExactly("https://api.openai.com/v1/responses");
    assertThat(provider.authorizations).containsExactly("Bearer openai-key");
    JsonNode body = provider.bodies.getFirst();
    assertThat(body.path("model").asText()).isEqualTo("gpt-6-luna");
    assertThat(body.path("store").asBoolean(true)).isFalse();
    assertThat(body.has("include")).isFalse();
    assertThat(body.has("previous_response_id")).isFalse();
    assertThat(body.has("temperature")).isFalse();
    assertThat(body.path("instructions").asText()).isEqualTo("Guía de prueba");
    assertThat(body.path("input").get(0).path("role").asText()).isEqualTo("user");
    assertThat(body.path("max_output_tokens").asInt()).isEqualTo(1200);
    assertThat(body.path("reasoning").path("effort").asText()).isEqualTo("low");
    assertThat(body.path("tool_choice").asText()).isEqualTo("auto");
    assertThat(body.path("parallel_tool_calls").asBoolean(true)).isFalse();
    JsonNode tool = body.path("tools").get(0);
    assertThat(tool.path("type").asText()).isEqualTo("function");
    assertThat(tool.path("name").asText()).isEqualTo("ver_carrito");
    assertThat(tool.path("strict").asBoolean()).isTrue();
    assertThat(tool.path("parameters").path("additionalProperties").asBoolean(true)).isFalse();
  }

  @Test
  void openAiReplaysReasoningAndCallsBeforeTheOutputsAndReadsTheFinalText() throws Exception {
    var provider = new FakeProvider().ok("""
        {"status":"completed","output":[{"id":"msg_1","type":"message","role":"assistant",
          "content":[{"type":"output_text","text":"Listo, tu carrito está vacío."}]}],
         "usage":{"input_tokens":1700,"input_tokens_details":{"cached_tokens":1500},"output_tokens":20,
                  "output_tokens_details":{"reasoning_tokens":0}}}
        """);
    var adapter = new CloudLanguageModelAdapter(properties("openai", "low", null), provider.builder());
    var previous = new ModelOutput("openai", List.of(
        JSON.readTree("{\"id\":\"rs_1\",\"type\":\"reasoning\",\"summary\":[],\"encrypted_content\":\"cifrado-1\"}"),
        JSON.readTree("{\"id\":\"fc_1\",\"type\":\"function_call\",\"call_id\":\"call_1\",\"name\":\"ver_carrito\",\"arguments\":\"{}\"}")));

    StepVerifier.create(adapter.next(request(false, new UserInput("¿Qué tengo?"), previous,
        new ToolOutput("call_1", "ver_carrito", "{\"ok\":true,\"codigo\":\"OK\"}"))))
      .assertNext(turn -> {
        assertThat(turn.text()).isEqualTo("Listo, tu carrito está vacío.");
        assertThat(turn.calls()).isEmpty();
        assertThat(turn.usage().cachedInput()).isEqualTo(1500);
      }).verifyComplete();

    JsonNode input = provider.bodies.getFirst().path("input");
    assertThat(input).hasSize(4);
    assertThat(input.get(1).path("type").asText()).isEqualTo("reasoning");
    assertThat(input.get(1).path("encrypted_content").asText()).isEqualTo("cifrado-1");
    assertThat(input.get(2).path("type").asText()).isEqualTo("function_call");
    assertThat(input.get(3).path("type").asText()).isEqualTo("function_call_output");
    assertThat(input.get(3).path("call_id").asText()).isEqualTo("call_1");
    assertThat(input.get(3).path("output").isTextual()).isTrue();
    assertThat(provider.bodies.getFirst().path("tool_choice").asText()).isEqualTo("none");
  }

  @Test
  void openAiMarksTheTurnIncompleteWhenOutputTokensRunOut() {
    var provider = new FakeProvider().ok("""
        {"status":"incomplete","incomplete_details":{"reason":"max_output_tokens"},
         "output":[{"id":"rs_1","type":"reasoning","summary":[],"encrypted_content":"cifrado"}],
         "usage":{"input_tokens":900,"output_tokens":1200,"output_tokens_details":{"reasoning_tokens":1200}}}
        """);
    var adapter = new CloudLanguageModelAdapter(properties("openai", "low", null), provider.builder());

    StepVerifier.create(adapter.next(request(true, new UserInput("Hola")))).assertNext(turn -> {
      assertThat(turn.incomplete()).isTrue();
      assertThat(turn.text()).isEmpty();
      assertThat(turn.calls()).isEmpty();
    }).verifyComplete();
  }

  @Test
  void groqUsesChatCompletionsWithoutStrictAndReplaysTheAssistantCallWithoutReasoning() {
    var provider = new FakeProvider()
        .ok("""
            {"choices":[{"index":0,"finish_reason":"tool_calls","message":{"role":"assistant","content":null,
              "reasoning":"pensamiento interno","tool_calls":[{"id":"call_g1","type":"function",
              "function":{"name":"ver_carrito","arguments":"{}"}}]}}],
             "usage":{"prompt_tokens":900,"completion_tokens":60,"prompt_tokens_details":{"cached_tokens":512}}}
            """)
        .ok("""
            {"choices":[{"index":0,"finish_reason":"stop","message":{"role":"assistant","content":"Tu carrito está vacío."}}],
             "usage":{"prompt_tokens":980,"completion_tokens":25}}
            """);
    var adapter = new CloudLanguageModelAdapter(properties("groq", "low", null), provider.builder());
    List<TranscriptItem> transcript = new ArrayList<>(List.of(new UserInput("¿Qué tengo?")));

    StepVerifier.create(adapter.next(request(true, transcript.toArray(TranscriptItem[]::new)))).assertNext(turn -> {
      assertThat(turn.calls()).singleElement().satisfies(call -> assertThat(call.callId()).isEqualTo("call_g1"));
      assertThat(turn.usage()).isEqualTo(new LanguageModelPort.TokenUsage(900, 512, 60, 0));
      assertThat(turn.replay().items()).singleElement().satisfies(item -> {
        assertThat(item.has("reasoning")).isFalse();
        assertThat(item.path("tool_calls").get(0).path("function").path("name").asText()).isEqualTo("ver_carrito");
      });
      transcript.add(turn.replay());
      transcript.add(new ToolOutput("call_g1", "ver_carrito", "{\"ok\":true}"));
    }).verifyComplete();

    StepVerifier.create(adapter.next(request(true, transcript.toArray(TranscriptItem[]::new))))
      .assertNext(turn -> assertThat(turn.text()).isEqualTo("Tu carrito está vacío.")).verifyComplete();

    assertThat(provider.urls).containsOnly("https://api.groq.com/openai/v1/chat/completions");
    JsonNode first = provider.bodies.getFirst();
    assertThat(first.path("model").asText()).isEqualTo("openai/gpt-oss-120b");
    assertThat(first.path("messages").get(0).path("role").asText()).isEqualTo("system");
    assertThat(first.path("messages").get(1).path("role").asText()).isEqualTo("user");
    assertThat(first.path("max_completion_tokens").asInt()).isEqualTo(1200);
    assertThat(first.path("reasoning_effort").asText()).isEqualTo("low");
    assertThat(first.path("parallel_tool_calls").asBoolean(true)).isFalse();
    assertThat(first.has("store")).isFalse();
    assertThat(first.has("max_tokens")).isFalse();
    JsonNode tool = first.path("tools").get(0);
    assertThat(tool.path("type").asText()).isEqualTo("function");
    assertThat(tool.path("function").path("name").asText()).isEqualTo("ver_carrito");
    assertThat(tool.has("strict")).isFalse();
    assertThat(tool.path("function").has("strict")).isFalse();
    JsonNode messages = provider.bodies.get(1).path("messages");
    assertThat(messages).hasSize(4);
    assertThat(messages.get(2).path("role").asText()).isEqualTo("assistant");
    assertThat(messages.get(2).has("reasoning")).isFalse();
    assertThat(messages.get(3).path("role").asText()).isEqualTo("tool");
    assertThat(messages.get(3).path("tool_call_id").asText()).isEqualTo("call_g1");
    assertThat(messages.get(3).path("name").asText()).isEqualTo("ver_carrito");
  }

  @Test
  void sendsTemperatureOnlyWhenConfiguredAndEffortOnlyWhenTheProviderAcceptsIt() {
    var groq = new FakeProvider().ok("{\"choices\":[{\"message\":{\"content\":\"Hola\"},\"finish_reason\":\"stop\"}]}");
    StepVerifier.create(new CloudLanguageModelAdapter(properties("groq", "xhigh", 0.4), groq.builder())
        .next(request(true, new UserInput("Hola")))).expectNextCount(1).verifyComplete();
    assertThat(groq.bodies.getFirst().has("reasoning_effort")).isFalse();
    assertThat(groq.bodies.getFirst().path("temperature").asDouble()).isEqualTo(0.4);

    var openAi = new FakeProvider().ok("{\"status\":\"completed\",\"output\":[]}");
    StepVerifier.create(new CloudLanguageModelAdapter(properties("openai", "", null), openAi.builder())
        .next(request(true, new UserInput("Hola")))).expectNextCount(1).verifyComplete();
    assertThat(openAi.bodies.getFirst().has("reasoning")).isFalse();
    assertThat(openAi.bodies.getFirst().has("temperature")).isFalse();
  }

  @Test
  void rateLimitWaitsAndRetriesOnceBeforeReportingIt() {
    var recovered = new FakeProvider().status(429, "0", "{\"error\":{\"type\":\"rate_limit_error\",\"code\":\"slow_down\"}}")
        .ok("{\"status\":\"completed\",\"output\":[]}");
    StepVerifier.create(new CloudLanguageModelAdapter(properties("openai", "low", null), recovered.builder())
        .next(request(true, new UserInput("Hola")))).expectNextCount(1).verifyComplete();
    assertThat(recovered.urls).hasSize(2);

    var stillLimited = new FakeProvider().status(429, "0", "").status(429, "0", "");
    StepVerifier.create(new CloudLanguageModelAdapter(properties("groq", "low", null), stillLimited.builder())
        .next(request(true, new UserInput("Hola"))))
      .expectErrorSatisfies(error -> assertThat(((ApiException) error).code()).isEqualTo("LLM_RATE_LIMITED")).verify();
    assertThat(stillLimited.urls).hasSize(2);

    var longWait = new FakeProvider().status(429, "30", "");
    StepVerifier.create(new CloudLanguageModelAdapter(properties("groq", "low", null), longWait.builder())
        .next(request(true, new UserInput("Hola"))))
      .expectErrorSatisfies(error -> assertThat(((ApiException) error).code()).isEqualTo("LLM_RATE_LIMITED")).verify();
    assertThat(longWait.urls).hasSize(1);
  }

  @Test
  void exhaustedQuotaIsNotRetriedAndOtherFailuresAreNormalized() {
    var quota = new FakeProvider().status(429, null,
        "{\"error\":{\"type\":\"insufficient_quota\",\"code\":\"api_key_spend_limit_exceeded\",\"message\":\"x\"}}");
    StepVerifier.create(new CloudLanguageModelAdapter(properties("openai", "low", null), quota.builder())
        .next(request(true, new UserInput("Hola"))))
      .expectErrorSatisfies(error -> assertThat(((ApiException) error).code()).isEqualTo("LLM_QUOTA_EXCEEDED")).verify();
    assertThat(quota.urls).hasSize(1);

    var invalid = new FakeProvider().status(400, null, "{\"error\":{\"type\":\"invalid_request_error\",\"param\":\"tools\"}}");
    StepVerifier.create(new CloudLanguageModelAdapter(properties("openai", "low", null), invalid.builder())
        .next(request(true, new UserInput("Hola"))))
      .expectErrorSatisfies(error -> assertThat(((ApiException) error).code()).isEqualTo("LLM_REQUEST_FAILED")).verify();
  }

  @Test
  void rejectsAMissingKeyAndAReplayFromAnotherProvider() {
    StepVerifier.create(new CloudLanguageModelAdapter(new LanguageModelProperties("openai", 0, "low", null,
            "", null, null, "", null, null), WebClient.builder()).next(request(true, new UserInput("Hola"))))
      .expectErrorSatisfies(error -> {
        assertThat(((ApiException) error).code()).isEqualTo("LLM_NOT_CONFIGURED");
        assertThat(error.getMessage()).contains("OPENAI_API_KEY");
      }).verify();

    var groq = new FakeProvider();
    StepVerifier.create(new CloudLanguageModelAdapter(properties("groq", "low", null), groq.builder())
        .next(request(true, new UserInput("Hola"), new ModelOutput("openai", List.of()))))
      .expectError(IllegalArgumentException.class).verify();
    assertThat(groq.urls).isEmpty();
  }

  @Test
  void canSwitchProvidersWithoutChangingThePortAndReportsTheMissingKeyOfTheSelectedOne() {
    var openAi = new LanguageModelProperties("openai", 1200, "low", null, "", null, null, "openai-test-key", null, "https://api.openai.com/v1/");
    assertThat(openAi.activeProvider().displayName()).isEqualTo("OpenAI");
    assertThat(openAi.activeProvider().baseUrl()).isEqualTo("https://api.openai.com/v1");
    assertThat(openAi.activeProvider().apiKey()).isEqualTo("openai-test-key");

    StepVerifier.create(new CloudLanguageModelAdapter(new LanguageModelProperties("groq", 1200, "low", null,
            "", null, null, "openai-test-key", null, null), WebClient.builder()).next(request(true, new UserInput("Hola"))))
      .expectErrorSatisfies(error -> {
        assertThat(((ApiException) error).code()).isEqualTo("LLM_NOT_CONFIGURED");
        assertThat(error.getMessage()).contains("GROQ_API_KEY");
      }).verify();
  }

  @Test
  void defaultsFavorOpenAiAndBoundTheOutputTokens() {
    var defaults = new LanguageModelProperties(null, 0, null, null, null, null, null, null, null, null);
    assertThat(defaults.provider()).isEqualTo("openai");
    assertThat(defaults.maxOutputTokens()).isEqualTo(1200);
    assertThat(defaults.groqModel()).isEqualTo("openai/gpt-oss-120b");
    assertThat(defaults.openaiModel()).isEqualTo("gpt-6-luna");
    assertThat(new LanguageModelProperties("groq", 9000, "low", null, null, null, null, null, null, null)
        .maxOutputTokens()).isEqualTo(4096);
    assertThat(CloudLanguageModelAdapter.retryWait("1.5")).hasMillis(1500);
    assertThat(CloudLanguageModelAdapter.retryWait(null)).hasSeconds(2);
  }

  private static ModelRequest request(boolean toolsEnabled, TranscriptItem... transcript) {
    return new ModelRequest("corr-1", "Guía de prueba", List.of(tool()), List.of(transcript), toolsEnabled);
  }

  private static ToolDefinition tool() {
    try {
      return new ToolDefinition("ver_carrito", "Devuelve el carrito actual.", JSON.readTree(
          "{\"type\":\"object\",\"properties\":{},\"required\":[],\"additionalProperties\":false}"));
    } catch (Exception invalid) {
      throw new IllegalStateException(invalid);
    }
  }

  private static LanguageModelProperties properties(String provider, String effort, Double temperature) {
    return new LanguageModelProperties(provider, 1200, effort, temperature, "groq-key", "openai/gpt-oss-120b",
        "https://api.groq.com/openai/v1/", "openai-key", "gpt-6-luna", "https://api.openai.com/v1/");
  }

  /** Proveedor simulado: responde en orden y conserva URL, autorización y cuerpo JSON de cada solicitud. */
  private static final class FakeProvider {
    private final Deque<ClientResponse> responses = new ArrayDeque<>();
    final List<String> urls = new ArrayList<>();
    final List<String> authorizations = new ArrayList<>();
    final List<JsonNode> bodies = new ArrayList<>();

    FakeProvider ok(String json) {
      responses.add(ClientResponse.create(HttpStatus.OK).header(HttpHeaders.CONTENT_TYPE, "application/json").body(json).build());
      return this;
    }

    FakeProvider status(int status, String retryAfter, String json) {
      var response = ClientResponse.create(HttpStatus.valueOf(status)).header(HttpHeaders.CONTENT_TYPE, "application/json");
      if (retryAfter != null) response.header("retry-after", retryAfter);
      responses.add(response.body(json).build());
      return this;
    }

    WebClient.Builder builder() {
      return WebClient.builder().exchangeFunction(request -> {
        urls.add(request.url().toString());
        authorizations.add(request.headers().getFirst(HttpHeaders.AUTHORIZATION));
        var captured = new MockClientHttpRequest(request.method(), request.url());
        return request.body().insert(captured, CONTEXT)
            .then(Mono.defer(captured::getBodyAsString))
            .doOnNext(raw -> bodies.add(read(raw)))
            .then(Mono.fromSupplier(responses::removeFirst));
      });
    }

    private static final BodyInserter.Context CONTEXT = new BodyInserter.Context() {
      @Override public List<HttpMessageWriter<?>> messageWriters() {
        return ExchangeStrategies.withDefaults().messageWriters();
      }
      @Override public Optional<ServerHttpRequest> serverRequest() { return Optional.empty(); }
      @Override public Map<String, Object> hints() { return Map.of(); }
    };

    private static JsonNode read(String raw) {
      try {
        return JSON.readTree(raw);
      } catch (Exception invalid) {
        throw new IllegalStateException(invalid);
      }
    }
  }
}
