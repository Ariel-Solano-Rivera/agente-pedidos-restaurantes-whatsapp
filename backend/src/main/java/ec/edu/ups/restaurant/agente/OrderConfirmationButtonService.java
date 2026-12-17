package ec.edu.ups.restaurant.agente;

import java.util.UUID;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/** Valida la pulsación contra el resumen persistido antes de llamar a la confirmación normal. */
@Service
public class OrderConfirmationButtonService {
  private static final String PREFIX = "CONFIRM_ORDER:";
  private static final String BUTTON_HINT = "Para confirmar, pulsa el botón «Confirmar pedido» de este mensaje.\n\n";
  private final ConversationCartService carts;
  private final AgentToolExecutor tools;

  public OrderConfirmationButtonService(ConversationCartService carts, AgentToolExecutor tools) {
    this.carts = carts;
    this.tools = tools;
  }

  public static String actionId(UUID summaryMessageId) { return PREFIX + summaryMessageId; }

  /** Se añade únicamente al resumen que realmente mostrará el botón. */
  public static String withButtonHint(String summary) { return BUTTON_HINT + summary; }

  public static boolean isConfirmationAction(String actionId) {
    return actionId != null && actionId.startsWith(PREFIX);
  }

  public static UUID summaryId(String actionId) {
    if (!isConfirmationAction(actionId)) return null;
    try { return UUID.fromString(actionId.substring(PREFIX.length())); }
    catch (IllegalArgumentException invalid) { return null; }
  }

  public Mono<String> confirm(UUID restaurantId, UUID conversationId, UUID customerMessageId, UUID summaryMessageId) {
    if (summaryMessageId == null) return Mono.just(stale());
    return carts.currentSummaryMessageId(restaurantId, conversationId)
      .filter(summaryMessageId::equals)
      .flatMap(ignored -> tools.execute(new AgentToolExecutor.ToolContext(restaurantId, conversationId,
          customerMessageId, UUID.randomUUID(), "confirmo"), "confirmar_pedido", "{}"))
      .map(execution -> response(execution.result()))
      .switchIfEmpty(Mono.just(stale()));
  }

  private static String response(AgentToolResult result) {
    String code = result.codigo();
    if ("PEDIDO_CREADO".equals(code)) return "Recibimos tu pedido " + result.datos().get("pedido")
      + ". Está pendiente de aceptación del restaurante. Te avisaremos cuando lo revisen.";
    if ("YA_CONFIRMADO".equals(code)) return "Tu pedido " + result.datos().get("pedido")
      + " ya estaba registrado. Puedes consultar su estado por este chat.";
    if ("FUERA_DE_HORARIO".equals(code)) return "Ahora estamos fuera del horario de atención y no podemos tomar pedidos. Puedo darte información del menú y los horarios.";
    if ("TRANSFER_ACCOUNT_REQUIRED".equals(code)) return "Por ahora no puedo registrar entregas a domicilio porque faltan los datos de transferencia del restaurante. Una persona del equipo puede ayudarte.";
    if ("NO_DISPONIBLE".equals(code)) return "Uno de los productos ya no está disponible. Pídeme revisar el carrito antes de confirmar.";
    return stale();
  }

  private static String stale() {
    return "Este resumen ya no está vigente. Pídeme el resumen actualizado antes de confirmar el pedido.";
  }
}
