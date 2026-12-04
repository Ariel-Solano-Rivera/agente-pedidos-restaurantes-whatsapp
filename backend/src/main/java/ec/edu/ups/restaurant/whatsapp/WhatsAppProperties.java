package ec.edu.ups.restaurant.whatsapp;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.whatsapp")
public record WhatsAppProperties(
    String verifyToken,
    String appSecret,
    String accessToken,
    String phoneNumberId,
    String businessAccountId,
    String restaurantId,
    String graphApiVersion,
    String graphBaseUrl) {

  public WhatsAppProperties {
    verifyToken = safe(verifyToken);
    appSecret = safe(appSecret);
    accessToken = safe(accessToken);
    phoneNumberId = safe(phoneNumberId);
    businessAccountId = safe(businessAccountId);
    restaurantId = safe(restaurantId);
    graphApiVersion = blankDefault(graphApiVersion, "v23.0");
    graphBaseUrl = blankDefault(graphBaseUrl, "https://graph.facebook.com");
  }

  private static String safe(String value) { return value == null ? "" : value.trim(); }
  private static String blankDefault(String value, String fallback) { return value == null || value.isBlank() ? fallback : value.trim(); }
}
