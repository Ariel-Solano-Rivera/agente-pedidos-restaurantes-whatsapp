package ec.edu.ups.restaurant.whatsapp;

import com.fasterxml.jackson.databind.JsonNode;
import ec.edu.ups.restaurant.common.ApiException;
import java.net.URI;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

@Component
public class MetaWhatsAppMediaClient {
  public record Media(byte[] content, String mimeType) {}
  private static final int MAX_BYTES = 5 * 1024 * 1024;
  private final WhatsAppProperties properties;
  private final WebClient client;

  public MetaWhatsAppMediaClient(WhatsAppProperties properties, WebClient.Builder builder) {
    this.properties = properties;
    this.client = builder.build();
  }

  public Mono<Media> download(String mediaId, String phoneNumberId) {
    if (mediaId == null || !mediaId.matches("[0-9]{1,40}") || phoneNumberId == null
        || !phoneNumberId.matches("[0-9]{1,40}") || properties.accessToken().isBlank())
      return Mono.error(invalid());
    return client.get().uri(properties.graphBaseUrl() + "/" + properties.graphApiVersion() + "/" + mediaId + "?phone_number_id=" + phoneNumberId)
      .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.accessToken())
      .retrieve().bodyToMono(JsonNode.class)
      .flatMap(metadata -> {
        URI uri;
        try { uri = URI.create(metadata.path("url").asText("")); }
        catch (Exception error) { return Mono.error(invalid()); }
        String host = uri.getHost();
        if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null ||
            !(host.equals("lookaside.fbsbx.com") || host.equals("graph.facebook.com") || host.endsWith(".fbcdn.net")))
          return Mono.error(invalid());
        String mime = metadata.path("mime_type").asText("");
        return client.get().uri(uri).header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.accessToken())
          .exchangeToMono(response -> {
            if (!response.statusCode().is2xxSuccessful()) return response.releaseBody().then(Mono.error(invalid()));
            return DataBufferUtils.join(response.bodyToFlux(org.springframework.core.io.buffer.DataBuffer.class), MAX_BYTES + 1)
              .map(buffer -> {
                try {
                  byte[] bytes = new byte[buffer.readableByteCount()];
                  buffer.read(bytes);
                  return new Media(bytes, mime);
                } finally { DataBufferUtils.release(buffer); }
              });
          });
      });
  }

  private static ApiException invalid() {
    return new ApiException(HttpStatus.BAD_GATEWAY, "WHATSAPP_MEDIA_UNAVAILABLE", "No se pudo obtener el comprobante de WhatsApp.");
  }
}
