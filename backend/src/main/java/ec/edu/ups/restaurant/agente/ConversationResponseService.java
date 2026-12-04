package ec.edu.ups.restaurant.agente;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Mono;

/** Reglas comunes antes de generar una respuesta, independientes del canal que entregue el mensaje. */
@Service
public class ConversationResponseService {
  private static final Set<String> ALLERGY_MARKERS = Set.of("alerg", "intoleran", "celiac", "gluten", "lactosa", "anafil", "mani");
  private static final String ALLERGY_RESPONSE = "Gracias por avisarnos. Para tu seguridad, una persona del restaurante revisará tu consulta antes de continuar.";

  private final DatabaseClient db;
  private final TransactionalOperator tx;
  private final ConversationAgentService agent;

  public ConversationResponseService(DatabaseClient db, TransactionalOperator tx, ConversationAgentService agent) {
    this.db = db;
    this.tx = tx;
    this.agent = agent;
  }

  public Mono<Outcome> respond(UUID restaurantId, UUID conversationId, UUID inboundMessageId, String customerName, String text) {
    if (requiresHuman(text)) {
      return handoff(restaurantId, conversationId, "Mención de alergia", "El cliente mencionó una alergia o intolerancia; no se ofrece garantía alimentaria.")
        .thenReturn(new Outcome(ALLERGY_RESPONSE, "HANDOFF"));
    }
    return agent.reply(restaurantId, conversationId, inboundMessageId, customerName, text)
      .map(response -> new Outcome(response, "RESPONDED"));
  }

  /** Permite que los adaptadores apliquen primero reglas de seguridad antes de interpretar un pedido. */
  public boolean requiresHuman(String text) { return mentionsAllergy(text); }

  public Mono<Void> handoff(UUID restaurantId, UUID conversationId, String reason, String context) {
    return tx.transactional(
      db.sql("UPDATE conversation SET control_mode='HUMAN' WHERE id=:c AND restaurante_id=:r")
        .bind("c", conversationId).bind("r", restaurantId).fetch().rowsUpdated()
        .then(db.sql("SELECT id FROM human_handoff WHERE restaurante_id=:r AND conversation_id=:c AND status IN ('OPEN','IN_PROGRESS') ORDER BY created_at DESC LIMIT 1")
          .bind("r", restaurantId).bind("c", conversationId).map((row, metadata) -> row.get("id", UUID.class)).one()
          .switchIfEmpty(db.sql("INSERT INTO human_handoff(id,restaurante_id,conversation_id,reason,context_summary,status) VALUES(:id,:r,:c,:reason,:context,'OPEN') RETURNING id")
            .bind("id", UUID.randomUUID()).bind("r", restaurantId).bind("c", conversationId).bind("reason", reason).bind("context", context)
            .map((row, metadata) -> row.get("id", UUID.class)).one()))
        .then());
  }

  private static boolean mentionsAllergy(String text) {
    String normalized = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    return ALLERGY_MARKERS.stream().anyMatch(normalized::contains);
  }

  public record Outcome(String body, String status) {}
}
