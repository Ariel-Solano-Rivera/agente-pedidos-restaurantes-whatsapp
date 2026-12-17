package ec.edu.ups.restaurant.agente;

import static org.junit.jupiter.api.Assertions.assertFalse;

import ec.edu.ups.restaurant.support.IntegrationTest;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class OpeningHoursIntegrationTest extends IntegrationTest {
  @Autowired ConversationCartService carts;

  @Test
  void restaurantWithoutSchedulesCannotTakeOrdersOrOfferPickup() {
    UUID restaurantId = UUID.randomUUID();
    db.sql("INSERT INTO restaurant(id,name) VALUES(:id,'Restaurante sin horario')")
      .bind("id", restaurantId).fetch().rowsUpdated().block();
    try {
      assertFalse(carts.operationalState(restaurantId).block().withinOpeningHoursNow());
      assertFalse(carts.withinOpeningHours(restaurantId, OffsetDateTime.now().plusDays(1)).block());
    } finally {
      db.sql("DELETE FROM restaurant WHERE id=:id").bind("id", restaurantId).fetch().rowsUpdated().block();
    }
  }
}
