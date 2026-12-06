package ec.edu.ups.restaurant.agente;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import reactor.core.publisher.Mono;

public interface LanguageModelPort {
  Mono<String> reply(AgentContext context);
  Mono<IntentDecision> interpret(IntentContext context);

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

  record IntentContext(String currentMessage, List<String> recentMessages, List<String> catalog,
                       List<String> cartItems, String cartStep, String fulfillmentMode) {}
  record IntentItem(String dish, int quantity, List<String> removedIngredients) {}
  record IntentAction(String action, List<IntentItem> items, String targetDish,
                      String mode, String name, String address, String reference, String hour) {}
  record IntentDecision(String action, List<IntentItem> items, String targetDish,
                        String mode, String name, String address, String reference, String hour,
                        List<IntentAction> actions) {
    public IntentDecision(String action, List<IntentItem> items, String targetDish,
        String mode, String name, String address, String reference, String hour) {
      this(action, items, targetDish, mode, name, address, reference, hour, List.of());
    }
  }

  record AgentContext(
      String restaurantName,
      String customerName,
      String currentMessage,
      List<String> recentMessages,
      List<MenuFact> menuFacts,
      String operationContext,
      ToolResult toolResult) {
    public AgentContext(String restaurantName, String customerName, String currentMessage,
        List<String> recentMessages, List<MenuFact> menuFacts, String operationContext) {
      this(restaurantName, customerName, currentMessage, recentMessages, menuFacts, operationContext, null);
    }
  }

  /** Datos de una operación verificada; nunca contiene una respuesta redactada para el cliente. */
  record ToolResult(String type, Map<String, Object> data) {}

  record MenuFact(String name, String category, String description, String ingredients, String variants, String extras, String removableIngredients, boolean available) {}
}
