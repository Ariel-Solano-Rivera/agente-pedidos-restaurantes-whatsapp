package ec.edu.ups.restaurant.administracion;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/** Métricas globales agregadas. Nunca devuelve clientes, teléfonos ni el contenido de los mensajes. */
@RestController
@RequestMapping("/api/v1/platform/dashboard")
@PreAuthorize("hasRole('PLATFORM_ADMIN')")
public class PlatformDashboardController {
  private final DatabaseClient db;

  public PlatformDashboardController(DatabaseClient db) { this.db = db; }

  public record Summary(long businesses, long activeBusinesses, long messages, long customerMessages, long agentMessages, long staffMessages, long openHandoffs) {}
  public record BusinessActivity(UUID businessId, String businessName, boolean active, long messages, long customerMessages, long agentMessages, long staffMessages, long openHandoffs) {}
  public record Dashboard(String range, OffsetDateTime from, Summary summary, List<BusinessActivity> businesses) {}

  @GetMapping
  public Mono<Dashboard> dashboard(@RequestParam(defaultValue = "LAST_30_DAYS") String range) {
    Range selected = Range.parse(range);
    OffsetDateTime from = selected.from();
    String sql = "WITH messages AS (SELECT restaurante_id,count(*) messages,"
      + "count(*) FILTER (WHERE author_type='CUSTOMER') customer_messages,"
      + "count(*) FILTER (WHERE author_type='AGENT') agent_messages,"
      + "count(*) FILTER (WHERE author_type='STAFF') staff_messages FROM conversation_message WHERE created_at>=:from GROUP BY restaurante_id), "
      + "handoffs AS (SELECT restaurante_id,count(*) open_handoffs FROM human_handoff WHERE status IN ('OPEN','IN_PROGRESS') GROUP BY restaurante_id) "
      + "SELECT r.id,r.name,r.active,COALESCE(m.messages,0) messages,COALESCE(m.customer_messages,0) customer_messages,"
      + "COALESCE(m.agent_messages,0) agent_messages,COALESCE(m.staff_messages,0) staff_messages,COALESCE(h.open_handoffs,0) open_handoffs "
      + "FROM restaurant r LEFT JOIN messages m ON m.restaurante_id=r.id LEFT JOIN handoffs h ON h.restaurante_id=r.id ORDER BY messages DESC,r.name";
    return db.sql(sql).bind("from", from).map((row, metadata) -> new BusinessActivity(
      row.get("id", UUID.class), row.get("name", String.class), Boolean.TRUE.equals(row.get("active", Boolean.class)), count(row, "messages"),
      count(row, "customer_messages"), count(row, "agent_messages"), count(row, "staff_messages"), count(row, "open_handoffs"))).all().collectList()
      .map(items -> new Dashboard(selected.name(), from, summary(items), items));
  }

  private static Summary summary(List<BusinessActivity> items) {
    return new Summary(items.size(), items.stream().filter(BusinessActivity::active).count(), items.stream().mapToLong(BusinessActivity::messages).sum(),
      items.stream().mapToLong(BusinessActivity::customerMessages).sum(), items.stream().mapToLong(BusinessActivity::agentMessages).sum(),
      items.stream().mapToLong(BusinessActivity::staffMessages).sum(), items.stream().mapToLong(BusinessActivity::openHandoffs).sum());
  }
  private static long count(io.r2dbc.spi.Row row, String name) { Long value = row.get(name, Long.class); return value == null ? 0 : value; }

  private enum Range {
    TODAY(0), LAST_7_DAYS(6), LAST_30_DAYS(29);
    private final long days;
    Range(long days) { this.days = days; }
    OffsetDateTime from() { return OffsetDateTime.now(ZoneOffset.UTC).toLocalDate().minusDays(days).atStartOfDay().atOffset(ZoneOffset.UTC); }
    static Range parse(String raw) {
      try { return valueOf(raw.trim().toUpperCase()); }
      catch (Exception ignored) { throw new ec.edu.ups.restaurant.common.ApiException(HttpStatus.BAD_REQUEST, "RANGE_INVALID", "Período no reconocido"); }
    }
  }
}
