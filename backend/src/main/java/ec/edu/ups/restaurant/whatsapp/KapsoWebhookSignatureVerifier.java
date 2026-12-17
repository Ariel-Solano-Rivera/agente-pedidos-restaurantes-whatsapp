package ec.edu.ups.restaurant.whatsapp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/** Kapso firma los bytes originales con HMAC-SHA256 hexadecimal, sin prefijo sha256=. */
@Component
public class KapsoWebhookSignatureVerifier {
  private final KapsoProperties properties;

  public KapsoWebhookSignatureVerifier(KapsoProperties properties) { this.properties = properties; }

  public boolean verify(byte[] body, String signature) {
    if (body == null || properties.webhookSecret().isBlank() || signature == null || !signature.matches("[0-9a-fA-F]{64}"))
      return false;
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(properties.webhookSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      return MessageDigest.isEqual(mac.doFinal(body), HexFormat.of().parseHex(signature));
    } catch (Exception ignored) {
      return false;
    }
  }
}
