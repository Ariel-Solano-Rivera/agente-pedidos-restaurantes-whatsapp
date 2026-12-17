package ec.edu.ups.restaurant.administracion;

import ec.edu.ups.restaurant.security.AppPrincipal;
import ec.edu.ups.restaurant.security.Tenant;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Feed duradero del panel. Los eventos provienen de las mismas transacciones de pedidos, pagos y derivaciones. */
@RestController
@RequestMapping("/api/v1/notifications")
@PreAuthorize("hasAnyRole('ADMIN','CAJA','COCINA')")
public class NotificationController {
  private final DatabaseClient db;

  public NotificationController(DatabaseClient db) { this.db = db; }

  public record Notice(long id, String kind, String title, String body, String targetView, UUID targetId,
                       OffsetDateTime createdAt, boolean read) {}
  public record Feed(List<Notice> items, long unreadCount, long readCount, long latestId) {}

  private boolean office(AppPrincipal user) {
    return user.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN") || a.getAuthority().equals("ROLE_CAJA"));
  }

  private String selectSql(String suffix) {
    return "SELECT n.id,n.kind,n.title,n.body,n.target_view,n.target_id,n.created_at, "
      + "(r.notification_id IS NOT NULL) AS is_read FROM panel_notification n "
      + "LEFT JOIN panel_notification_read r ON r.restaurante_id=n.restaurante_id AND r.notification_id=n.id AND r.user_id=:user "
      + "WHERE n.restaurante_id=:restaurant AND (n.audience='ALL' OR :office) "
      + "AND NOT EXISTS (SELECT 1 FROM panel_notification_hidden h WHERE h.restaurante_id=n.restaurante_id "
      + "AND h.notification_id=n.id AND h.user_id=:user) " + suffix;
  }

  private Notice map(io.r2dbc.spi.Row row) {
    return new Notice(row.get("id", Long.class), row.get("kind", String.class), row.get("title", String.class),
      row.get("body", String.class), row.get("target_view", String.class), row.get("target_id", UUID.class),
      row.get("created_at", OffsetDateTime.class), Boolean.TRUE.equals(row.get("is_read", Boolean.class)));
  }

  private Flux<Notice> items(UUID restaurant, AppPrincipal user, Long before) {
    String filter = before == null ? "" : " AND n.id < :before";
    var query = db.sql(selectSql(filter + " ORDER BY n.id DESC LIMIT 50"))
      .bind("restaurant", restaurant).bind("user", user.id()).bind("office", office(user));
    if (before != null) query = query.bind("before", before);
    return query.map((row, metadata) -> map(row)).all();
  }

  private Mono<Long> unread(UUID restaurant, AppPrincipal user) {
    return db.sql("SELECT count(*) AS total FROM panel_notification n WHERE n.restaurante_id=:restaurant "
      + "AND (n.audience='ALL' OR :office) AND NOT EXISTS (SELECT 1 FROM panel_notification_read r "
      + "WHERE r.restaurante_id=n.restaurante_id AND r.notification_id=n.id AND r.user_id=:user)")
      .bind("restaurant", restaurant).bind("office", office(user)).bind("user", user.id())
      .map((row, metadata) -> row.get("total", Long.class)).one();
  }

  private Mono<Long> latest(UUID restaurant, AppPrincipal user) {
    return db.sql("SELECT coalesce(max(id),0) AS latest FROM panel_notification WHERE restaurante_id=:restaurant "
      + "AND (audience='ALL' OR :office)")
      .bind("restaurant", restaurant).bind("office", office(user))
      .map((row, metadata) -> row.get("latest", Long.class)).one();
  }

  private Mono<Long> readCount(UUID restaurant, AppPrincipal user) {
    return db.sql("SELECT count(*) AS total FROM panel_notification n "
      + "JOIN panel_notification_read r ON r.restaurante_id=n.restaurante_id AND r.notification_id=n.id AND r.user_id=:user "
      + "WHERE n.restaurante_id=:restaurant AND (n.audience='ALL' OR :office) "
      + "AND NOT EXISTS (SELECT 1 FROM panel_notification_hidden h WHERE h.restaurante_id=n.restaurante_id "
      + "AND h.notification_id=n.id AND h.user_id=:user)")
      .bind("restaurant", restaurant).bind("user", user.id()).bind("office", office(user))
      .map((row, metadata) -> row.get("total", Long.class)).one();
  }

  @GetMapping
  public Mono<Feed> feed(@AuthenticationPrincipal AppPrincipal user, @RequestParam(required = false) Long before) {
    return Tenant.restaurantId().flatMap(restaurant -> Mono.zip(items(restaurant, user, before).collectList(),
      unread(restaurant, user), readCount(restaurant, user), latest(restaurant, user))
      .map(value -> new Feed(value.getT1(), value.getT2(), value.getT3(), value.getT4())));
  }

  @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  public Flux<ServerSentEvent<Notice>> stream(@AuthenticationPrincipal AppPrincipal user,
                                                @RequestParam(defaultValue = "0") long after) {
    return Tenant.restaurantId().flatMapMany(restaurant -> {
      AtomicLong cursor = new AtomicLong(Math.max(0, after));
      Flux<ServerSentEvent<Notice>> events = Flux.interval(Duration.ZERO, Duration.ofSeconds(2))
        .concatMap(tick -> db.sql(selectSql(" AND n.id > :after ORDER BY n.id ASC LIMIT 100"))
          .bind("restaurant", restaurant).bind("user", user.id()).bind("office", office(user))
          .bind("after", cursor.get()).map((row, metadata) -> map(row)).all().collectList())
        .flatMapIterable(list -> list)
        .map(notice -> {
          cursor.accumulateAndGet(notice.id(), Math::max);
          return ServerSentEvent.builder(notice).id(Long.toString(notice.id())).build();
        });
      Flux<ServerSentEvent<Notice>> keepalive = Flux.interval(Duration.ofSeconds(20))
        .map(tick -> ServerSentEvent.<Notice>builder().comment("keepalive").build());
      return Flux.merge(events, keepalive);
    });
  }

  @PostMapping("/{id}/read")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public Mono<Void> markRead(@AuthenticationPrincipal AppPrincipal user, @PathVariable long id) {
    return Tenant.restaurantId().flatMap(restaurant -> db.sql("INSERT INTO panel_notification_read(restaurante_id,notification_id,user_id) "
      + "SELECT n.restaurante_id,n.id,:user FROM panel_notification n WHERE n.restaurante_id=:restaurant "
      + "AND n.id=:id AND (n.audience='ALL' OR :office) ON CONFLICT DO NOTHING")
      .bind("user", user.id()).bind("restaurant", restaurant).bind("id", id).bind("office", office(user))
      .fetch().rowsUpdated().then());
  }

  @PostMapping("/read-all")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public Mono<Void> markAllRead(@AuthenticationPrincipal AppPrincipal user) {
    return Tenant.restaurantId().flatMap(restaurant -> db.sql("INSERT INTO panel_notification_read(restaurante_id,notification_id,user_id) "
      + "SELECT n.restaurante_id,n.id,:user FROM panel_notification n WHERE n.restaurante_id=:restaurant "
      + "AND (n.audience='ALL' OR :office) ON CONFLICT DO NOTHING")
      .bind("user", user.id()).bind("restaurant", restaurant).bind("office", office(user))
      .fetch().rowsUpdated().then());
  }

  @DeleteMapping("/read")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public Mono<Void> hideRead(@AuthenticationPrincipal AppPrincipal user) {
    return Tenant.restaurantId().flatMap(restaurant -> db.sql("INSERT INTO panel_notification_hidden(restaurante_id,notification_id,user_id) "
      + "SELECT n.restaurante_id,n.id,:user FROM panel_notification n "
      + "JOIN panel_notification_read r ON r.restaurante_id=n.restaurante_id AND r.notification_id=n.id AND r.user_id=:user "
      + "WHERE n.restaurante_id=:restaurant AND (n.audience='ALL' OR :office) ON CONFLICT DO NOTHING")
      .bind("user", user.id()).bind("restaurant", restaurant).bind("office", office(user))
      .fetch().rowsUpdated().then());
  }
}
