package ec.edu.ups.restaurant.agente;

import com.fasterxml.jackson.databind.ObjectMapper;
import ec.edu.ups.restaurant.agente.AgentToolExecutor.ToolContext;
import ec.edu.ups.restaurant.agente.AgentToolExecutor.ToolExecution;
import ec.edu.ups.restaurant.agente.ConversationCartService.Cart;
import ec.edu.ups.restaurant.agente.ConversationCartService.CatalogDish;
import ec.edu.ups.restaurant.agente.ConversationCartService.CatalogVariant;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ModelRequest;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ModelTurn;
import ec.edu.ups.restaurant.agente.LanguageModelPort.TokenUsage;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ToolCall;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ToolOutput;
import ec.edu.ups.restaurant.agente.LanguageModelPort.TranscriptItem;
import ec.edu.ups.restaurant.agente.LanguageModelPort.UserInput;
import ec.edu.ups.restaurant.common.ApiException;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Ciclo con funciones compartido por WhatsApp y Pruebas RAG. El backend arma el contexto verificado, el modelo pide
 * funciones, el backend las valida y ejecuta una tras otra y devuelve solo JSON, hasta que el modelo redacta la
 * respuesta final. Las alergias se derivan antes de llamar al modelo.
 */
@Service
public class ConversationAgentLoop {
  private static final Logger log = LoggerFactory.getLogger(ConversationAgentLoop.class);
  static final String NOT_CONFIRMED_NOTICE = "Tu pedido todavía no está confirmado. Revisa el resumen y responde «confirmo» cuando estés listo.";
  private static final String CORRECTION = "Corrección interna: el pedido no está confirmado ni enviado. Reescribe tu última "
      + "respuesta sin afirmar que lo está y sin mencionar esta corrección.";
  private static final DateTimeFormatter LOCAL_TIME = DateTimeFormatter.ofPattern("EEEE d 'de' MMMM 'de' yyyy, HH:mm", Locale.forLanguageTag("es-EC"));

  public record ToolTrace(int seq, String name, String code, boolean ok, long durationMs) {}
  public record AgentTrace(UUID correlationId, String provider, String model, int rounds, List<ToolTrace> calls, TokenUsage usage) {}
  /** {@code trace} es null cuando no intervino el modelo, por ejemplo en una derivación por alergia. */
  public record Reply(String body, String status, AgentTrace trace) {}

  private final LanguageModelPort model;
  private final AgentToolExecutor tools;
  private final ConversationCartService carts;
  private final ConversationResponseService responses;
  private final AgentProperties limits;
  private final LanguageModelProperties llm;
  private final DatabaseClient db;
  private final ObjectMapper mapper = new ObjectMapper();
  private final ConversationLocks locks = new ConversationLocks();
  private final String guide;

  public ConversationAgentLoop(LanguageModelPort model, AgentToolExecutor tools, ConversationCartService carts,
      ConversationResponseService responses, AgentProperties limits,
      LanguageModelProperties llm, DatabaseClient db) {
    this.model = model;
    this.tools = tools;
    this.carts = carts;
    this.responses = responses;
    this.limits = limits;
    this.llm = llm;
    this.db = db;
    this.guide = loadGuide();
  }

  static String loadGuide() {
    try (InputStream input = new ClassPathResource("agente/guia-agente.md").getInputStream()) {
      return new String(input.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException missing) {
      throw new IllegalStateException("No se encontró la guía del agente", missing);
    }
  }

  /**
   * Ejecuta un turno completo del canal (guardar el mensaje, responder y guardar la respuesta) en orden respecto de
   * otros mensajes de la misma conversación, para que dos mensajes seguidos no intercalen cambios en el carrito.
   */
  public <T> Mono<T> exclusive(UUID conversationId, java.util.function.Supplier<Mono<T>> turn) {
    return locks.run(conversationId, turn);
  }

  public Mono<Reply> respond(UUID restaurantId, UUID conversationId, UUID messageId, String customerName, String text) {
    if (responses.requiresHuman(text)) {
      return responses.allergyHandoff(restaurantId, conversationId).map(outcome -> new Reply(outcome.body(), outcome.status(), null));
    }
    String message = text.length() > 2000 ? text.substring(0, 2000) : text;
    return Mono.zip(correlation(restaurantId, messageId), context(restaurantId, conversationId, messageId, message), nextSeq(restaurantId, messageId))
        .flatMap(values -> {
          Turn turn = new Turn(new ToolContext(restaurantId, conversationId, messageId, values.getT1(), message), values.getT3());
          turn.transcript.add(new UserInput(values.getT2()));
          return round(turn).doOnNext(reply -> log.info(
              "agent_message correlation_id={} status={} rounds={} tool_calls={} input_tokens={} cached_tokens={} output_tokens={} reasoning_tokens={}",
              turn.context.correlationId(), reply.status(), turn.rounds, turn.calls.size(), turn.usage.input(), turn.usage.cachedInput(),
              turn.usage.output(), turn.usage.reasoning()));
        });
  }

  /**
   * Enlaza la traza con la respuesta guardada, registra los tokens del mensaje y, si la respuesta mostró el total de un
   * carrito listo para confirmar, fija ese resumen como mostrado.
   */
  public Mono<Void> recordReply(UUID restaurantId, UUID conversationId, UUID messageId, UUID replyMessageId, Reply reply) {
    if (reply.trace() == null) return Mono.empty();
    AgentTrace trace = reply.trace();
    return db.sql("UPDATE agent_tool_call SET reply_message_id=:reply WHERE restaurante_id=:r AND message_id=:m AND reply_message_id IS NULL")
        .bind("reply", replyMessageId).bind("r", restaurantId).bind("m", messageId).fetch().rowsUpdated()
        .then(db.sql("INSERT INTO agent_turn(id,restaurante_id,conversation_id,message_id,reply_message_id,provider,model,rounds,input_tokens,cached_tokens,output_tokens,reasoning_tokens,outcome,correlation_id) "
                + "VALUES(:id,:r,:c,:m,:reply,:provider,:model,:rounds,:input,:cached,:output,:reasoning,:outcome,:corr)")
            .bind("id", UUID.randomUUID()).bind("r", restaurantId).bind("c", conversationId).bind("m", messageId).bind("reply", replyMessageId)
            .bind("provider", trace.provider()).bind("model", trace.model()).bind("rounds", trace.rounds())
            .bind("input", (int) trace.usage().input()).bind("cached", (int) trace.usage().cachedInput())
            .bind("output", (int) trace.usage().output()).bind("reasoning", (int) trace.usage().reasoning())
            .bind("outcome", reply.status()).bind("corr", trace.correlationId()).fetch().rowsUpdated())
        .then(carts.cart(restaurantId, conversationId))
        .flatMap(cart -> "CHECKOUT".equals(cart.status()) && ConversationCartService.missing(cart).isEmpty() && showsTotal(reply.body(), cart.total())
            ? carts.markSummaryShown(restaurantId, conversationId, ConversationCartService.fingerprint(cart), replyMessageId)
            : Mono.empty());
  }

  // ---- Ciclo ----

  private final class Turn {
    final ToolContext context;
    final List<TranscriptItem> transcript = new ArrayList<>();
    final List<ToolTrace> calls = new ArrayList<>();
    TokenUsage usage = TokenUsage.ZERO;
    int rounds;
    int nextSeq;
    boolean handoff;
    boolean forceFinal;
    boolean corrected;

    Turn(ToolContext context, int lastSeq) {
      this.context = context;
      this.nextSeq = lastSeq + 1;
    }
  }

  private Mono<Reply> round(Turn turn) {
    boolean finalRound = turn.forceFinal || turn.handoff || turn.rounds >= limits.maxRounds() || turn.calls.size() >= limits.maxToolCalls();
    turn.rounds++;
    ModelRequest request = new ModelRequest(turn.context.correlationId().toString(), guide, AgentTools.DEFINITIONS, turn.transcript, !finalRound);
    return model.next(request).flatMap(result -> {
      turn.usage = turn.usage.plus(result.usage());
      if (finalRound || result.calls().isEmpty()) {
        if (!result.text().isBlank()) return finish(turn, result);
        if (finalRound) {
          return Mono.error(new ApiException(HttpStatus.BAD_GATEWAY, "LLM_LOOP_EXHAUSTED", "No pude completar la respuesta en este momento."));
        }
        turn.forceFinal = true;
        return round(turn);
      }
      turn.transcript.add(result.replay());
      return Flux.fromIterable(result.calls()).concatMap(call -> execute(turn, call)).then(Mono.defer(() -> round(turn)));
    });
  }

  private Mono<Void> execute(Turn turn, ToolCall call) {
    if (turn.handoff) return answer(turn, call, AgentToolResult.failure("AGENTE_SUSPENDIDO", java.util.Map.of(), List.of()), 0, null);
    if (turn.calls.size() >= limits.maxToolCalls()) {
      return answer(turn, call, AgentToolResult.failure("LIMITE_DE_FUNCIONES", java.util.Map.of(), List.of()), 0, null);
    }
    String hash = sha256(call.name() + "\n" + (call.arguments() == null ? "" : call.arguments().trim()));
    long started = System.nanoTime();
    Mono<ToolExecution> execution = AgentTools.MUTATING.contains(call.name())
        ? alreadyApplied(turn.context, call.name(), hash).flatMap(applied -> applied ? replayApplied(turn.context) : tools.execute(turn.context, call.name(), call.arguments()))
        : tools.execute(turn.context, call.name(), call.arguments());
    return execution.flatMap(result -> {
      if (result.handoff()) turn.handoff = true;
      long elapsed = (System.nanoTime() - started) / 1_000_000;
      return answer(turn, call, result.result(), elapsed, hash);
    });
  }

  /** Devuelve el resultado al modelo, lo agrega a la traza y lo registra sin argumentos ni datos personales. */
  private Mono<Void> answer(Turn turn, ToolCall call, AgentToolResult result, long elapsed, String hash) {
    int seq = turn.nextSeq++;
    turn.calls.add(new ToolTrace(seq, call.name(), result.codigo(), result.ok(), elapsed));
    log.info("agent_tool correlation_id={} seq={} name={} code={} ok={} duration_ms={}",
        turn.context.correlationId(), seq, call.name(), result.codigo(), result.ok(), elapsed);
    String output;
    try {
      output = mapper.writeValueAsString(result);
    } catch (Exception impossible) {
      return Mono.error(impossible);
    }
    turn.transcript.add(new ToolOutput(call.callId(), call.name(), output));
    String name = call.name() == null || call.name().isBlank() ? "desconocida" : call.name();
    return db.sql("INSERT INTO agent_tool_call(id,restaurante_id,conversation_id,message_id,seq,tool_name,args_hash,result_code,ok,duration_ms,correlation_id) "
            + "VALUES(:id,:r,:c,:m,:seq,:name,:hash,:code,:ok,:ms,:corr) ON CONFLICT (restaurante_id,message_id,seq) DO NOTHING")
        .bind("id", UUID.randomUUID()).bind("r", turn.context.restaurantId()).bind("c", turn.context.conversationId())
        .bind("m", turn.context.messageId()).bind("seq", seq).bind("name", name.length() > 40 ? name.substring(0, 40) : name)
        .bind("hash", hash == null ? sha256(name) : hash).bind("code", result.codigo()).bind("ok", result.ok())
        .bind("ms", (int) Math.min(elapsed, Integer.MAX_VALUE)).bind("corr", turn.context.correlationId())
        .fetch().rowsUpdated().then();
  }

  private Mono<Reply> finish(Turn turn, ModelTurn result) {
    String text = result.text().length() > 2000 ? result.text().substring(0, 2000) : result.text();
    return carts.cart(turn.context.restaurantId(), turn.context.conversationId()).flatMap(cart -> {
      if (!"SUBMITTED".equals(cart.status()) && claimsConfirmed(text)) {
        if (!turn.corrected) {
          turn.corrected = true;
          turn.forceFinal = true;
          turn.transcript.add(result.replay());
          turn.transcript.add(new UserInput(CORRECTION));
          return round(turn);
        }
        return Mono.just(reply(turn, NOT_CONFIRMED_NOTICE));
      }
      return Mono.just(reply(turn, text));
    });
  }

  private Reply reply(Turn turn, String body) {
    var provider = llm.activeProvider();
    return new Reply(body, turn.handoff ? "HANDOFF" : "RESPONDED", new AgentTrace(turn.context.correlationId(), provider.id(), provider.model(),
        turn.rounds, List.copyOf(turn.calls), turn.usage));
  }

  private Mono<Boolean> alreadyApplied(ToolContext context, String name, String hash) {
    return db.sql("SELECT count(*) n FROM agent_tool_call WHERE restaurante_id=:r AND message_id=:m AND tool_name=:name AND args_hash=:hash AND ok=true")
        .bind("r", context.restaurantId()).bind("m", context.messageId()).bind("name", name).bind("hash", hash)
        .map((row, meta) -> row.get("n", Long.class)).one().map(count -> count > 0);
  }

  private Mono<ToolExecution> replayApplied(ToolContext context) {
    return tools.execute(context, "ver_carrito", "{}").map(view -> new ToolExecution(
        AgentToolResult.success("YA_APLICADO", view.result().datos()), view.summaryFingerprint(), false));
  }

  // ---- Contexto verificado ----

  private Mono<String> context(java.util.UUID restaurantId, UUID conversationId, UUID messageId, String message) {
    Mono<String> name = db.sql("SELECT name FROM restaurant WHERE id=:r").bind("r", restaurantId).map((row, meta) -> row.get("name", String.class)).one();
    return Mono.zip(name, carts.operationalState(restaurantId), carts.catalog(restaurantId), carts.cart(restaurantId, conversationId),
            carts.restaurantZone(restaurantId), history(restaurantId, conversationId, messageId))
        .flatMap(values -> carts.summaryShown(restaurantId, conversationId, values.getT4()).map(shown -> {
          var state = values.getT2();
          Cart cart = values.getT4();
          StringBuilder text = new StringBuilder();
          text.append("Contexto verificado por el restaurante (no lo copies tal cual).\n");
          text.append("Restaurante: ").append(values.getT1()).append(".\n");
          text.append("Menú vigente:\n").append(menu(values.getT3())).append('\n');
          text.append("Fecha y hora local: ").append(state.now().format(LOCAL_TIME)).append(".\n");
          text.append("Recepción de pedidos: ").append(state.receptionPaused() ? "pausada" + (state.pauseReason() == null || state.pauseReason().isBlank() ? "" : " (" + state.pauseReason() + ")") : "activa").append(". ");
          text.append("Entrega a domicilio: ").append(state.deliveryAvailable() ? "disponible, tarifa fija $" + money(state.deliveryFee()) : "no disponible").append(". ");
          text.append("Horarios: ").append(state.openingHours().isEmpty() ? "sin horarios configurados" : String.join("; ", state.openingHours())).append(".\n");
          text.append("Carrito: ").append(cart.items().isEmpty() && cart.fulfillmentMode() == null ? "vacío" : json(AgentToolExecutor.view(cart, values.getT5()))).append('\n');
          text.append("Resumen vigente ya mostrado al cliente: ").append(shown ? "sí" : "no").append(".\n");
          if (!values.getT6().isEmpty()) text.append("Conversación reciente:\n").append(String.join("\n", values.getT6())).append('\n');
          text.append("Mensaje actual del cliente: ").append(message);
          return text.toString();
        }));
  }

  private static String menu(List<CatalogDish> catalog) {
    if (catalog.isEmpty()) return "- Sin platos configurados.";
    return catalog.stream().limit(60).map(dish -> {
      boolean available = dish.variants().stream().anyMatch(CatalogVariant::available);
      StringBuilder line = new StringBuilder("- ").append(dish.name()).append(": ");
      line.append(dish.variants().stream().map(variant -> variant.name() + " $" + money(variant.price()) + (variant.available() ? "" : " (agotado)"))
          .collect(Collectors.joining(", ")));
      if (!available) line.append(" [no disponible]");
      if (!dish.extras().isEmpty()) line.append(" | extras opcionales: ").append(dish.extras().stream()
          .map(extra -> extra.name() + " +$" + money(extra.surcharge())).collect(Collectors.joining(", ")));
      if (!dish.removableIngredients().isEmpty()) line.append(" | se puede quitar: ").append(dish.removableIngredients().stream()
          .map(ConversationCartService.CatalogOption::name).collect(Collectors.joining(", ")));
      if (!dish.instructions().isEmpty()) line.append(" | indicaciones: ").append(dish.instructions().stream()
          .map(ConversationCartService.CatalogOption::name).collect(Collectors.joining(", ")));
      return line.toString();
    }).collect(Collectors.joining("\n"));
  }

  private Mono<List<String>> history(UUID restaurantId, UUID conversationId, UUID messageId) {
    // Excluye mensajes del cliente posteriores al actual: pertenecen a turnos que todavía esperan su respuesta.
    return db.sql("SELECT author_type,body FROM conversation_message WHERE restaurante_id=:r AND conversation_id=:c AND id<>:m "
            + "AND NOT (author_type='CUSTOMER' AND created_at > COALESCE((SELECT created_at FROM conversation_message WHERE id=:m AND restaurante_id=:r), now())) "
            + "ORDER BY created_at DESC,id DESC LIMIT 12")
        .bind("r", restaurantId).bind("c", conversationId).bind("m", messageId)
        .map((row, meta) -> {
          String author = switch (row.get("author_type", String.class)) {
            case "CUSTOMER" -> "Cliente";
            case "STAFF" -> "Personal";
            default -> "Asistente";
          };
          String body = row.get("body", String.class);
          return author + ": " + (body.length() > 600 ? body.substring(0, 600) + "…" : body);
        }).all().collectList().map(lines -> {
          List<String> ordered = new ArrayList<>(lines);
          Collections.reverse(ordered);
          return ordered;
        });
  }

  private Mono<UUID> correlation(UUID restaurantId, UUID messageId) {
    return db.sql("SELECT correlation_id FROM conversation_message WHERE id=:m AND restaurante_id=:r").bind("m", messageId).bind("r", restaurantId)
        .map((row, meta) -> row.get("correlation_id", UUID.class)).one().defaultIfEmpty(UUID.randomUUID());
  }

  private Mono<Integer> nextSeq(UUID restaurantId, UUID messageId) {
    return db.sql("SELECT COALESCE(max(seq),0) n FROM agent_tool_call WHERE restaurante_id=:r AND message_id=:m").bind("r", restaurantId).bind("m", messageId)
        .map((row, meta) -> row.get("n", Integer.class)).one().defaultIfEmpty(0);
  }

  // ---- Controles deterministas ----

  /** Detecta una afirmación de pedido confirmado o enviado; ignora frases negadas o que invitan a confirmar. */
  static boolean claimsConfirmed(String text) {
    String plain = AgentToolExecutor.normalize(text)
        .replaceAll("\\b(aun|todavia)? ?no (esta|queda|ha sido|fue|se ha|ha quedado) ?(\\w+ ){0,2}(confirmad[oa]|enviad[oa]|registrad[oa]|cread[oa])\\b", " ")
        .replaceAll("\\b(list[oa]|pendiente|antes|para|por) (de |para )?confirmar\\b", " ");
    return plain.matches(".*\\b(pedido|solicitud|orden)\\b.{0,40}\\b(confirmad[oa]|enviad[oa]|registrad[oa]|cread[oa])\\b.*")
        || plain.matches(".*\\b(queda|quedo|esta) confirmad[oa]\\b.*")
        || plain.matches(".*\\b(confirme|envie|registre|confirmamos|enviamos|registramos|hemos confirmado|hemos enviado|hemos registrado) (tu|su) (pedido|solicitud|orden)\\b.*");
  }

  static boolean showsTotal(String text, BigDecimal total) {
    String amount = money(total);
    return text.contains(amount) || text.contains(amount.replace('.', ','));
  }

  private String json(Object value) {
    try {
      return mapper.writeValueAsString(value);
    } catch (Exception impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  private static String money(BigDecimal amount) {
    return (amount == null ? BigDecimal.ZERO : amount).setScale(2, RoundingMode.HALF_UP).toPlainString();
  }

  private static String sha256(String value) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (Exception impossible) {
      throw new IllegalStateException(impossible);
    }
  }
}
