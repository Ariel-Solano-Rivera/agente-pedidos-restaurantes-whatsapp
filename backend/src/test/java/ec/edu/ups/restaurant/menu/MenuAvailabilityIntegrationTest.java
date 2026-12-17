package ec.edu.ups.restaurant.menu;

import static org.assertj.core.api.Assertions.assertThat;

import ec.edu.ups.restaurant.support.IntegrationTest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;

/** Indicador `available` de cada plato y aislamiento del menú. */
class MenuAvailabilityIntegrationTest extends IntegrationTest {
  private static final String ENCEBOLLADO = "11111111-1111-1111-1111-111111111301";
  private static final String LIMONADA = "11111111-1111-1111-1111-111111111302";
  private static final String LIMONADA_VASO = "11111111-1111-1111-1111-111111111402";

  private List<Map<String, Object>> dishes(String email) {
    return as(email).get().uri("/api/v1/menu/dishes").exchange().expectStatus().isOk()
      .expectBody(new ParameterizedTypeReference<List<Map<String, Object>>>() {}).returnResult().getResponseBody();
  }

  private Map<String, Object> dish(String email, String id) {
    return dishes(email).stream().filter(item -> item.get("id").equals(id)).findFirst().orElseThrow();
  }

  @Test
  void trackedDishWithStockIsAvailableAndBecomesSoldOutAtZero() {
    assertThat(dish(CAJA, ENCEBOLLADO).get("available")).isEqualTo(true);
    as(CAJA).post().uri("/api/v1/availability/adjustments").header("Idempotency-Key", key())
      .bodyValue(Map.of("variantId", LIMONADA_VASO, "delta", -30, "reason", "Venta presencial ficticia")).exchange().expectStatus().isOk();
    try {
      assertThat(dish(CAJA, LIMONADA).get("available")).isEqualTo(false);
    } finally {
      // La base de Testcontainers se comparte entre clases: se repone el stock para no agotar la limonada en otras pruebas.
      as(CAJA).post().uri("/api/v1/availability/adjustments").header("Idempotency-Key", key())
        .bodyValue(Map.of("variantId", LIMONADA_VASO, "delta", 30, "reason", "Reposición ficticia")).exchange().expectStatus().isOk();
    }
  }

  @Test
  void newDishWithoutControlledQuantityIsAvailableUnlessDeactivatedOrSoldOut() {
    Map<String, Object> created = as(ADMIN).post().uri("/api/v1/admin/dishes").bodyValue(Map.of(
        "categoryId", "11111111-1111-1111-1111-111111111202", "name", "Jugo ficticio", "description", "Prueba", "active", true,
        "variants", List.of(Map.of("presentationId", "11111111-1111-1111-1111-111111113002", "price", 2.25, "active", true))))
      .exchange().expectStatus().isCreated().expectBody(new ParameterizedTypeReference<Map<String, Object>>() {}).returnResult().getResponseBody();
    assertThat(created.get("available")).isEqualTo(true);
    db.sql("UPDATE availability SET sold_out=true WHERE variant_id IN (SELECT id FROM sellable_variant WHERE dish_id=:d)")
      .bind("d", java.util.UUID.fromString((String) created.get("id"))).fetch().rowsUpdated().block();
    assertThat(dish(ADMIN, (String) created.get("id")).get("available")).isEqualTo(false);
  }

  @Test
  void anotherRestaurantDoesNotSeeTheMenu() {
    assertThat(dishes(OTHER_ADMIN)).extracting(item -> item.get("id")).doesNotContain(ENCEBOLLADO, LIMONADA);
  }

  @Test
  void ingredientDetailsCanBeCreatedAndEditedWithoutLosingTheDish() {
    Map<String, Object> created = as(ADMIN).post().uri("/api/v1/admin/dishes").bodyValue(Map.of(
        "categoryId", "11111111-1111-1111-1111-111111111202", "name", "Sopa informativa ficticia", "description", "Plato de prueba",
        "informationalIngredients", "Pescado, yuca y cilantro", "active", true,
        "variants", List.of(Map.of("presentationId", "11111111-1111-1111-1111-111111113002", "price", 3.25, "active", true))))
      .exchange().expectStatus().isCreated().expectBody(new ParameterizedTypeReference<Map<String, Object>>() {}).returnResult().getResponseBody();
    String id = (String) created.get("id");
    assertThat(created.get("ingredients")).isEqualTo("Pescado, yuca y cilantro");
    as(ADMIN).put().uri("/api/v1/admin/dishes/{id}", id).bodyValue(Map.of(
        "categoryId", created.get("categoryId"), "name", created.get("name"), "description", created.get("description"),
        "informationalIngredients", "Pescado, yuca y limón", "presentationId", "11111111-1111-1111-1111-111111113002",
        "price", 3.25, "extras", List.of(), "ingredients", List.of()))
      .exchange().expectStatus().isOk().expectBody().jsonPath("$.ingredients").isEqualTo("Pescado, yuca y limón");
    assertThat(dish(CAJA, id).get("ingredients")).isEqualTo("Pescado, yuca y limón");
  }
}
