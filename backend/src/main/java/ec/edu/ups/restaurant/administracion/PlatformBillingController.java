package ec.edu.ups.restaurant.administracion;

import ec.edu.ups.restaurant.common.ApiException;
import ec.edu.ups.restaurant.security.AppPrincipal;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.reactive.TransactionalOperator;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Suscripción mensual manual de plataforma; no procesa pagos ni guarda instrumentos financieros. */
@RestController
@RequestMapping("/api/v1/platform")
@PreAuthorize("hasRole('PLATFORM_ADMIN')")
public class PlatformBillingController {
  private final DatabaseClient db;
  private final TransactionalOperator tx;

  public PlatformBillingController(DatabaseClient db, TransactionalOperator tx) { this.db = db; this.tx = tx; }

  public record BillingConfig(UUID businessId, String businessName, BigDecimal monthlyAmount, String currency, int dueDay) {}
  public record BillingInput(BigDecimal monthlyAmount, String currency, Integer dueDay) {}
  public record PaymentInput(String period) {}
  public record Billing(UUID businessId, String businessName, boolean businessActive, BigDecimal monthlyAmount, String currency, int dueDay, LocalDate dueDate, String status, OffsetDateTime paidAt) {}

  @GetMapping("/billing")
  public Flux<Billing> list(@RequestParam(required = false) String period) { return rows(month(period)); }

  @PutMapping("/businesses/{id}/billing")
  public Mono<BillingConfig> update(@PathVariable UUID id, @RequestBody BillingInput input, @AuthenticationPrincipal AppPrincipal actor) {
    BigDecimal amount = amount(input.monthlyAmount()); String currency = currency(input.currency()); int dueDay = dueDay(input.dueDay());
    return config(id).flatMap(current -> same(current, amount, currency, dueDay) ? Mono.just(current) : tx.transactional(
      db.sql("UPDATE platform_business_billing SET monthly_amount=:amount,currency=:currency,due_day=:dueDay,updated_at=now() WHERE restaurante_id=:id")
        .bind("amount", amount).bind("currency", currency).bind("dueDay", dueDay).bind("id", id).fetch().rowsUpdated()
        .then(audit(actor.id(), id, "BUSINESS_BILLING_UPDATED"))
        .then(config(id))));
  }

  @PostMapping("/billing/{id}/payments")
  public Mono<Billing> markPaid(@PathVariable UUID id, @RequestBody PaymentInput input, @AuthenticationPrincipal AppPrincipal actor) {
    YearMonth period = month(input.period());
    return config(id).flatMap(config -> {
      if (config.monthlyAmount().signum() <= 0) return Mono.error(new ApiException(HttpStatus.CONFLICT, "BILLING_AMOUNT_REQUIRED", "Configura un monto mensual mayor a cero antes de registrar el pago"));
      LocalDate due = dueDate(period, config.dueDay());
      return tx.transactional(db.sql("INSERT INTO platform_monthly_payment(id,restaurante_id,period_start,amount,currency,due_date,recorded_by) VALUES(:id,:business,:period,:amount,:currency,:due,:actor) ON CONFLICT(restaurante_id,period_start) DO NOTHING")
        .bind("id", UUID.randomUUID()).bind("business", id).bind("period", period.atDay(1)).bind("amount", config.monthlyAmount()).bind("currency", config.currency()).bind("due", due).bind("actor", actor.id()).fetch().rowsUpdated()
        .flatMap(created -> (created > 0 ? audit(actor.id(), id, "BILLING_PAYMENT_RECORDED") : Mono.empty()).then(one(id, period))));
    });
  }

  private Flux<Billing> rows(YearMonth period) {
    return db.sql("SELECT r.id,r.name,r.active,b.monthly_amount,b.currency,b.due_day,p.paid_at FROM restaurant r JOIN platform_business_billing b ON b.restaurante_id=r.id "
        + "LEFT JOIN platform_monthly_payment p ON p.restaurante_id=r.id AND p.period_start=:period ORDER BY r.name")
      .bind("period", period.atDay(1)).map((row, metadata) -> billing(row, period)).all();
  }
  private Mono<Billing> one(UUID id, YearMonth period) { return rows(period).filter(item -> item.businessId().equals(id)).next().switchIfEmpty(Mono.error(notFound())); }
  private Mono<BillingConfig> config(UUID id) {
    return db.sql("SELECT r.id,r.name,b.monthly_amount,b.currency,b.due_day FROM restaurant r JOIN platform_business_billing b ON b.restaurante_id=r.id WHERE r.id=:id")
      .bind("id", id).map((row, metadata) -> new BillingConfig(row.get("id", UUID.class), row.get("name", String.class), row.get("monthly_amount", BigDecimal.class), row.get("currency", String.class), row.get("due_day", Integer.class))).one()
      .switchIfEmpty(Mono.error(notFound()));
  }
  private static Billing billing(io.r2dbc.spi.Row row, YearMonth period) {
    int dueDay = row.get("due_day", Integer.class); OffsetDateTime paidAt = row.get("paid_at", OffsetDateTime.class);
    LocalDate due = dueDate(period, dueDay); String status = paidAt != null ? "PAID" : LocalDate.now(ZoneOffset.UTC).isAfter(due) ? "OVERDUE" : "PENDING";
    return new Billing(row.get("id", UUID.class), row.get("name", String.class), Boolean.TRUE.equals(row.get("active", Boolean.class)), row.get("monthly_amount", BigDecimal.class), row.get("currency", String.class), dueDay, due, status, paidAt);
  }
  private Mono<Void> audit(UUID actor, UUID business, String action) { return db.sql("INSERT INTO platform_audit_log(id,platform_user_id,target_restaurant_id,action,correlation_id) VALUES(:id,:actor,:business,:action,:correlation)")
    .bind("id", UUID.randomUUID()).bind("actor", actor).bind("business", business).bind("action", action).bind("correlation", UUID.randomUUID()).fetch().rowsUpdated().then(); }
  private static boolean same(BillingConfig config, BigDecimal amount, String currency, int dueDay) { return config.monthlyAmount().compareTo(amount) == 0 && config.currency().equals(currency) && config.dueDay() == dueDay; }
  private static YearMonth month(String raw) {
    try { return raw == null || raw.isBlank() ? YearMonth.now(ZoneOffset.UTC) : YearMonth.parse(raw); }
    catch (Exception ignored) { throw new ApiException(HttpStatus.BAD_REQUEST, "BILLING_PERIOD_INVALID", "El período debe tener formato AAAA-MM"); }
  }
  private static LocalDate dueDate(YearMonth period, int day) { return period.atDay(Math.min(day, period.lengthOfMonth())); }
  private static BigDecimal amount(BigDecimal value) {
    if (value == null || value.signum() < 0 || value.scale() > 2 || value.compareTo(new BigDecimal("9999999999.99")) > 0) throw new ApiException(HttpStatus.BAD_REQUEST, "BILLING_AMOUNT_INVALID", "El monto debe tener hasta dos decimales y ser no negativo");
    return value.setScale(2);
  }
  private static String currency(String value) {
    String normalized = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    if (!normalized.matches("^[A-Z]{3}$")) throw new ApiException(HttpStatus.BAD_REQUEST, "BILLING_CURRENCY_INVALID", "La moneda debe usar un código ISO de tres letras");
    return normalized;
  }
  private static int dueDay(Integer value) {
    if (value == null || value < 1 || value > 31) throw new ApiException(HttpStatus.BAD_REQUEST, "BILLING_DUE_DAY_INVALID", "El vencimiento debe estar entre los días 1 y 31");
    return value;
  }
  private static ApiException notFound() { return new ApiException(HttpStatus.NOT_FOUND, "BUSINESS_NOT_FOUND", "Negocio no encontrado"); }
}
