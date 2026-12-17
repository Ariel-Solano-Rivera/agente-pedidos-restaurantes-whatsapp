package ec.edu.ups.restaurant.administracion;

import com.fasterxml.jackson.databind.JsonNode;
import ec.edu.ups.restaurant.common.ApiException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

/** Solo para la selección manual del local. El límite es compartido entre restaurantes. */
@Component
class RestaurantAddressLookup {
  private record Key(BigDecimal lat, BigDecimal lon) {}
  private record Entry(long created, Mono<String> result) {}
  private final LinkedHashMap<Key, Entry> cache = new LinkedHashMap<>();
  private final WebClient client;
  private final WebClient roadsClient;
  private long lastRequest = System.nanoTime() - Duration.ofSeconds(1).toNanos();

  RestaurantAddressLookup(WebClient.Builder builder,
      @Value("${NOMINATIM_BASE_URL:https://nominatim.openstreetmap.org}") String baseUrl,
      @Value("${OVERPASS_BASE_URL:https://ovp.dresel.systems/api-sa}") String roadsBaseUrl) {
    client = builder.baseUrl(baseUrl)
      .defaultHeader("User-Agent", "Dinia-RestaurantAdmin/1.0 (https://github.com/Ariel-Solano-Rivera/agente-pedidos-restaurantes-whatsapp)")
      .build();
    roadsClient = builder.baseUrl(roadsBaseUrl)
      .defaultHeader("User-Agent", "Dinia-RestaurantAdmin/1.0 (https://github.com/Ariel-Solano-Rivera/agente-pedidos-restaurantes-whatsapp)")
      .build();
  }

  Mono<String> street(BigDecimal lat, BigDecimal lon) {
    var point = new Key(lat.setScale(6, RoundingMode.HALF_UP), lon.setScale(6, RoundingMode.HALF_UP));
    return Mono.defer(() -> cachedLookup(point));
  }

  private synchronized Mono<String> cachedLookup(Key point) {
    long now = System.nanoTime();
    var hit = cache.get(point);
    if (hit != null && now - hit.created() < Duration.ofHours(24).toNanos()) return hit.result();
    if (now - lastRequest < Duration.ofSeconds(1).toNanos())
      return Mono.error(new ApiException(HttpStatus.TOO_MANY_REQUESTS, "ADDRESS_LOOKUP_BUSY", "Espera un momento y vuelve a intentarlo."));
    lastRequest = now;
    var result = client.get().uri(uri -> uri.path("/reverse")
        .queryParam("format", "jsonv2").queryParam("accept-language", "es")
        .queryParam("layer", "address").queryParam("zoom", 18)
        .queryParam("lat", point.lat()).queryParam("lon", point.lon()).build())
      .retrieve().bodyToMono(JsonNode.class).timeout(Duration.ofSeconds(5))
      .flatMap(body -> {
        JsonNode parts = body.path("address");
        String main = first(parts, "road", "pedestrian", "residential", "footway", "path");
        if (main.isEmpty()) return Mono.empty();
        return crossing(point, main).onErrorResume(error -> Mono.empty()).defaultIfEmpty("")
          .map(other -> format(parts, other));
      }).filter(address -> !address.isBlank() && address.length() <= 300)
      .doOnError(error -> { synchronized (this) { cache.remove(point); } })
      .onErrorMap(error -> new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "ADDRESS_LOOKUP_UNAVAILABLE",
        "No se pudo consultar la calle. Puedes escribir la dirección."))
      .cache();
    cache.put(point, new Entry(now, result));
    if (cache.size() > 256) cache.pollFirstEntry();
    return result;
  }

  private Mono<String> crossing(Key point, String main) {
    String query = "[out:json][timeout:8][maxsize:2097152];way(around:110,"
      + point.lat().toPlainString() + "," + point.lon().toPlainString()
      + ")[highway][name];out body geom;";
    return roadsClient.post().uri("/interpreter")
      .contentType(MediaType.APPLICATION_FORM_URLENCODED)
      .body(BodyInserters.fromFormData("data", query))
      .retrieve().bodyToMono(JsonNode.class).timeout(Duration.ofSeconds(10))
      .map(body -> nearestCrossing(body.path("elements"), point, main)).filter(name -> !name.isEmpty());
  }

  /** Solo acepta una intersección real, representada por un nodo compartido entre dos calles. */
  static String nearestCrossing(JsonNode ways, Key point, String main) {
    Map<Long, double[]> mainNodes = new HashMap<>();
    for (JsonNode way : ways) {
      if (!sameStreet(main, way.path("tags").path("name").asText())) continue;
      JsonNode nodes = way.path("nodes"), geometry = way.path("geometry");
      for (int i = 0; i < Math.min(nodes.size(), geometry.size()); i++)
        mainNodes.put(nodes.get(i).asLong(), new double[] {geometry.get(i).path("lat").asDouble(), geometry.get(i).path("lon").asDouble()});
    }
    double nearest = 85;
    String result = "";
    for (JsonNode way : ways) {
      String name = way.path("tags").path("name").asText("").strip();
      String kind = way.path("tags").path("highway").asText("");
      if (name.isEmpty() || sameStreet(main, name) ||
          java.util.Set.of("service", "footway", "path", "steps", "cycleway", "track", "corridor").contains(kind)) continue;
      for (JsonNode node : way.path("nodes")) {
        double[] coordinate = mainNodes.get(node.asLong());
        if (coordinate == null) continue;
        double distance = metres(point, coordinate);
        if (distance < nearest) { nearest = distance; result = name; }
      }
    }
    return result;
  }

  private static boolean sameStreet(String first, String second) {
    return normalizedStreet(first).equals(normalizedStreet(second));
  }

  private static String normalizedStreet(String name) {
    return java.text.Normalizer.normalize(name.toLowerCase(java.util.Locale.ROOT), java.text.Normalizer.Form.NFD)
      .replaceAll("\\p{M}", "").replaceAll("^(calle|avenida|av\\.|av)\\s+", "")
      .replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
  }

  private static double metres(Key point, double[] coordinate) {
    double dy = (coordinate[0] - point.lat().doubleValue()) * 111_195;
    double dx = (coordinate[1] - point.lon().doubleValue()) * 111_195
      * Math.cos(Math.toRadians(point.lat().doubleValue()));
    return Math.hypot(dx, dy);
  }

  private static String format(JsonNode parts, String crossing) {
    String road = first(parts, "road", "pedestrian", "residential", "footway", "path");
    if (road.isEmpty()) return "";
    String number = first(parts, "house_number");
    String city = first(parts, "city", "town", "village", "hamlet", "municipality");
    return road + (number.isEmpty() ? "" : " " + number)
      + (crossing.isEmpty() ? "" : " y " + crossing) + (city.isEmpty() ? "" : ", " + city);
  }

  private static String first(JsonNode parts, String... fields) {
    for (String field : fields) {
      String value = parts.path(field).asText("").strip();
      if (!value.isEmpty() && value.chars().noneMatch(Character::isISOControl)) return value;
    }
    return "";
  }
}
