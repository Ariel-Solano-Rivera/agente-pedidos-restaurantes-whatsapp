package ec.edu.ups.restaurant.agente;

import com.fasterxml.jackson.databind.JsonNode;
import ec.edu.ups.restaurant.common.ApiException;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

@Component
public class MapboxGeocodingAdapter implements DeliveryGeocodingPort {
  private final WebClient client;
  private final String token;

  public MapboxGeocodingAdapter(WebClient.Builder builder,
      @Value("${app.mapbox.access-token:}") String token,
      @Value("${app.mapbox.base-url:https://api.mapbox.com}") String baseUrl) {
    this.client = builder.baseUrl(baseUrl).build();
    this.token = token;
  }

  @Override
  public Mono<Point> locate(String address, double originLatitude, double originLongitude) {
    if (token.isBlank()) return Mono.error(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DELIVERY_GEOCODING_UNAVAILABLE", "No podemos calcular la entrega ahora. Inténtalo más tarde o elige retiro."));
    return client.get().uri(uri -> uri.path("/search/geocode/v6/forward")
        .queryParam("q", address)
        .queryParam("access_token", token)
        .queryParam("country", "EC")
        .queryParam("types", "address,street")
        .queryParam("autocomplete", "false")
        .queryParam("limit", "1")
        .queryParam("proximity", originLongitude + "," + originLatitude).build())
      .retrieve().bodyToMono(JsonNode.class).timeout(Duration.ofSeconds(8))
      .flatMap(body -> {
        JsonNode feature = body.path("features").path(0);
        JsonNode coordinates = feature.path("properties").path("coordinates");
        String confidence = feature.path("properties").path("match_code").path("confidence").asText("");
        String featureType = feature.path("properties").path("feature_type").asText();
        if (!("address".equals(featureType) || "street".equals(featureType))
            || !("exact".equals(confidence) || "high".equals(confidence))
            || !coordinates.path("latitude").isNumber() || !coordinates.path("longitude").isNumber()) {
          return Mono.error(new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "DELIVERY_ADDRESS_UNCLEAR", "No pude ubicar esa dirección con precisión. Indica calle, número y ciudad, o elige retiro."));
        }
        return Mono.just(new Point(coordinates.path("latitude").asDouble(), coordinates.path("longitude").asDouble()));
      })
      .onErrorMap(error -> error instanceof ApiException ? error : new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DELIVERY_GEOCODING_UNAVAILABLE", "No podemos calcular la entrega ahora. Inténtalo más tarde o elige retiro."));
  }
}
