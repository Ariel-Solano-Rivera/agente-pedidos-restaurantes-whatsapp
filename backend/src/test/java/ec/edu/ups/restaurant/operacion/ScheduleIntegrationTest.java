package ec.edu.ups.restaurant.operacion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ec.edu.ups.restaurant.agente.ConversationCartService;
import ec.edu.ups.restaurant.support.IntegrationTest;
import java.time.LocalTime;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class ScheduleIntegrationTest extends IntegrationTest {
  @Autowired ConversationCartService carts;

  @Test
  void adminCanEditOwnScheduleAndChangesAreVisibleWithoutAffectingAnotherRestaurant() {
    OperationController.Schedule created = as(ADMIN).post().uri("/api/v1/admin/schedules")
      .bodyValue(Map.of("dayOfWeek", 4, "opensAt", "09:00", "closesAt", "17:00", "closed", false))
      .exchange().expectStatus().isCreated().expectBody(OperationController.Schedule.class).returnResult().getResponseBody();
    assertNotNull(created);
    UUID id = created.id();
    try {
      String path = "/api/v1/admin/schedules/" + id;
      as(CAJA).put().uri(path).bodyValue(Map.of("opensAt", "10:00", "closesAt", "18:00", "closed", false))
        .exchange().expectStatus().isForbidden();
      as(OTHER_ADMIN).put().uri(path).bodyValue(Map.of("opensAt", "10:00", "closesAt", "18:00", "closed", false))
        .exchange().expectStatus().isNotFound().expectBody().jsonPath("$.code").isEqualTo("SCHEDULE_NOT_FOUND");
      as(ADMIN).put().uri(path).bodyValue(Map.of("opensAt", "18:00", "closesAt", "10:00", "closed", false))
        .exchange().expectStatus().isBadRequest().expectBody().jsonPath("$.code").isEqualTo("SCHEDULE_INVALID");

      OperationController.Schedule updated = as(ADMIN).put().uri(path)
        .bodyValue(Map.of("opensAt", "10:00", "closesAt", "18:00", "closed", false))
        .exchange().expectStatus().isOk().expectBody(OperationController.Schedule.class).returnResult().getResponseBody();
      assertNotNull(updated);
      assertEquals(id, updated.id());
      assertEquals(4, updated.dayOfWeek());
      assertEquals(LocalTime.of(10, 0), updated.opensAt());
      assertEquals(LocalTime.of(18, 0), updated.closesAt());
      assertTrue(as(ADMIN).get().uri("/api/v1/operation/schedules").exchange().expectStatus().isOk()
        .expectBodyList(OperationController.Schedule.class).returnResult().getResponseBody().stream()
        .anyMatch(row -> row.id().equals(id) && row.opensAt().equals(LocalTime.of(10, 0))));
      assertTrue(carts.operationalState(UUID.fromString("11111111-1111-1111-1111-111111111111"))
        .block().openingHours().contains("jueves: 10:00-18:00"));

      OperationController.Schedule closed = as(ADMIN).put().uri(path)
        .bodyValue(Map.of("opensAt", "00:00", "closesAt", "00:00", "closed", true))
        .exchange().expectStatus().isOk().expectBody(OperationController.Schedule.class).returnResult().getResponseBody();
      assertNotNull(closed);
      assertTrue(closed.closed());
      assertEquals(LocalTime.MIDNIGHT, closed.opensAt());

      as(CAJA).delete().uri(path).exchange().expectStatus().isForbidden();
      as(OTHER_ADMIN).delete().uri(path).exchange().expectStatus().isNotFound()
        .expectBody().jsonPath("$.code").isEqualTo("SCHEDULE_NOT_FOUND");
      as(ADMIN).delete().uri(path).exchange().expectStatus().isNoContent();
      assertTrue(as(ADMIN).get().uri("/api/v1/operation/schedules").exchange().expectStatus().isOk()
        .expectBodyList(OperationController.Schedule.class).returnResult().getResponseBody().stream()
        .noneMatch(row -> row.id().equals(id)));
      as(ADMIN).delete().uri(path).exchange().expectStatus().isNotFound()
        .expectBody().jsonPath("$.code").isEqualTo("SCHEDULE_NOT_FOUND");
    } finally {
      db.sql("DELETE FROM opening_hours WHERE id=:id").bind("id", id).fetch().rowsUpdated().block();
    }
  }
}
