package ec.edu.ups.restaurant.agente;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.edu.ups.restaurant.common.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

class MapboxGeocodingAdapterTest {
  @Test
  void acceptsPreciseAddressAndKeepsTheRequestInEcuador() {
    var builder = WebClient.builder().exchangeFunction(request -> {
      assertThat(request.url().getPath()).isEqualTo("/search/geocode/v6/forward");
      assertThat(request.url().getQuery()).contains("country=EC", "types=address%2Cstreet", "autocomplete=false");
      return Mono.just(ClientResponse.create(HttpStatus.OK).header("Content-Type", "application/json")
        .body("{\"features\":[{\"properties\":{\"feature_type\":\"address\",\"match_code\":{\"confidence\":\"high\"},\"coordinates\":{\"latitude\":-2.9,\"longitude\":-79.0}}}]}").build());
    });
    var point = new MapboxGeocodingAdapter(builder, "fake-test-token", "https://api.mapbox.com")
      .locate("Calle Ficticia 123, Cuenca", -2.8974, -79.0045).block();
    assertThat(point).isEqualTo(new DeliveryGeocodingPort.Point(-2.9, -79.0));
  }

  @Test
  void rejectsLowConfidenceResultsInsteadOfGuessingATariff() {
    var builder = WebClient.builder().exchangeFunction(request -> Mono.just(
      ClientResponse.create(HttpStatus.OK).header("Content-Type", "application/json")
        .body("{\"features\":[{\"properties\":{\"feature_type\":\"address\",\"match_code\":{\"confidence\":\"low\"},\"coordinates\":{\"latitude\":-2.9,\"longitude\":-79.0}}}]}").build()));
    var adapter = new MapboxGeocodingAdapter(builder, "fake-test-token", "https://api.mapbox.com");
    assertThatThrownBy(() -> adapter.locate("Calle Ficticia", -2.8974, -79.0045).block())
      .isInstanceOf(ApiException.class).hasMessageContaining("precisión");
  }
}
