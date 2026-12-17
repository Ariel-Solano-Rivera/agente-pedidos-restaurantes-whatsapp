package ec.edu.ups.restaurant.whatsapp;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Configuración independiente para el número de prueba de Kapso. */
@ConfigurationProperties("app.kapso")
public record KapsoProperties(String apiKey, String webhookSecret, String phoneNumberId,
                              String restaurantId, String apiVersion, String baseUrl) {
  public KapsoProperties {
    apiKey = safe(apiKey);
    webhookSecret = safe(webhookSecret);
    phoneNumberId = safe(phoneNumberId);
    restaurantId = safe(restaurantId);
    apiVersion = safe(apiVersion).isBlank() ? "v24.0" : safe(apiVersion);
    baseUrl = safe(baseUrl).isBlank() ? "https://api.kapso.ai/meta/whatsapp" : safe(baseUrl);
  }

  public boolean matchesPhone(String incomingPhoneId) {
    return !phoneNumberId.isBlank() && phoneNumberId.equals(incomingPhoneId);
  }

  private static String safe(String value) { return value == null ? "" : value.trim(); }
}
