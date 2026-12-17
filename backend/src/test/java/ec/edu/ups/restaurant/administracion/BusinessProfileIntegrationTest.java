package ec.edu.ups.restaurant.administracion;

import static org.assertj.core.api.Assertions.assertThat;

import ec.edu.ups.restaurant.support.IntegrationTest;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Perfil propio: permisos ADMIN, aislamiento, validaciones y auditoría. */
class BusinessProfileIntegrationTest extends IntegrationTest {
  @Test
  void addressSuggestionsRequireAdminAndAValidPoint() {
    String path = "/api/v1/admin/business-profile/address-suggestion";
    as(CAJA).post().uri(path).bodyValue(Map.of("latitude", 0, "longitude", 0))
      .exchange().expectStatus().isForbidden();
    as(ADMIN).post().uri(path).bodyValue(Map.of("longitude", 0))
      .exchange().expectStatus().isBadRequest().expectBody().jsonPath("$.code").isEqualTo("DELIVERY_ORIGIN_INVALID");
    as(ADMIN).post().uri(path).bodyValue(Map.of("latitude", 0, "longitude", -181))
      .exchange().expectStatus().isBadRequest().expectBody().jsonPath("$.code").isEqualTo("DELIVERY_ORIGIN_INVALID");
  }

  @Test
  void adminUpdatesOnlyItsBusinessProfileAndTheChangeIsAudited() {
    as(CAJA).get().uri("/api/v1/admin/business-profile").exchange().expectStatus().isForbidden();
    as(ADMIN).get().uri("/api/v1/admin/business-profile").exchange().expectStatus().isOk().expectBody()
      .jsonPath("$.name").isEqualTo("Mar Azul Ficticio").jsonPath("$.address").isEqualTo("Av. Demo 100, Cuenca");

    as(ADMIN).put().uri("/api/v1/admin/business-profile").bodyValue(Map.of(
      "name", "Mar Azul", "address", "Av. del Restaurante 123, Cuenca", "contact", "+593 000 000 123",
      "deliveryLatitude", -2.8974, "deliveryLongitude", -79.0045))
      .exchange().expectStatus().isOk().expectBody().jsonPath("$.name").isEqualTo("Mar Azul")
      .jsonPath("$.address").isEqualTo("Av. del Restaurante 123, Cuenca").jsonPath("$.contact").isEqualTo("+593 000 000 123")
      .jsonPath("$.deliveryLatitude").isEqualTo(-2.8974).jsonPath("$.deliveryLongitude").isEqualTo(-79.0045);

    as(OTHER_ADMIN).get().uri("/api/v1/admin/business-profile").exchange().expectStatus().isOk().expectBody()
      .jsonPath("$.name").isEqualTo("Sierra Verde Ficticio");
    as(ADMIN).put().uri("/api/v1/admin/business-profile").bodyValue(Map.of("name", "   ", "address", "", "contact", ""))
      .exchange().expectStatus().isBadRequest().expectBody().jsonPath("$.code").isEqualTo("BUSINESS_NAME_REQUIRED");
    as(ADMIN).put().uri("/api/v1/admin/business-profile").bodyValue(Map.of("name", "Mar Azul", "deliveryLatitude", 91))
      .exchange().expectStatus().isBadRequest().expectBody().jsonPath("$.code").isEqualTo("DELIVERY_ORIGIN_INVALID");

    Long audits = db.sql("SELECT count(*) c FROM audit_log WHERE action='RESTAURANT_PROFILE_UPDATE'").map((row, metadata) -> row.get("c", Long.class)).one().block();
    assertThat(audits).isEqualTo(1L);

    var profile = Map.of("name", "Mar Azul", "address", "Av. del Restaurante 123, Cuenca");
    as(ADMIN).put().uri("/api/v1/admin/business-profile").bodyValue(profile)
      .exchange().expectStatus().isOk().expectBody().jsonPath("$.deliveryLongitude").isEqualTo(-79.0045);
    as(ADMIN).put().uri("/api/v1/admin/business-profile").bodyValue(Map.of(
      "name", "Mar Azul", "address", profile.get("address"), "clearDeliveryOrigin", true))
      .exchange().expectStatus().isOk().expectBody().jsonPath("$.deliveryLatitude").isEmpty()
      .jsonPath("$.deliveryLongitude").isEmpty().jsonPath("$.address").isEqualTo(profile.get("address"));
  }
}
