package ec.edu.ups.restaurant.agente;

import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.llm")
public record LanguageModelProperties(
    String provider,
    int maxOutputTokens,
    String groqApiKey,
    String groqModel,
    String groqBaseUrl,
    String openaiApiKey,
    String openaiModel,
    String openaiBaseUrl) {

  public LanguageModelProperties {
    provider = provider == null || provider.isBlank() ? "groq" : provider.trim().toLowerCase(Locale.ROOT);
    if (!provider.equals("groq") && !provider.equals("openai")) {
      throw new IllegalArgumentException("app.llm.provider debe ser groq u openai");
    }
    maxOutputTokens = maxOutputTokens < 64 ? 350 : Math.min(maxOutputTokens, 1200);
    groqApiKey = clean(groqApiKey);
    groqModel = defaultValue(groqModel, "qwen/qwen3.8-27b");
    groqBaseUrl = withoutTrailingSlash(defaultValue(groqBaseUrl, "https://api.groq.com/openai/v1"));
    openaiApiKey = clean(openaiApiKey);
    openaiModel = defaultValue(openaiModel, "gpt-6-luna");
    openaiBaseUrl = withoutTrailingSlash(defaultValue(openaiBaseUrl, "https://api.openai.com/v1"));
  }

  public ActiveProvider activeProvider() {
    if (provider.equals("openai")) {
      return new ActiveProvider("OpenAI", "OPENAI_API_KEY", openaiApiKey, openaiModel, openaiBaseUrl);
    }
    return new ActiveProvider("Groq", "GROQ_API_KEY", groqApiKey, groqModel, groqBaseUrl);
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

  public record ActiveProvider(String displayName, String keyVariable, String apiKey, String model, String baseUrl) {}
}
