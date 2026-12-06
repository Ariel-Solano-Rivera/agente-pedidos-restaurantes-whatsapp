package ec.edu.ups.restaurant.agente;

import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Proveedor de IA. Las claves solo llegan desde el entorno. {@code temperature} es opcional: si queda vacía no se
 * envía, porque la documentación de gpt-6-luna no indica que la admita.
 */
@ConfigurationProperties("app.llm")
public record LanguageModelProperties(
    String provider,
    int maxOutputTokens,
    String reasoningEffort,
    Double temperature,
    String groqApiKey,
    String groqModel,
    String groqBaseUrl,
    String openaiApiKey,
    String openaiModel,
    String openaiBaseUrl) {

  public static final int DEFAULT_MAX_OUTPUT_TOKENS = 1200;
  public static final int MAX_OUTPUT_TOKENS_CAP = 4096;

  public LanguageModelProperties {
    provider = provider == null || provider.isBlank() ? "openai" : provider.trim().toLowerCase(Locale.ROOT);
    if (!provider.equals("groq") && !provider.equals("openai")) {
      throw new IllegalArgumentException("app.llm.provider debe ser groq u openai");
    }
    maxOutputTokens = maxOutputTokens < 64 ? DEFAULT_MAX_OUTPUT_TOKENS : Math.min(maxOutputTokens, MAX_OUTPUT_TOKENS_CAP);
    reasoningEffort = reasoningEffort == null ? "" : reasoningEffort.trim().toLowerCase(Locale.ROOT);
    if (temperature != null && (temperature < 0 || temperature > 2)) {
      throw new IllegalArgumentException("app.llm.temperature debe estar entre 0 y 2");
    }
    groqApiKey = clean(groqApiKey);
    groqModel = defaultValue(groqModel, "openai/gpt-oss-120b");
    groqBaseUrl = withoutTrailingSlash(defaultValue(groqBaseUrl, "https://api.groq.com/openai/v1"));
    openaiApiKey = clean(openaiApiKey);
    openaiModel = defaultValue(openaiModel, "gpt-6-luna");
    openaiBaseUrl = withoutTrailingSlash(defaultValue(openaiBaseUrl, "https://api.openai.com/v1"));
  }

  public ActiveProvider activeProvider() {
    if (provider.equals("openai")) {
      return new ActiveProvider("openai", "OpenAI", "OPENAI_API_KEY", openaiApiKey, openaiModel, openaiBaseUrl);
    }
    return new ActiveProvider("groq", "Groq", "GROQ_API_KEY", groqApiKey, groqModel, groqBaseUrl);
  }

  private static String clean(String value) {
    return value == null ? "" : value.trim();
  }

  private static String defaultValue(String value, String fallback) {
    return value == null || value.isBlank() ? fallback : value.trim();
  }

  private static String withoutTrailingSlash(String value) {
    return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
  }

  public record ActiveProvider(String id, String displayName, String keyVariable, String apiKey, String model, String baseUrl) {}
}
