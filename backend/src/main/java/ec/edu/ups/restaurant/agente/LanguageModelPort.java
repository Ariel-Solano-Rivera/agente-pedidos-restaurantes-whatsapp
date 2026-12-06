package ec.edu.ups.restaurant.agente;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import reactor.core.publisher.Mono;

public interface LanguageModelPort {
  /**
   * Una vuelta del ciclo con funciones: envía la guía, las funciones y el historial del turno y
   * devuelve texto final o llamadas a funciones. El adaptador traduce al formato del proveedor activo.
   */
  Mono<ModelTurn> next(ModelRequest request);

  /** Petición neutral; el restaurante y la conversación nunca se exponen como argumentos de función. */
  record ModelRequest(String correlationId, String instructions, List<ToolDefinition> tools,
                      List<TranscriptItem> transcript, boolean toolsEnabled) {
    public ModelRequest {
      tools = tools == null ? List.of() : List.copyOf(tools);
      transcript = transcript == null ? List.of() : List.copyOf(transcript);
    }
  }

  /** Esquema JSON estricto: todas las propiedades requeridas, opcionales como tipo con null y sin propiedades adicionales. */
  record ToolDefinition(String name, String description, JsonNode parameters) {}

  sealed interface TranscriptItem permits UserInput, ModelOutput, ToolOutput {}

  /** Texto que el backend arma como entrada del usuario: contexto verificado y mensaje actual. */
  record UserInput(String text) implements TranscriptItem {}

  /** Salida del modelo que debe reenviarse sin cambios en la siguiente vuelta; es opaca fuera del adaptador. */
  record ModelOutput(String provider, List<JsonNode> items) implements TranscriptItem {
    public ModelOutput {
      items = items == null ? List.of() : List.copyOf(items);
    }
  }

  /** Resultado JSON de una función ejecutada por el backend. */
  record ToolOutput(String callId, String name, String output) implements TranscriptItem {}

  record ToolCall(String callId, String name, String arguments) {}

  record TokenUsage(long input, long cachedInput, long output, long reasoning) {
    public static final TokenUsage ZERO = new TokenUsage(0, 0, 0, 0);

    public TokenUsage plus(TokenUsage other) {
      if (other == null) return this;
      return new TokenUsage(input + other.input, cachedInput + other.cachedInput,
          output + other.output, reasoning + other.reasoning);
    }
  }

  /** {@code incomplete} indica que el proveedor cortó la salida por el límite de tokens. */
  record ModelTurn(String text, List<ToolCall> calls, ModelOutput replay, TokenUsage usage, boolean incomplete) {
    public ModelTurn {
      text = text == null ? "" : text.trim();
      calls = calls == null ? List.of() : List.copyOf(calls);
      usage = usage == null ? TokenUsage.ZERO : usage;
    }
  }

  /** Hecho del menú recuperado por `menu-rag`, aislado por restaurante. */
  record MenuFact(String name, String category, String description, String ingredients, String variants, String extras, String removableIngredients, boolean available) {}
}
