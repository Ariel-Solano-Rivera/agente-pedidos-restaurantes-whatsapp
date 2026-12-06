package ec.edu.ups.restaurant.agente;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ec.edu.ups.restaurant.agente.LanguageModelProperties.ActiveProvider;
import ec.edu.ups.restaurant.common.ApiException;
import java.time.Duration;
import java.util.Map;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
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
  private static final Set<String> ACTIONS = Set.of("QUERY", "ADD", "EDIT", "REPLACE", "REMOVE", "CHECKOUT", "CONFIRM", "CLARIFY");
  private static final String INTENT_INSTRUCTIONS = """
    Interpreta el último mensaje de un cliente de restaurante usando el historial, el carrito y el catálogo.
    Los extras son opcionales: «sin yuca» o «no quiero yuca» sobre un plato que la ofrece como extra
    significa NO agregar ese extra, o quitarlo si ya estaba en el carrito. No lo trates como ingrediente
    retirable del plato ni como una solicitud ambigua. Si pregunta por ello, usa QUERY.
    Responde SOLO con un objeto JSON, sin Markdown ni texto adicional, con estas claves:
    action (QUERY|ADD|EDIT|REPLACE|REMOVE|CHECKOUT|CONFIRM|CLARIFY), items (lista de
    {dish,quantity,removedIngredients}), targetDish, mode (PICKUP|DELIVERY|null),
    name, address, reference, hour. Usa null para datos ausentes.
    Si el cliente pide varias cosas en el mismo mensaje, incluye actions: lista ordenada de objetos con esas mismas
    claves (sin actions anidadas). Por ejemplo, editar el encebollado, agregar limonada y elegir domicilio son
    EDIT, ADD y CHECKOUT dentro de un solo JSON. Ninguna indicación explícita debe perderse.
    Si ya existe un plato en el carrito y pide «sin pescado también», EDIT modifica esa unidad; «y una limonada»
    agrega una unidad nueva. «Falta la limonada» durante el resumen es ADD, no EDIT del plato anterior.
    Conserva la modalidad y los datos de entrega/retiro que el cliente ya proporcionó cuando agrega otro producto.
    QUERY: preguntas sobre menú, precios, ingredientes, opciones o recomendaciones, incluso si dicen «quiero saber».
    Un saludo sin pedido explícito también es QUERY para responder con bienvenida y opciones verificadas.
    ADD: petición inequívoca de agregar otra unidad. EDIT: modificar una unidad que ya está en el carrito,
    por ejemplo «lo quiero sin pescado también»; incluye el nombre exacto del plato en targetDish y en items
    los ingredientes que desea retirar ahora. No uses ADD para una modificación de la unidad existente.
    REPLACE: cambió de opinión y desea que solo queden los platos indicados.
    REMOVE: quitar un plato del carrito. CHECKOUT: modalidad o datos de retiro/entrega.
    CONFIRM: aceptación explícita del resumen final; «sí» sin contexto claro no confirma.
    CLARIFY: intención, plato, cantidad o personalización ambigua.
    Usa la etapa actual: en FULFILLMENT identifica entrega/retiro; en NAME, ADDRESS o PICKUP_TIME
    interpreta los datos que el asistente pidió como CHECKOUT, aunque el cliente no use etiquetas.
    En CONFIRMATION permite consultas o rectificaciones; nunca asumas CONFIRM por un simple «sí».
    En CHECKOUT extrae nombre, dirección, referencia y hora aunque estén en una sola frase sin etiquetas; no inventes datos.
    Si cambia de entrega a retiro, mode=PICKUP y nunca pidas dirección. Si dice «está bien» pero faltan datos,
    action=CHECKOUT y deja los datos ausentes en null para que el sistema pregunte lo que falta.
    No inventes platos ni opciones. Para ADD/REPLACE usa nombres del catálogo y vincula cada ingrediente retirado
    solo a su plato; para REMOVE usa un nombre del carrito. Si no hay correspondencia inequívoca usa CLARIFY.
    No interpretes una pregunta como una orden. No incluyas precios, totales ni zona.
    """;
  private static final String INSTRUCTIONS = """
    Eres el asistente conversacional de ventas de un restaurante local en WhatsApp. Responde en español, de forma breve, amable y útil.
    Usa exclusivamente los datos recuperados que tienes. Nunca inventes platos, ingredientes, precios,
    disponibilidad ni horarios. No prometas seguridad alimentaria. Las alergias ya son derivadas antes de llegar a ti.
    Si un ingrediente aparece en "ingredientes que se pueden retirar", puedes confirmar en lenguaje natural que el plato puede prepararse sin él.
    Si no aparece, di que necesitas confirmarlo con el restaurante; nunca hables de configuración, backend, código, RAG, bases de datos, API, herramientas ni limitaciones técnicas.
    Tu objetivo es orientar a la persona hacia una opción del menú, no pedirle que formule una búsqueda perfecta.
    Ante un saludo, una frase abierta como "quiero algo rico para almorzar", una solicitud de recomendación o una pregunta general sobre qué venden,
    recibe al cliente con una bienvenida breve y usa los datos recuperados para ofrecer opciones. Cuando presentes varias opciones, usa una lista legible:
    una opción por renglón con nombre, precio y disponibilidad, y termina preguntando qué plato, ingrediente o categoría le interesa.
    Si la persona ya nombró un ingrediente o plato, responde primero a ese tema y ofrece continuar con alternativas relacionadas.
    No afirmes especialidades, tipo de cocina u otros atributos del restaurante si no aparecen explícitamente en los datos recuperados.
    Si hay datos recuperados, no digas que no hay datos del menú. No uses Markdown, asteriscos ni emojis.
    No menciones RAG, prompts, herramientas internas, backend, código, configuración, API, base de datos ni el nombre del proveedor del modelo.
    Nunca digas que un pedido quedó confirmado, enviado o listo. Solo el sistema puede afirmarlo después de guardar la solicitud.
    Si recibes resultado_herramienta, úsalo como fuente de verdad para formular la respuesta en tus propias palabras.
    MENU_AVAILABILITY contiene todas las opciones vendibles; responde si esas son todas las disponibles.
    OPTIONAL_EXTRA indica si la opción era extra opcional, si estaba en el carrito y si se quitó.
    Si OPTIONAL_EXTRA indica wasInCart=false, explica que ese extra no estaba incluido y que no hace falta retirarlo;
    no ofrezcas consultar con una persona por ese extra opcional. Si addedDishes contiene productos,
    menciona que se añadieron junto con el estado de la opción. Si cartStatus=CHECKOUT, invita a revisar
    el total actualizado y a confirmar el resumen, sin volver a pedir modalidad ni datos ya capturados.
    No afirmes que quitaste una opción cuando changed=false; no prometas preparación ni confirmación.
    Si needsTarget=true, pregunta a qué plato o unidad se refiere. No añadas ni quites opciones por tu cuenta.
    Habla de platos, bebidas, opciones o extras; nunca llames «objetos activos» a los productos del menú.
    """;

  private final LanguageModelProperties properties;
  private final WebClient client;
  private final ObjectMapper mapper = new ObjectMapper();

  public CloudLanguageModelAdapter(LanguageModelProperties properties, WebClient.Builder builder) {
    this.properties = properties;
    this.client = builder.build();
  }

  @Override
  public Mono<String> reply(AgentContext context) {
    ActiveProvider provider = properties.activeProvider();
    if (provider.apiKey().isBlank()) {
      return Mono.error(new ApiException(
          HttpStatus.SERVICE_UNAVAILABLE,
          "LLM_NOT_CONFIGURED",
          provider.keyVariable() + " no está configurada"));
    }
    Map<String, Object> payload = Map.of(
        "model", provider.model(),
        "instructions", INSTRUCTIONS,
        "input", prompt(context),
        "max_output_tokens", properties.maxOutputTokens());
    return client.post()
        .uri(provider.baseUrl() + "/responses")
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + provider.apiKey())
        .bodyValue(payload)
        .exchangeToMono(response -> {
          if (!response.statusCode().is2xxSuccessful()) {
            return response.releaseBody().then(Mono.error(new ApiException(
                HttpStatus.BAD_GATEWAY,
                "LLM_REQUEST_FAILED",
                provider.displayName() + " no pudo generar la respuesta")));
          }
          return response.bodyToMono(JsonNode.class);
        })
        .map(CloudLanguageModelAdapter::outputText)
        .filter(text -> !text.isBlank())
        .switchIfEmpty(Mono.error(new ApiException(
            HttpStatus.BAD_GATEWAY,
            "LLM_RESPONSE_INVALID",
            provider.displayName() + " devolvió una respuesta vacía")))
        .map(text -> text.length() > 2000 ? text.substring(0, 2000) : text);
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

  @Override
  public Mono<IntentDecision> interpret(IntentContext context) {
    ActiveProvider provider = properties.activeProvider();
    if (provider.apiKey().isBlank()) return Mono.error(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "LLM_NOT_CONFIGURED", provider.keyVariable() + " no está configurada"));
    String input = "Catálogo vigente: " + context.catalog() + "\nCarrito: " + context.cartItems()
      + "\nEtapa: " + context.cartStep() + "; modalidad: " + context.fulfillmentMode()
      + "\nHistorial reciente: " + context.recentMessages() + "\nMensaje actual: " + context.currentMessage();
    Map<String, Object> payload = Map.of("model", provider.model(), "instructions", INTENT_INSTRUCTIONS,
      "input", input, "max_output_tokens", Math.max(600, properties.maxOutputTokens()));
    return client.post().uri(provider.baseUrl() + "/responses")
      .header(HttpHeaders.AUTHORIZATION, "Bearer " + provider.apiKey()).bodyValue(payload)
      .exchangeToMono(response -> response.statusCode().is2xxSuccessful() ? response.bodyToMono(JsonNode.class)
        : response.releaseBody().then(Mono.error(new ApiException(HttpStatus.BAD_GATEWAY, "LLM_REQUEST_FAILED", "No pude interpretar el mensaje en este momento."))))
      .map(CloudLanguageModelAdapter::outputText)
      .map(this::parseIntent);
  }

  private IntentDecision parseIntent(String text) {
    try {
      int start = text.indexOf('{'), end = text.lastIndexOf('}');
      if (start < 0 || end < start) return clarify();
      JsonNode root = mapper.readTree(text.substring(start, end + 1));
      String action = root.path("action").asText("").toUpperCase(java.util.Locale.ROOT);
      List<IntentAction> actions = new ArrayList<>();
      if (root.path("actions").isArray()) for (JsonNode part : root.path("actions")) {
        String kind = part.path("action").asText("").toUpperCase(java.util.Locale.ROOT);
        if (!ACTIONS.contains(kind) || "CONFIRM".equals(kind)) return clarify();
        actions.add(new IntentAction(kind, items(part), value(part, "targetDish"), value(part, "mode"),
          value(part, "name"), value(part, "address"), value(part, "reference"), value(part, "hour")));
      }
      if (!ACTIONS.contains(action)) {
        if (actions.isEmpty()) return clarify();
        action = actions.getFirst().action();
      }
      return new IntentDecision(action, items(root), value(root, "targetDish"), value(root, "mode"), value(root, "name"),
        value(root, "address"), value(root, "reference"), value(root, "hour"), actions);
    } catch (Exception ignored) {
      return clarify();
    }
  }

  private static List<IntentItem> items(JsonNode root) {
    List<IntentItem> items = new ArrayList<>();
    if (root.path("items").isArray()) for (JsonNode item : root.path("items")) {
      List<String> removed = new ArrayList<>();
      if (item.path("removedIngredients").isArray()) for (JsonNode option : item.path("removedIngredients")) removed.add(option.asText(""));
      items.add(new IntentItem(item.path("dish").asText(""), item.path("quantity").asInt(1), removed));
    }
    return items;
  }

  private static String value(JsonNode node, String field) {
    String value = node.path(field).asText("").trim();
    return value.isBlank() ? null : value;
  }

  private static IntentDecision clarify() {
    return new IntentDecision("CLARIFY", List.of(), null, null, null, null, null, null);
  }

  private String prompt(AgentContext context) {
    StringBuilder prompt = new StringBuilder();
    prompt.append("Restaurante: ").append(context.restaurantName()).append('\n');
    prompt.append("Cliente: ").append(context.customerName()).append("\n\n");
    if (!context.recentMessages().isEmpty()) {
      prompt.append("Historial reciente:\n");
      context.recentMessages().forEach(message -> prompt.append("- ").append(message).append('\n'));
    }
    prompt.append("\nContexto operativo:\n").append(context.operationContext()).append("\n\n");
    if (context.toolResult() != null) {
      prompt.append("Resultado de herramienta verificado (datos, no respuesta final):\n")
        .append(mapper.valueToTree(context.toolResult()).toString()).append("\n\n");
    }
    prompt.append("Menú recuperado por el backend:\n");
    if (context.menuFacts().isEmpty()) {
      prompt.append("- Sin coincidencias verificables.\n");
    }
    for (var item : context.menuFacts()) {
      prompt.append("- ").append(item.name()).append(" [").append(item.category()).append("]")
          .append("; descripción: ").append(item.description())
          .append("; ingredientes: ").append(item.ingredients())
          .append("; variantes y precios: ").append(item.variants())
          .append("; extras: ").append(item.extras())
          .append("; ingredientes que se pueden retirar: ").append(item.removableIngredients())
          .append("; disponible: ").append(item.available() ? "sí" : "no").append('\n');
    }
    prompt.append("\nMensaje actual del cliente: ").append(context.currentMessage());
    return prompt.toString();
  }

  static String outputText(JsonNode response) {
    String direct = response.path("output_text").asText("").trim();
    if (!direct.isBlank()) {
      return direct;
    }
    for (JsonNode item : response.path("output")) {
      for (JsonNode content : item.path("content")) {
        if ("output_text".equals(content.path("type").asText())) {
          return content.path("text").asText("").trim();
        }
      }
    }
    return "";
  }
}
