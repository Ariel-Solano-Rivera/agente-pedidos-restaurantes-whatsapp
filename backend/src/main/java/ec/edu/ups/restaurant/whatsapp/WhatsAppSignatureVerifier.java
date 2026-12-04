package ec.edu.ups.restaurant.whatsapp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

@Component
public class WhatsAppSignatureVerifier {
  private final WhatsAppProperties properties;

  public WhatsAppSignatureVerifier(WhatsAppProperties properties) { this.properties = properties; }

  public boolean verifyToken(String mode, String token) {
    if (!"subscribe".equals(mode) || properties.verifyToken().isBlank() || token == null) return false;
    return MessageDigest.isEqual(properties.verifyToken().getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8));
  }

  public boolean verifySignature(byte[] body, String signatureHeader) {
    if (properties.appSecret().isBlank() || signatureHeader == null || !signatureHeader.startsWith("sha256=")) return false;
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(properties.appSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      byte[] expected = mac.doFinal(body);
      byte[] received = HexFormat.of().parseHex(signatureHeader.substring("sha256=".length()));
      return MessageDigest.isEqual(expected, received);
    } catch (Exception ignored) {
      return false;
    }
  }
}
