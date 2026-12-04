package ec.edu.ups.restaurant.agente;

import ec.edu.ups.restaurant.agente.LanguageModelPort.AgentContext;
import ec.edu.ups.restaurant.agente.LanguageModelPort.MenuFact;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ToolResult;
import ec.edu.ups.restaurant.menurag.MenuRagService;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/** Orquesta contexto, recuperación y generación; no expone al modelo ninguna operación mutante. */
@Service
public class ConversationAgentService {
  private final DatabaseClient db;
  private final MenuRagService menu;
  private final LanguageModelPort languageModel;

  public ConversationAgentService(DatabaseClient db, MenuRagService menu, LanguageModelPort languageModel) {
    this.db = db;
    this.menu = menu;
    this.languageModel = languageModel;
  }

  public Mono<String> reply(UUID restaurantId, UUID conversationId, UUID inboundMessageId, String customerName, String currentMessage) {
    return Mono.zip(restaurantName(restaurantId), history(restaurantId, conversationId, inboundMessageId), operation(restaurantId))
      .flatMap(values -> menu.search(restaurantId, currentMessage, values.getT2())
        .flatMap(menuFacts -> {
          String verifiedAnswer = answerRemovableQuestion(currentMessage, menuFacts);
          return verifiedAnswer == null ? languageModel.reply(new AgentContext(values.getT1(), customerName, currentMessage, values.getT2(), menuFacts, values.getT3()))
            : Mono.just(verifiedAnswer);
        }));
  }

  /** La herramienta entrega datos verificables; el modelo elige la formulación, sin poder mutar el dominio. */
  public Mono<String> replyWithToolResult(UUID restaurantId, UUID conversationId, UUID inboundMessageId,
                                          String customerName, String currentMessage, ToolResult result) {
    return Mono.zip(restaurantName(restaurantId), history(restaurantId, conversationId, inboundMessageId), operation(restaurantId))
      .flatMap(values -> menu.search(restaurantId, currentMessage, values.getT2())
        .flatMap(facts -> languageModel.reply(new AgentContext(values.getT1(), customerName, currentMessage,
          values.getT2(), facts, values.getT3(), result))));
  }

  private static String answerRemovableQuestion(String message, List<MenuFact> facts) {
    if (facts.size() != 1) return null;
    if (!MenuQuestionIntent.asksAboutRemovableIngredients(message)) return null;
    MenuFact dish = facts.getFirst();
    if (dish.removableIngredients() == null || dish.removableIngredients().isBlank()) {
      return "No tengo ingredientes que podamos retirar del " + dish.name() + " confirmados. Si deseas un cambio, lo consultaré con una persona del restaurante.";
    }
    return "En el " + dish.name() + " puedes retirar: " + dish.removableIngredients() + ". ¿Quieres pedirlo con algún cambio?";
  }

  private Mono<String> restaurantName(UUID restaurantId) {
    return db.sql("SELECT name FROM restaurant WHERE id=:r").bind("r", restaurantId).map((row, metadata) -> row.get("name", String.class)).one();
  }

  private Mono<List<String>> history(UUID restaurantId, UUID conversationId, UUID excludedMessageId) {
    return db.sql("SELECT author_type,body FROM conversation_message WHERE restaurante_id=:r AND conversation_id=:c AND id<>:m "
        + "ORDER BY created_at DESC,id DESC LIMIT 12")
      .bind("r", restaurantId).bind("c", conversationId).bind("m", excludedMessageId)
      .map((row, metadata) -> row.get("author_type", String.class) + ": " + row.get("body", String.class)).all().collectList()
      .map(messages -> { Collections.reverse(messages); return messages; });
  }

  private Mono<String> operation(UUID restaurantId) {
    String sql = "SELECT o.reception_paused,COALESCE(o.pause_reason,'') pause_reason,"
      + "COALESCE(string_agg(h.day_of_week || ': ' || CASE WHEN h.closed THEN 'cerrado' ELSE h.opens_at::text || '-' || h.closes_at::text END, '; ' ORDER BY h.day_of_week),'Sin horarios configurados') schedules "
      + "FROM operation_settings o LEFT JOIN opening_hours h ON h.restaurante_id=o.restaurante_id WHERE o.restaurante_id=:r GROUP BY o.reception_paused,o.pause_reason";
    return db.sql(sql).bind("r", restaurantId).map((row, metadata) -> {
      boolean paused = Boolean.TRUE.equals(row.get("reception_paused", Boolean.class));
      String reason = row.get("pause_reason", String.class);
      return "Recepción " + (paused ? "pausada" + (reason == null || reason.isBlank() ? "" : " (" + reason + ")") : "activa")
        + ". Horarios (0=domingo): " + row.get("schedules", String.class) + ".";
    }).one().defaultIfEmpty("Estado operativo no disponible.");
  }
}
