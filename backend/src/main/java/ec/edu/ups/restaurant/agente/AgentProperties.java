package ec.edu.ups.restaurant.agente;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Límites del ciclo con funciones por mensaje del cliente. */
@ConfigurationProperties("app.agent")
public record AgentProperties(int maxRounds, int maxToolCalls) {
  public AgentProperties {
    maxRounds = maxRounds < 1 ? 6 : Math.min(maxRounds, 10);
    maxToolCalls = maxToolCalls < 1 ? 8 : Math.min(maxToolCalls, 20);
  }
}
