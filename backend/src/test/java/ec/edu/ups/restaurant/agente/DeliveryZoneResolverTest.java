package ec.edu.ups.restaurant.agente;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;

class DeliveryZoneResolverTest {
  @Test
  void distanceUsesStraightLineKilometers() {
    assertThat(DeliveryZoneResolver.distanceKm(-2.8974, -79.0045, -2.8974, -79.0045)).isZero();
    assertThat(DeliveryZoneResolver.distanceKm(-2.8974, -79.0045, -2.9064, -79.0045)).isBetween(0.9, 1.1);
  }
}
