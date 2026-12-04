package ec.edu.ups.restaurant.operacion;

import ec.edu.ups.restaurant.support.IntegrationTest;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DeliveryFeeIntegrationTest extends IntegrationTest {
  @Test
  void fixedFeeIsScopedToTheRestaurantAndOnlyAdminCanChangeIt() {
    as(ADMIN).get().uri("/api/v1/operation/delivery-fee").exchange().expectStatus().isOk()
      .expectBody().jsonPath("$.fee").isEqualTo("2.00");
    as(OTHER_ADMIN).get().uri("/api/v1/operation/delivery-fee").exchange().expectStatus().isOk()
      .expectBody().jsonPath("$.fee").doesNotExist();
    as(CAJA).put().uri("/api/v1/admin/operation/delivery-fee").bodyValue(Map.of("fee", "3.00"))
      .exchange().expectStatus().isForbidden();
    as(ADMIN).put().uri("/api/v1/admin/operation/delivery-fee").bodyValue(Map.of("fee", "-1"))
      .exchange().expectStatus().isBadRequest().expectBody().jsonPath("$.code").isEqualTo("DELIVERY_FEE_INVALID");
    as(ADMIN).put().uri("/api/v1/admin/operation/delivery-fee").bodyValue(Map.of("fee", "2.00"))
      .exchange().expectStatus().isOk().expectBody().jsonPath("$.fee").isEqualTo("2.00");
  }
}
