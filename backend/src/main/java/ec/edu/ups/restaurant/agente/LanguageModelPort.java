package ec.edu.ups.restaurant.agente;

import java.util.List;
import java.util.Map;
import reactor.core.publisher.Mono;

public interface LanguageModelPort {
  Mono<String> reply(AgentContext context);
  Mono<IntentDecision> interpret(IntentContext context);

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
