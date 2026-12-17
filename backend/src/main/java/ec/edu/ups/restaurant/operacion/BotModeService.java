package ec.edu.ups.restaurant.operacion;

import ec.edu.ups.restaurant.common.ApiException;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Control global de Dinia por restaurante, independiente de horarios y pedidos. */
@Service
public class BotModeService {
  public static final String MANUAL_REASON = "Atención manual del restaurante";

  private final DatabaseClient db;
  private final TransactionalOperator tx;

  public BotModeService(DatabaseClient db, TransactionalOperator tx) {
    this.db = db;
    this.tx = tx;
  }

  public Mono<Boolean> enabled(UUID restaurantId) {
    return db.sql("SELECT bot_enabled FROM operation_settings WHERE restaurante_id=:r")
      .bind("r", restaurantId).map((row, meta) -> row.get("bot_enabled", Boolean.class)).one()
      .switchIfEmpty(Mono.error(new ApiException(HttpStatus.NOT_FOUND, "RESTAURANT_NOT_FOUND", "Restaurante no encontrado")));
  }

  public Mono<Boolean> set(UUID restaurantId, UUID actorId, boolean enabled) {
    return tx.transactional(db.sql("UPDATE operation_settings SET bot_enabled=:enabled,updated_at=now(),updated_by=:actor "
        + "WHERE restaurante_id=:r RETURNING bot_enabled")
      .bind("enabled", enabled).bind("actor", actorId).bind("r", restaurantId)
      .map((row, meta) -> row.get("bot_enabled", Boolean.class)).one()
      .switchIfEmpty(Mono.error(new ApiException(HttpStatus.NOT_FOUND, "RESTAURANT_NOT_FOUND", "Restaurante no encontrado")))
      .flatMap(saved -> audit(restaurantId, actorId, enabled).then(enabled ? releaseUnclaimedManualHandoffs(restaurantId) : Mono.empty())
        .thenReturn(saved)));
  }

  /** Los chats que una persona ya tomó conservan el control humano al volver a activar Dinia. */
  private Mono<Void> releaseUnclaimedManualHandoffs(UUID restaurantId) {
    return db.sql("UPDATE human_handoff SET status='RESOLVED' WHERE restaurante_id=:r AND reason=:reason "
        + "AND status='OPEN' RETURNING conversation_id")
      .bind("r", restaurantId).bind("reason", MANUAL_REASON)
      .map((row, meta) -> row.get("conversation_id", UUID.class)).all().collectList()
      .flatMapMany(Flux::fromIterable)
      .concatMap(conversationId -> db.sql("UPDATE conversation SET control_mode='AGENT' WHERE id=:id AND restaurante_id=:r "
          + "AND NOT EXISTS (SELECT 1 FROM human_handoff h WHERE h.restaurante_id=:r AND h.conversation_id=:id "
          + "AND h.status IN ('OPEN','IN_PROGRESS'))")
        .bind("id", conversationId).bind("r", restaurantId).fetch().rowsUpdated())
      .then();
  }

  private Mono<Void> audit(UUID restaurantId, UUID actorId, boolean enabled) {
    return db.sql("INSERT INTO audit_log(id,restaurante_id,actor_user_id,action,entity_type,entity_id,correlation_id) "
        + "VALUES(:id,:r,:actor,:action,'OPERATION',:r,:correlation)")
      .bind("id", UUID.randomUUID()).bind("r", restaurantId).bind("actor", actorId)
      .bind("action", enabled ? "BOT_ENABLED" : "BOT_DISABLED").bind("correlation", UUID.randomUUID())
      .fetch().rowsUpdated().then();
  }
}
