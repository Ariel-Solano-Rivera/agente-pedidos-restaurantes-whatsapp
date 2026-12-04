package ec.edu.ups.restaurant.administracion;

import static org.assertj.core.api.Assertions.assertThat;

import ec.edu.ups.restaurant.support.IntegrationTest;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Plataforma: alta atómica, aislamiento del rol global, desactivación y repetición idempotente. */
class PlatformBusinessIntegrationTest extends IntegrationTest {
  @Test
  void platformAdminCreatesAndDeactivatesAnIsolatedBusiness() {
    as(ADMIN).get().uri("/api/v1/platform/businesses").exchange().expectStatus().isForbidden();
    as(PLATFORM).get().uri("/api/v1/platform/businesses").exchange().expectStatus().isOk().expectBody().jsonPath("$.length()").isEqualTo(2);
    as(PLATFORM).post().uri("/api/v1/platform/businesses").bodyValue(Map.of()).exchange().expectStatus().isBadRequest().expectBody().jsonPath("$.code").isEqualTo("IDEMPOTENCY_KEY_REQUIRED");

    String key = key();
    Map<String, String> input = Map.of("name", "Costa Demo", "address", "Av. Prueba 12", "contact", "+593 000 000 999", "adminName", "Admin Costa", "adminEmail", "admin@costademo.test", "adminPassword", "password");
    as(PLATFORM).post().uri("/api/v1/platform/businesses").header("Idempotency-Key", key).bodyValue(input).exchange().expectStatus().isCreated().expectBody()
      .jsonPath("$.name").isEqualTo("Costa Demo").jsonPath("$.active").isEqualTo(true).jsonPath("$.userCount").isEqualTo(1);

    // La misma clave no crea una segunda fila, y el nuevo ADMIN entra únicamente a su propio restaurante.
    as(PLATFORM).post().uri("/api/v1/platform/businesses").header("Idempotency-Key", key).bodyValue(input).exchange().expectStatus().isCreated().expectBody()
      .jsonPath("$.name").isEqualTo("Costa Demo");
    Long restaurants = db.sql("SELECT count(*) c FROM restaurant WHERE name='Costa Demo'").map((row, metadata) -> row.get("c", Long.class)).one().block();
    assertThat(restaurants).isEqualTo(1L);
    as("admin@costademo.test").get().uri("/api/v1/me").exchange().expectStatus().isOk().expectBody().jsonPath("$.roles[0]").isEqualTo("ROLE_ADMIN");

    String businessId = db.sql("SELECT id FROM restaurant WHERE name='Costa Demo'").map((row, metadata) -> row.get("id", java.util.UUID.class)).one().block().toString();
    as(PLATFORM).put().uri("/api/v1/platform/businesses/{id}/active", businessId).bodyValue(Map.of("active", false)).exchange().expectStatus().isOk().expectBody().jsonPath("$.active").isEqualTo(false);
    as("admin@costademo.test").get().uri("/api/v1/me").exchange().expectStatus().isUnauthorized();

    Long audits = db.sql("SELECT count(*) c FROM platform_audit_log WHERE target_restaurant_id=:id").bind("id", java.util.UUID.fromString(businessId)).map((row, metadata) -> row.get("c", Long.class)).one().block();
    assertThat(audits).isEqualTo(2L);
  }
}
