package ec.edu.ups.restaurant.administracion;

import static org.assertj.core.api.Assertions.assertThat;

import ec.edu.ups.restaurant.support.IntegrationTest;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Usuarios internos: roles permitidos, aislamiento, idempotencia, auditoría y último administrador. */
class RestaurantUserIntegrationTest extends IntegrationTest {
  @Test
  void adminManagesOnlyItsTeamAndTheLastAdministratorStaysActive() {
    as(CAJA).get().uri("/api/v1/admin/users").exchange().expectStatus().isForbidden();
    as(ADMIN).get().uri("/api/v1/admin/users").exchange().expectStatus().isOk().expectBody().jsonPath("$.length()").isEqualTo(3);

    String key = key();
    Map<String, String> input = Map.of("name", "Caja nueva", "email", "caja.nueva@marazul.test", "role", "CAJA", "password", "password");
    as(ADMIN).post().uri("/api/v1/admin/users").header("Idempotency-Key", key).bodyValue(input).exchange().expectStatus().isCreated().expectBody().jsonPath("$.role").isEqualTo("CAJA").jsonPath("$.active").isEqualTo(true);
    as(ADMIN).post().uri("/api/v1/admin/users").header("Idempotency-Key", key).bodyValue(input).exchange().expectStatus().isCreated();
    Long sameEmail = db.sql("SELECT count(*) total FROM app_user WHERE email='caja.nueva@marazul.test'").map((row, metadata) -> row.get("total", Long.class)).one().block();
    assertThat(sameEmail).isEqualTo(1L);

    String userId = db.sql("SELECT id FROM app_user WHERE email='caja.nueva@marazul.test'").map((row, metadata) -> row.get("id", java.util.UUID.class)).one().block().toString();
    as(ADMIN).put().uri("/api/v1/admin/users/{id}", userId).header("Idempotency-Key", key()).bodyValue(Map.of("name", "Caja actualizada", "email", "caja.nueva@marazul.test", "role", "COCINA", "password", ""))
      .exchange().expectStatus().isOk().expectBody().jsonPath("$.role").isEqualTo("COCINA");
    as(ADMIN).put().uri("/api/v1/admin/users/{id}/active", userId).header("Idempotency-Key", key()).bodyValue(Map.of("active", false)).exchange().expectStatus().isOk().expectBody().jsonPath("$.active").isEqualTo(false);
    as("caja.nueva@marazul.test").get().uri("/api/v1/me").exchange().expectStatus().isUnauthorized();

    String adminId = db.sql("SELECT id FROM app_user WHERE email=:email").bind("email", ADMIN).map((row, metadata) -> row.get("id", java.util.UUID.class)).one().block().toString();
    as(ADMIN).put().uri("/api/v1/admin/users/{id}/active", adminId).header("Idempotency-Key", key()).bodyValue(Map.of("active", false)).exchange().expectStatus().isEqualTo(409).expectBody().jsonPath("$.code").isEqualTo("LAST_ADMIN_REQUIRED");
    Long audits = db.sql("SELECT count(*) total FROM audit_log WHERE action IN ('USER_CREATED','USER_UPDATED','USER_DEACTIVATED')").map((row, metadata) -> row.get("total", Long.class)).one().block();
    assertThat(audits).isEqualTo(3L);
  }
}
