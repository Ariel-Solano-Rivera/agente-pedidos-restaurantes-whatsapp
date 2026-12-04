package ec.edu.ups.restaurant.administracion;

import static org.assertj.core.api.Assertions.assertThat;

import ec.edu.ups.restaurant.support.IntegrationTest;
import java.time.YearMonth;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;

/** Plataforma: métricas agregadas sin PII y cobro mensual manual configurable por negocio. */
class PlatformAnalyticsBillingIntegrationTest extends IntegrationTest {
  private static final String MAR_AZUL = "11111111-1111-1111-1111-111111111111";
  private static final ParameterizedTypeReference<Map<String, Object>> JSON = new ParameterizedTypeReference<>() {};

  @Test
  @SuppressWarnings("unchecked")
  void platformSeesOnlyAggregatesAndControlsMonthlyBilling() {
    as(ADMIN).get().uri("/api/v1/platform/dashboard").exchange().expectStatus().isForbidden();
    Map<String, Object> dashboard = as(PLATFORM).get().uri("/api/v1/platform/dashboard?range=LAST_7_DAYS").exchange().expectStatus().isOk().expectBody(JSON).returnResult().getResponseBody();
    assertThat((Map<String, Object>) dashboard.get("summary")).containsKeys("businesses", "messages", "agentMessages", "openHandoffs");
    assertThat((java.util.List<Map<String, Object>>) dashboard.get("businesses")).allSatisfy(row -> {
      assertThat(row).containsKeys("businessId", "businessName", "messages", "agentMessages", "staffMessages", "openHandoffs");
      assertThat(row).doesNotContainKeys("body", "phone", "customerName");
    });

    as(ADMIN).get().uri("/api/v1/platform/billing").exchange().expectStatus().isForbidden();
    as(PLATFORM).put().uri("/api/v1/platform/businesses/{id}/billing", MAR_AZUL).bodyValue(Map.of("monthlyAmount", 45.50, "currency", "eur", "dueDay", 28)).exchange().expectStatus().isOk().expectBody()
      .jsonPath("$.monthlyAmount").isEqualTo(45.50).jsonPath("$.currency").isEqualTo("EUR").jsonPath("$.dueDay").isEqualTo(28);

    String period = YearMonth.now(java.time.ZoneOffset.UTC).plusMonths(1).toString();
    Map<String, Object> paid = as(PLATFORM).post().uri("/api/v1/platform/billing/{id}/payments", MAR_AZUL).bodyValue(Map.of("period", period)).exchange().expectStatus().isOk().expectBody(JSON).returnResult().getResponseBody();
    assertThat(paid).containsEntry("status", "PAID").containsEntry("currency", "EUR");
    as(PLATFORM).post().uri("/api/v1/platform/billing/{id}/payments", MAR_AZUL).bodyValue(Map.of("period", period)).exchange().expectStatus().isOk().expectBody().jsonPath("$.status").isEqualTo("PAID");

    Long audits = db.sql("SELECT count(*) c FROM platform_audit_log WHERE target_restaurant_id=:id AND action IN ('BUSINESS_BILLING_UPDATED','BILLING_PAYMENT_RECORDED')")
      .bind("id", java.util.UUID.fromString(MAR_AZUL)).map((row, metadata) -> row.get("c", Long.class)).one().block();
    assertThat(audits).isEqualTo(2L);
  }
}
