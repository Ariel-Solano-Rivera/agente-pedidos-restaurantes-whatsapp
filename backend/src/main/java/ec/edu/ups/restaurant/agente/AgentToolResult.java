package ec.edu.ups.restaurant.agente;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Map;

/**
 * Resultado uniforme de una función del agente: solo datos verificados por el backend, nunca frases para el cliente.
 * Se serializa como {@code {"ok","codigo","datos","errores"}}.
 */
public record AgentToolResult(boolean ok, String codigo, Map<String, Object> datos, List<ToolError> errores) {
  public AgentToolResult {
    datos = datos == null ? Map.of() : datos;
    errores = errores == null ? List.of() : List.copyOf(errores);
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record ToolError(String codigo, Integer item, String campo, String valor, List<String> candidatos) {
    public static ToolError of(String code) {
      return new ToolError(code, null, null, null, null);
    }
  }

  public static AgentToolResult success(String code, Map<String, Object> data) {
    return new AgentToolResult(true, code, data, List.of());
  }

  public static AgentToolResult failure(String code, Map<String, Object> data, List<ToolError> errors) {
    return new AgentToolResult(false, code, data, errors == null || errors.isEmpty() ? List.of(ToolError.of(code)) : errors);
  }
}
