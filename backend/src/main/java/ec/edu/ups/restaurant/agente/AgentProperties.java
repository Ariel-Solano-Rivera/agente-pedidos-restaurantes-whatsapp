package ec.edu.ups.restaurant.agente;

import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Límites del ciclo con funciones por mensaje del cliente. {@code mode} es temporal: {@code tools} usa el ciclo con
 * funciones y {@code legacy} el orquestador anterior, solo mientras se migran sus pruebas.
 */
@ConfigurationProperties("app.agent")
public record AgentProperties(int maxRounds, int maxToolCalls, String mode) {
  public AgentProperties {
    maxRounds = maxRounds < 1 ? 6 : Math.min(maxRounds, 10);
    maxToolCalls = maxToolCalls < 1 ? 8 : Math.min(maxToolCalls, 20);
    mode = mode == null || mode.isBlank() ? "tools" : mode.trim().toLowerCase(Locale.ROOT);
    if (!mode.equals("tools") && !mode.equals("legacy")) throw new IllegalArgumentException("app.agent.mode debe ser tools o legacy");
  }

  public boolean legacy() {
    return "legacy".equals(mode);
  }
}
