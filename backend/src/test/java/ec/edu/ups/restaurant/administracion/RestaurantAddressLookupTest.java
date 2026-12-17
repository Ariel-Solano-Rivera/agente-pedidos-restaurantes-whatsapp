package ec.edu.ups.restaurant.administracion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.edu.ups.restaurant.common.ApiException;
import java.math.BigDecimal;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

class RestaurantAddressLookupTest {
  private final AtomicInteger calls = new AtomicInteger();

  private RestaurantAddressLookup stub(HttpStatus status, String json) {
    var builder = WebClient.builder().exchangeFunction(request -> {
      calls.incrementAndGet();
      assertThat(request.headers().getFirst("User-Agent")).startsWith("Dinia-");
      if (request.url().getPath().equals("/interpreter"))
        return Mono.just(ClientResponse.create(HttpStatus.OK).header("Content-Type", "application/json")
          .body("{\"elements\":[]}").build());
      assertThat(request.url().getPath()).isEqualTo("/reverse");
      assertThat(request.url().getQuery()).contains("lat=1.000000", "lon=0.000000", "accept-language=es");
      return Mono.just(ClientResponse.create(status).header("Content-Type", "application/json").body(json).build());
    });
    return new RestaurantAddressLookup(builder, "https://example.test", "https://example.test");
  }

  @Test
  void suggestsStreetAndReusesTheSamePoint() {
    var service = stub(HttpStatus.OK, """
      {"address":{"road":"Av. Demo","house_number":"100","city":"Cuenca","country":"Ecuador"}}
      """);
    assertThat(service.street(BigDecimal.ONE, BigDecimal.ZERO).block()).isEqualTo("Av. Demo 100, Cuenca");
    assertThat(service.street(new BigDecimal("1.000"), BigDecimal.ZERO).block()).isEqualTo("Av. Demo 100, Cuenca");
    assertThat(calls.get()).isEqualTo(2);
  }

  @Test
  void noStreetDoesNotReturnJustTheCityAndRapidLookupsAreLimited() {
    var service = stub(HttpStatus.OK, """
      {"address":{"city":"Cuenca"}}
      """);
    assertThat(service.street(BigDecimal.ONE, BigDecimal.ZERO).block()).isNull();
    assertThatThrownBy(() -> service.street(BigDecimal.ZERO, BigDecimal.ZERO).block())
      .isInstanceOfSatisfying(ApiException.class, ex -> assertThat(ex.code()).isEqualTo("ADDRESS_LOOKUP_BUSY"));
    assertThat(calls.get()).isOne();
  }

  @Test
  void providerFailureHasAStableError() {
    var service = stub(HttpStatus.BAD_GATEWAY, "{}");
    assertThatThrownBy(() -> service.street(BigDecimal.ONE, BigDecimal.ZERO).block())
      .isInstanceOfSatisfying(ApiException.class, ex -> assertThat(ex.code()).isEqualTo("ADDRESS_LOOKUP_UNAVAILABLE"));
  }

  @Test
  void suggestsOnlyAStreetThatActuallyIntersectsNearThePoint() {
    var builder = WebClient.builder().exchangeFunction(request -> Mono.just(
      ClientResponse.create(HttpStatus.OK).header("Content-Type", "application/json")
        .body(request.url().getPath().equals("/reverse")
          ? "{\"address\":{\"road\":\"Simón Bolívar\",\"house_number\":\"1328\",\"city\":\"Cuenca\"}}"
          : """
            {"elements":[
              {"tags":{"name":"Calle Simón Bolívar","highway":"residential"},"nodes":[1,2],"geometry":[{"lat":1.0001,"lon":0.0},{"lat":1.0002,"lon":0.0}]},
              {"tags":{"name":"Benigno Malo","highway":"residential"},"nodes":[1,3],"geometry":[{"lat":1.0001,"lon":0.0},{"lat":1.0001,"lon":0.001}]},
              {"tags":{"name":"Calle Paralela","highway":"residential"},"nodes":[4,5],"geometry":[{"lat":1.0,"lon":0.00001},{"lat":1.0002,"lon":0.00001}]}
            ]}
            """).build()));
    var service = new RestaurantAddressLookup(builder, "https://example.test", "https://example.test");
    assertThat(service.street(BigDecimal.ONE, BigDecimal.ZERO).block())
      .isEqualTo("Simón Bolívar 1328 y Benigno Malo, Cuenca");
  }

  @Test
  void keepsTheMainStreetWhenNearbyRoadsAreUnavailable() {
    var builder = WebClient.builder().exchangeFunction(request -> Mono.just(
      request.url().getPath().equals("/reverse")
        ? ClientResponse.create(HttpStatus.OK).header("Content-Type", "application/json")
            .body("{\"address\":{\"road\":\"Simón Bolívar\",\"city\":\"Cuenca\"}}").build()
        : ClientResponse.create(HttpStatus.BAD_GATEWAY).body("Unavailable").build()));
    var service = new RestaurantAddressLookup(builder, "https://example.test", "https://example.test");
    assertThat(service.street(BigDecimal.ONE, BigDecimal.ZERO).block()).isEqualTo("Simón Bolívar, Cuenca");
  }
}
