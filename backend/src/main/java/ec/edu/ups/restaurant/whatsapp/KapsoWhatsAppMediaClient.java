package ec.edu.ups.restaurant.whatsapp;

import com.fasterxml.jackson.databind.JsonNode;
import ec.edu.ups.restaurant.common.ApiException;
import java.net.URI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

/** Resuelve y descarga comprobantes recibidos por el proxy de Kapso. */
@Component
public class KapsoWhatsAppMediaClient {
  private static final Logger log = LoggerFactory.getLogger(KapsoWhatsAppMediaClient.class);
  private static final int MAX_BYTES = 5 * 1024 * 1024;
  private final KapsoProperties properties;
  private final WebClient client;

  public KapsoWhatsAppMediaClient(KapsoProperties properties, WebClient.Builder builder) {
    this.properties = properties;
    this.client = builder.build();
  }

  public Mono<MetaWhatsAppMediaClient.Media> download(String mediaId, String phoneNumberId) {
    // El sandbox puede usar identificadores opacos; solo se admiten segmentos de URL seguros.
    if (mediaId == null || !mediaId.matches("[A-Za-z0-9_-]{1,128}") || !properties.matchesPhone(phoneNumberId)
        || properties.apiKey().isBlank()) return Mono.error(unavailable());
    return client.get().uri(properties.baseUrl() + "/" + properties.apiVersion() + "/" + mediaId + "?phone_number_id=" + phoneNumberId)
      .header("X-API-Key", properties.apiKey()).retrieve().bodyToMono(JsonNode.class)
      .flatMap(metadata -> {
        URI url;
        try {
          String preferred = metadata.path("download_url").asText("");
          url = URI.create(preferred.isBlank() ? metadata.path("url").asText("") : preferred);
        }
        catch (Exception error) { return Mono.error(unavailable()); }
        String host = url.getHost();
        if (!"https".equalsIgnoreCase(url.getScheme()) || host == null || url.getUserInfo() != null
            || !allowedHost(host)) return Mono.error(unavailable());
        String mime = metadata.path("mime_type").asText("");
        var request = client.get().uri(url);
        if (host.equals("kapso.ai") || host.endsWith(".kapso.ai")) request = request.header("X-API-Key", properties.apiKey());
        return request.exchangeToMono(response -> {
          if (!response.statusCode().is2xxSuccessful()) return response.releaseBody().then(Mono.error(unavailable()));
          return DataBufferUtils.join(response.bodyToFlux(org.springframework.core.io.buffer.DataBuffer.class), MAX_BYTES + 1)
            .map(buffer -> {
              try {
                byte[] bytes = new byte[buffer.readableByteCount()];
                buffer.read(bytes);
                return new MetaWhatsAppMediaClient.Media(bytes, mime);
              } finally { DataBufferUtils.release(buffer); }
            });
        });
      })
      .doOnError(error -> log.warn("kapso_media_download_failed reason={}",
        error instanceof org.springframework.web.reactive.function.client.WebClientResponseException response
          ? "http_" + response.getStatusCode().value() : error.getClass().getSimpleName()))
      .onErrorMap(error -> error instanceof ApiException ? error : unavailable());
  }

  private static boolean allowedHost(String host) {
    return host.equals("kapso.ai") || host.endsWith(".kapso.ai") || host.equals("lookaside.fbsbx.com")
      || host.equals("graph.facebook.com") || host.endsWith(".fbcdn.net");
  }

  private static ApiException unavailable() {
    return new ApiException(HttpStatus.BAD_GATEWAY, "WHATSAPP_MEDIA_UNAVAILABLE", "No se pudo obtener el comprobante de WhatsApp.");
  }
}
