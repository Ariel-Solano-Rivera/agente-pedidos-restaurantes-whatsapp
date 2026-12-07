package ec.edu.ups.restaurant.agente;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.UUID;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Mono;

/** Reglas comunes antes de generar una respuesta, independientes del canal que entregue el mensaje. */
@Service
public class ConversationResponseService {
  /**
   * Palabras completas sobre alergias o reacciones al comer, sobre texto sin acentos ni signos. Se comparan por palabra
   * para no derivar por fragmentos como «mani» dentro de «humanidad».
   */
  private static final Pattern ALLERGY = Pattern.compile("\\b(alerg\\w*|intoleran\\w*|celiac\\w*|anafila\\w*|gluten|lactosa|mani|manies"
      + "|cacahuate\\w*|urticaria|roncha\\w*|hinchazon|hinchad[oa]s?|picazon|comezon|intoxic\\w*|epipen"
      + "|reaccion(es)? (alergica|a)\\w*)\\b"
      + "|\\b(me|se me|le|se le) (hincha|hinchan|hincho|hinche|inflama|inflaman|brota|brotan)\\b"
      + "|\\bme (hace|hacen|hizo) (dano|mal)\\b|\\bno (tolero|toleramos|tolera)\\b|\\b(me pica|se me cierra) la garganta\\b");
  private static final String ALLERGY_RESPONSE = "Gracias por avisarnos. Para tu seguridad, una persona del restaurante revisará tu consulta antes de continuar.";

  private final DatabaseClient db;
  private final TransactionalOperator tx;

  public ConversationResponseService(DatabaseClient db, TransactionalOperator tx) {
    this.db = db;
    this.tx = tx;
  }

  /** Deriva una mención de alergia sin llamar al modelo y devuelve la respuesta segura fija. */
  public Mono<Outcome> allergyHandoff(UUID restaurantId, UUID conversationId) {
    return handoff(restaurantId, conversationId, "Mención de alergia", "El cliente mencionó una alergia o intolerancia; no se ofrece garantía alimentaria.")
      .thenReturn(new Outcome(ALLERGY_RESPONSE, "HANDOFF"));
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

  static boolean mentionsAllergy(String text) {
    String normalized = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    return ALLERGY.matcher(normalized.replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ")).find();
  }

  public record Outcome(String body, String status) {}
}
