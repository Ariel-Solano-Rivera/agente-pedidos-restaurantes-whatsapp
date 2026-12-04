package ec.edu.ups.restaurant.whatsapp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

class WhatsAppSignatureVerifierTest {
  private static final String SECRET = "secret-for-test";
  private final WhatsAppSignatureVerifier verifier = new WhatsAppSignatureVerifier(
    new WhatsAppProperties("verify-me", SECRET, "", "", "", "", "v23.0", "https://graph.facebook.com"));

  @Test
  void verificationRequiresExactModeAndToken() {
    assertThat(verifier.verifyToken("subscribe", "verify-me")).isTrue();
    assertThat(verifier.verifyToken("subscribe", "wrong")).isFalse();
    assertThat(verifier.verifyToken("unsubscribe", "verify-me")).isFalse();
  }

  @Test
  void signatureUsesTheUnmodifiedBody() throws Exception {
    byte[] body = "{\"message\":\"hola\"}".getBytes(StandardCharsets.UTF_8);
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    String signature = "sha256=" + HexFormat.of().formatHex(mac.doFinal(body));

    assertThat(verifier.verifySignature(body, signature)).isTrue();
    assertThat(verifier.verifySignature("{}".getBytes(StandardCharsets.UTF_8), signature)).isFalse();
    assertThat(verifier.verifySignature(body, "sha256=not-hex")).isFalse();
  }
}
