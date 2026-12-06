package ec.edu.ups.restaurant.agente;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ec.edu.ups.restaurant.agente.LanguageModelProperties.ActiveProvider;
import ec.edu.ups.restaurant.common.ApiException;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

@Component
public class CloudLanguageModelAdapter implements LanguageModelPort {
  private static final Logger log = LoggerFactory.getLogger(CloudLanguageModelAdapter.class);
  /** Espera máxima antes del único reintento automático ante HTTP 429; un plazo mayor se informa como error. */
  static final Duration MAX_RETRY_WAIT = Duration.ofSeconds(10);
  private static final Duration DEFAULT_RETRY_WAIT = Duration.ofSeconds(2);
  private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(60);
  private final LanguageModelProperties properties;
  private final WebClient client;
  private final ObjectMapper mapper = new ObjectMapper();

  public CloudLanguageModelAdapter(LanguageModelProperties properties, WebClient.Builder builder) {
    this.properties = properties;
    this.client = builder.build();
  }

  @Override
  public Mono<ModelTurn> next(ModelRequest request) {
    ActiveProvider provider = properties.activeProvider();
    if (provider.apiKey().isBlank()) {
      return Mono.error(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "LLM_NOT_CONFIGURED",
          provider.keyVariable() + " no está configurada"));
    }
    ToolCallingCodec codec = ToolCallingCodec.forProvider(provider.id());
    ObjectNode body;
    try {
      body = codec.request(provider.model(), properties, request);
    } catch (IllegalArgumentException invalid) {
      return Mono.error(invalid);
    }
    long started = System.nanoTime();
    return send(provider, codec.path(), body)
        .onErrorResume(RateLimited.class, limited -> limited.wait.compareTo(MAX_RETRY_WAIT) <= 0
            ? Mono.delay(limited.wait).then(send(provider, codec.path(), body))
            : Mono.error(limited))
        .onErrorMap(RateLimited.class, limited -> new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "LLM_RATE_LIMITED",
            provider.displayName() + " limitó temporalmente las solicitudes"))
        .map(codec::parse)
        .doOnNext(turn -> log.info(
            "llm_turn provider={} model={} correlation_id={} duration_ms={} tool_calls={} incomplete={} "
                + "input_tokens={} cached_tokens={} output_tokens={} reasoning_tokens={}",
            provider.id(), provider.model(), request.correlationId(), (System.nanoTime() - started) / 1_000_000,
            turn.calls().size(), turn.incomplete(), turn.usage().input(), turn.usage().cachedInput(),
            turn.usage().output(), turn.usage().reasoning()));
  }

  private Mono<JsonNode> send(ActiveProvider provider, String path, ObjectNode body) {
    return client.post()
        .uri(provider.baseUrl() + path)
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + provider.apiKey())
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(body)
        .exchangeToMono(response -> {
          if (response.statusCode().is2xxSuccessful()) return response.bodyToMono(JsonNode.class);
          int status = response.statusCode().value();
          String retryAfter = response.headers().asHttpHeaders().getFirst("retry-after");
          return response.bodyToMono(String.class).defaultIfEmpty("")
              .flatMap(raw -> Mono.error(failure(provider, status, retryAfter, raw)));
        })
        .timeout(REQUEST_TIMEOUT, Mono.error(() -> new ApiException(HttpStatus.BAD_GATEWAY, "LLM_REQUEST_FAILED",
            provider.displayName() + " no respondió a tiempo")));
  }

  /** Clasifica el error sin registrar el cuerpo: solo estado, tipo, código y parámetro del proveedor. */
  private RuntimeException failure(ActiveProvider provider, int status, String retryAfter, String raw) {
    JsonNode error;
    try {
      error = raw.isBlank() ? mapper.createObjectNode() : mapper.readTree(raw).path("error");
    } catch (Exception invalid) {
      error = mapper.createObjectNode();
    }
    String type = error.path("type").asText("");
    String code = error.path("code").asText("");
    log.warn("llm_error provider={} status={} type={} code={} param={}", provider.id(), status, type, code,
        error.path("param").asText(""));
    if (status == 429 && (type.equals("insufficient_quota") || code.equals("insufficient_quota")
        || code.equals("credit_balance_exhausted") || code.endsWith("_limit_exceeded"))) {
      return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "LLM_QUOTA_EXCEEDED",
          provider.displayName() + " no tiene saldo disponible o alcanzó su límite de gasto");
    }
    if (status == 429) return new RateLimited(retryWait(retryAfter));
    return new ApiException(HttpStatus.BAD_GATEWAY, "LLM_REQUEST_FAILED",
        provider.displayName() + " rechazó la solicitud (HTTP " + status + ")");
  }

  static Duration retryWait(String retryAfter) {
    if (retryAfter == null || retryAfter.isBlank()) return DEFAULT_RETRY_WAIT;
    try {
      double seconds = Double.parseDouble(retryAfter.trim());
      return seconds < 0 ? DEFAULT_RETRY_WAIT : Duration.ofMillis(Math.round(seconds * 1000));
    } catch (NumberFormatException notSeconds) {
      return MAX_RETRY_WAIT.plusSeconds(1);
    }
  }

  private static final class RateLimited extends RuntimeException {
    private final transient Duration wait;

    private RateLimited(Duration wait) {
      super("rate limited", null, false, false);
      this.wait = wait;
    }
  }
}
