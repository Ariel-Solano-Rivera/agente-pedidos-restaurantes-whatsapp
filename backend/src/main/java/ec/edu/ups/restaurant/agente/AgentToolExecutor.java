package ec.edu.ups.restaurant.agente;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ec.edu.ups.restaurant.agente.AgentToolResult.ToolError;
import ec.edu.ups.restaurant.agente.ConversationCartService.AddItem;
import ec.edu.ups.restaurant.agente.ConversationCartService.Cart;
import ec.edu.ups.restaurant.agente.ConversationCartService.CartItem;
import ec.edu.ups.restaurant.agente.ConversationCartService.CatalogDish;
import ec.edu.ups.restaurant.agente.ConversationCartService.CatalogOption;
import ec.edu.ups.restaurant.agente.ConversationCartService.CatalogVariant;
import ec.edu.ups.restaurant.agente.ConversationCartService.FulfillmentInput;
import ec.edu.ups.restaurant.common.ApiException;
import ec.edu.ups.restaurant.menurag.MenuRagService;
import ec.edu.ups.restaurant.pedidos.OrderReportingService;
import ec.edu.ups.restaurant.pagos.PaymentWorkflowService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * Valida y ejecuta las funciones que pide el modelo. Resuelve nombres contra el catálogo vigente del restaurante,
 * delega en {@link ConversationCartService} y devuelve solo datos. El restaurante y la conversación vienen del
 * contexto del backend, nunca de los argumentos.
 */
@Service
public class AgentToolExecutor {
  private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("HH:mm");
  private static final Set<String> GENERAL = Set.of("menu", "carta", "opcion", "plato", "comida", "que", "tienen", "tiene", "hay",
      "venden", "vende", "recomienda", "recomendacion", "todo", "disponible", "hoy", "algo", "rico", "almorzar", "almuerzo");
  private static final Set<String> STOPWORDS = Set.of("de", "del", "la", "el", "los", "las", "con", "sin", "un", "una", "y", "para", "al", "en", "extra");
  private static final Set<String> ORDER_MUTATIONS = Set.of("agregar_unidades", "reemplazar_carrito", "editar_unidad",
      "quitar_unidades", "registrar_entrega", "confirmar_pedido");

  /** Identidad resuelta por el canal: nunca proviene del modelo. */
  public record ToolContext(UUID restaurantId, UUID conversationId, UUID messageId, UUID correlationId, String customerText) {}

  /**
   * {@code summaryFingerprint} se informa cuando el resultado contiene un resumen completo; el ciclo lo marca como
   * mostrado si la respuesta final incluye el total. {@code handoff} detiene el ciclo.
   */
  public record ToolExecution(AgentToolResult result, String summaryFingerprint, boolean handoff) {
    static ToolExecution of(AgentToolResult result) {
      return new ToolExecution(result, null, false);
    }
  }

  private final ConversationCartService carts;
  private final MenuRagService menu;
  private final ConversationResponseService responses;
  private final OrderReportingService orders;
  private final PaymentWorkflowService payments;
  private final ObjectMapper mapper = new ObjectMapper();

  public AgentToolExecutor(ConversationCartService carts, MenuRagService menu, ConversationResponseService responses,
                           OrderReportingService orders, PaymentWorkflowService payments) {
    this.carts = carts;
    this.menu = menu;
    this.responses = responses;
    this.orders = orders;
    this.payments = payments;
  }

  public Mono<ToolExecution> execute(ToolContext context, String name, String arguments) {
    return Mono.defer(() -> {
      JsonNode args = parse(arguments);
      if (!ORDER_MUTATIONS.contains(name)) return dispatch(context, name, args);
      return carts.operationalState(context.restaurantId()).flatMap(state -> state.withinOpeningHoursNow()
          ? dispatch(context, name, args)
          : Mono.just(ToolExecution.of(AgentToolResult.failure("FUERA_DE_HORARIO", compact(
              "hora_local", state.now().format(HOUR), "horarios", state.openingHours(),
              "pedidos_disponibles_ahora", false), List.of()))));
    })
        .onErrorResume(InvalidArguments.class, invalid -> Mono.just(ToolExecution.of(AgentToolResult.failure("ARGUMENTOS_INVALIDOS",
            Map.of(), List.of(new ToolError("ARGUMENTOS_INVALIDOS", null, invalid.field, null, null))))))
        .onErrorResume(ApiException.class, error -> Mono.just(ToolExecution.of(AgentToolResult.failure(code(error.code()), Map.of(), List.of()))));
  }

  private Mono<ToolExecution> dispatch(ToolContext context, String name, JsonNode args) {
    return switch (name == null ? "" : name) {
      case "buscar_menu" -> searchMenu(context, text(args, "consulta"));
      case "ver_plato" -> dish(context, text(args, "plato"));
      case "ver_carrito" -> carts.cart(context.restaurantId(), context.conversationId())
          .flatMap(cart -> withView(context, cart, view -> AgentToolResult.success("OK", Map.of("carrito", view))));
      case "agregar_unidades" -> addUnits(context, array(args, "items"), false);
      case "reemplazar_carrito" -> addUnits(context, array(args, "items"), true);
      case "editar_unidad" -> editUnit(context, integer(args, "unidad"), strings(args, "agregar_extras"),
          strings(args, "quitar_extras"), strings(args, "sin"), strings(args, "restaurar"),
          strings(args, "agregar_instrucciones"), strings(args, "quitar_instrucciones"));
      case "quitar_unidades" -> removeUnits(context, integers(args, "unidades"));
      case "registrar_entrega" -> registerFulfillment(context, nullable(args, "modalidad"), nullable(args, "nombre"),
          nullable(args, "direccion"), nullable(args, "referencia"), nullable(args, "hora_retiro"));
      case "preparar_resumen" -> summary(context);
      case "confirmar_pedido" -> confirm(context);
      case "derivar_a_persona" -> handoff(context, text(args, "motivo"));
      case "estado_operativo" -> operationalState(context);
      case "estado_pedido" -> orderStatus(context);
      case "consultar_pago" -> payments.current(context.restaurantId(), context.conversationId(), nullable(args, "pedido"), nullable(args, "banco"))
          .map(state -> ToolExecution.of(AgentToolResult.success("OK", Map.of("pago", state))));
      case "elegir_pago" -> payments.choose(context.restaurantId(), context.conversationId(), nullable(args, "pedido"), text(args, "medio"))
          .map(state -> ToolExecution.of(AgentToolResult.success("PAGO_ELEGIDO", Map.of("pago", state))));
      case "avisar_pago" -> payments.notice(context.restaurantId(), context.conversationId(), nullable(args, "pedido"), context.messageId())
          .map(state -> ToolExecution.of(AgentToolResult.success(state.status().equals("PENDING_VERIFICATION") ? "PAGO_POR_VERIFICAR" : "COMPROBANTE_PENDIENTE", Map.of("pago", state))));
      default -> Mono.just(ToolExecution.of(AgentToolResult.failure("FUNCION_DESCONOCIDA", Map.of(), List.of())));
    };
  }

  private Mono<ToolExecution> searchMenu(ToolContext context, String query) {
    List<String> words = tokens(normalize(query));
    boolean general = words.stream().allMatch(GENERAL::contains);
    return menu.search(context.restaurantId(), query).flatMap(facts -> {
      if (!facts.isEmpty()) {
        List<Map<String, Object>> dishes = facts.stream().limit(8).map(fact -> compact(
            "nombre", fact.name(), "categoria", fact.category(), "descripcion", fact.description(), "ingredientes", fact.ingredients(),
            "ingredientes_registrados", fact.ingredients() != null && !fact.ingredients().isBlank(),
            "variantes", fact.variants(), "extras", fact.extras(), "retirables", fact.removableIngredients(), "disponible", fact.available())).toList();
        // La búsqueda textual devuelve el menú general cuando nada coincide: se informa para no inventar el plato pedido.
        boolean matched = general || facts.stream().anyMatch(fact -> {
          String text = normalize(String.join(" ", fact.name(), String.valueOf(fact.category()), String.valueOf(fact.description()),
              String.valueOf(fact.ingredients()), String.valueOf(fact.extras())));
          return words.stream().anyMatch(text::contains);
        });
        return Mono.just(ToolExecution.of(matched ? AgentToolResult.success("OK", Map.of("platos", dishes))
            : AgentToolResult.success("SIN_COINCIDENCIAS", Map.of("menu_disponible", dishes))));
      }
      return carts.catalog(context.restaurantId()).map(catalog -> ToolExecution.of(AgentToolResult.success("SIN_COINCIDENCIAS",
          Map.of("menu_disponible", catalog.stream().filter(AgentToolExecutor::sellable).map(AgentToolExecutor::brief).toList()))));
    });
  }

  private Mono<ToolExecution> dish(ToolContext context, String requested) {
    return carts.catalog(context.restaurantId()).flatMap(catalog -> {
      Match<CatalogDish> match = match(requested, catalog, CatalogDish::name);
      if (match.found() == null) return Mono.just(ToolExecution.of(dishNotFound(match, requested, null, catalog)));
      CatalogDish dish = match.found();
      return menu.search(context.restaurantId(), dish.name()).map(facts -> {
        var fact = facts.stream().filter(item -> item.name().equals(dish.name())).findFirst().orElse(null);
        Map<String, Object> data = compact(
            "nombre", dish.name(),
            "categoria", fact == null ? null : fact.category(),
            "descripcion", dish.description(),
            "ingredientes", dish.informationalIngredients(),
            "ingredientes_registrados", dish.informationalIngredients() != null && !dish.informationalIngredients().isBlank(),
            "variantes", dish.variants().stream().map(variant -> compact("nombre", variant.name(), "precio", money(variant.price()),
                "disponible", variant.available())).toList(),
            "extras", dish.extras().stream().map(extra -> compact("nombre", extra.name(), "recargo", money(extra.surcharge()))).toList(),
            "retirables", dish.removableIngredients().stream().map(CatalogOption::name).toList(),
            "indicaciones", names(dish.instructions()),
            "disponible", sellable(dish));
        return ToolExecution.of(AgentToolResult.success("OK", Map.of("plato", data)));
      });
    });
  }

  private Mono<ToolExecution> addUnits(ToolContext context, JsonNode items, boolean replace) {
    if (items.isEmpty()) throw new InvalidArguments("items");
    return Mono.zip(carts.catalog(context.restaurantId()), carts.cart(context.restaurantId(), context.conversationId())).flatMap(values -> {
      Cart before = values.getT2();
      Resolved resolved = resolve(values.getT1(), items);
      if (!resolved.errors().isEmpty()) {
        return Mono.just(ToolExecution.of(AgentToolResult.failure(resolved.errors().getFirst().codigo(), Map.of(), resolved.errors())));
      }
      boolean submitted = "SUBMITTED".equals(before.status());
      // Un pedido ya enviado no se modifica: agregar platos después de enviarlo abre un pedido nuevo en la misma conversación.
      Mono<java.util.Optional<UUID>> restart = submitted
          ? carts.startNextOrder(context.restaurantId(), context.conversationId()).map(java.util.Optional::of).defaultIfEmpty(java.util.Optional.empty())
          : Mono.just(java.util.Optional.empty());
      int previousMax = replace || submitted ? 0 : before.items().stream().mapToInt(CartItem::unitNumber).max().orElse(0);
      return restart.flatMap(previous -> {
        Mono<Cart> change = replace ? carts.replaceUnits(context.restaurantId(), context.conversationId(), resolved.items())
            : carts.addUnits(context.restaurantId(), context.conversationId(), resolved.items());
        return change.flatMap(after -> {
          List<Map<String, Object>> notices = new ArrayList<>(resolved.notices());
          previous.ifPresent(order -> notices.add(notice("PEDIDO_ANTERIOR_ENVIADO", null, orderCode(order))));
          List<Integer> added = after.items().stream().map(CartItem::unitNumber).filter(number -> number > previousMax).toList();
          return withView(context, after, view -> {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("carrito", view);
            data.put(replace ? "unidades_nuevas" : "unidades_agregadas", added);
            if (!notices.isEmpty()) data.put("avisos", notices);
            return AgentToolResult.success("OK", data);
          });
        });
      });
    });
  }

  private Mono<ToolExecution> editUnit(ToolContext context, int unit, List<String> addExtras, List<String> dropExtras,
      List<String> without, List<String> restore, List<String> addInstructions, List<String> dropInstructions) {
    return Mono.zip(carts.catalog(context.restaurantId()), carts.cart(context.restaurantId(), context.conversationId())).flatMap(values -> {
      Cart cart = values.getT2();
      if ("SUBMITTED".equals(cart.status())) return Mono.just(ToolExecution.of(AgentToolResult.failure("CARRITO_ENVIADO", Map.of(), List.of())));
      CartItem item = cart.items().stream().filter(candidate -> candidate.unitNumber() == unit).findFirst().orElse(null);
      if (item == null) return Mono.just(ToolExecution.of(unitNotFound(cart, unit)));
      CatalogDish dish = values.getT1().stream().filter(candidate -> candidate.variants().stream()
          .anyMatch(variant -> variant.id().equals(item.variantId()))).findFirst().orElse(null);
      if (dish == null) return Mono.just(ToolExecution.of(AgentToolResult.failure("NO_DISPONIBLE", Map.of(), List.of())));
      Set<String> hasExtras = new java.util.HashSet<>();
      Set<String> removedNow = new java.util.HashSet<>();
      Set<String> instructionsNow = new java.util.HashSet<>();
      item.options().forEach(option -> {
        if ("EXTRA".equals(option.type())) hasExtras.add(normalize(option.name()));
        if ("REMOVED_INGREDIENT".equals(option.type())) removedNow.add(normalize(option.name()));
        if ("INSTRUCTION".equals(option.type())) instructionsNow.add(normalize(option.name()));
      });
      List<ToolError> errors = new ArrayList<>();
      List<Map<String, Object>> notices = new ArrayList<>();
      List<UUID> addExtraIds = new ArrayList<>();
      List<UUID> addRemovedIds = new ArrayList<>();
      List<UUID> addInstructionIds = new ArrayList<>();
      List<UUID> dropIds = new ArrayList<>();
      for (String name : addExtras) {
        CatalogOption extra = match(name, dish.extras(), CatalogOption::name).found();
        if (extra == null) errors.add(new ToolError("OPCION_NO_PERMITIDA", null, "agregar_extras", name, names(dish.extras())));
        else if (!hasExtras.contains(normalize(extra.name()))) addExtraIds.add(extra.id());
      }
      for (String name : dropExtras) {
        CatalogOption extra = match(name, dish.extras(), CatalogOption::name).found();
        if (extra == null) errors.add(new ToolError("OPCION_NO_PERMITIDA", null, "quitar_extras", name, names(dish.extras())));
        else if (hasExtras.contains(normalize(extra.name()))) dropIds.add(extra.id());
        else notices.add(notice("EXTRA_NO_INCLUIDO", null, extra.name()));
      }
      for (String name : without) {
        CatalogOption removable = match(name, dish.removableIngredients(), CatalogOption::name).found();
        CatalogOption extra = removable == null ? match(name, dish.extras(), CatalogOption::name).found() : null;
        if (removable != null) {
          if (!removedNow.contains(normalize(removable.name()))) addRemovedIds.add(removable.id());
        } else if (extra != null) {
          if (hasExtras.contains(normalize(extra.name()))) dropIds.add(extra.id());
          else notices.add(notice("EXTRA_NO_INCLUIDO", null, extra.name()));
        } else {
          errors.add(new ToolError("OPCION_NO_PERMITIDA", null, "sin", name, names(dish.removableIngredients())));
        }
      }
      for (String name : restore) {
        CatalogOption removable = match(name, dish.removableIngredients(), CatalogOption::name).found();
        if (removable == null) errors.add(new ToolError("OPCION_NO_PERMITIDA", null, "restaurar", name, names(dish.removableIngredients())));
        else if (removedNow.contains(normalize(removable.name()))) dropIds.add(removable.id());
      }
      for (String name : addInstructions) {
        CatalogOption instruction = match(name, dish.instructions(), CatalogOption::name).found();
        if (instruction == null) errors.add(new ToolError("OPCION_NO_PERMITIDA", null, "agregar_instrucciones", name, names(dish.instructions())));
        else if (!instructionsNow.contains(normalize(instruction.name()))) addInstructionIds.add(instruction.id());
      }
      for (String name : dropInstructions) {
        CatalogOption instruction = match(name, dish.instructions(), CatalogOption::name).found();
        if (instruction != null && instructionsNow.contains(normalize(instruction.name()))) dropIds.add(instruction.id());
      }
      if (!errors.isEmpty()) return Mono.just(ToolExecution.of(AgentToolResult.failure(errors.getFirst().codigo(), Map.of(), errors)));
      if (addExtraIds.isEmpty() && addRemovedIds.isEmpty() && addInstructionIds.isEmpty() && dropIds.isEmpty()) {
        return withView(context, cart, view -> AgentToolResult.success("SIN_CAMBIOS", data(view, notices)));
      }
      return carts.editUnit(context.restaurantId(), context.conversationId(), unit, addExtraIds, addRemovedIds, addInstructionIds, dropIds)
          .flatMap(after -> withView(context, after, view -> AgentToolResult.success("OK", data(view, notices))));
    });
  }

  private Mono<ToolExecution> removeUnits(ToolContext context, List<Integer> units) {
    if (units.isEmpty()) throw new InvalidArguments("unidades");
    return carts.cart(context.restaurantId(), context.conversationId()).flatMap(cart -> {
      if ("SUBMITTED".equals(cart.status())) return Mono.just(ToolExecution.of(AgentToolResult.failure("CARRITO_ENVIADO", Map.of(), List.of())));
      List<Integer> present = cart.items().stream().map(CartItem::unitNumber).toList();
      Integer missing = units.stream().filter(unit -> !present.contains(unit)).findFirst().orElse(null);
      if (missing != null) return Mono.just(ToolExecution.of(unitNotFound(cart, missing)));
      return carts.removeUnits(context.restaurantId(), context.conversationId(), units)
          .flatMap(after -> withView(context, after, view -> AgentToolResult.success("OK", Map.of("carrito", view, "unidades_quitadas", units))));
    });
  }

  private Mono<ToolExecution> registerFulfillment(ToolContext context, String mode, String name, String address, String reference, String hour) {
    String normalizedMode = mode == null ? null : switch (normalize(mode)) {
      case "retiro", "retirar", "pickup", "recoger" -> "PICKUP";
      case "entrega", "domicilio", "a domicilio", "delivery", "envio" -> "DELIVERY";
      default -> "INVALIDA";
    };
    if ("INVALIDA".equals(normalizedMode)) {
      return Mono.just(ToolExecution.of(AgentToolResult.failure("MODALIDAD_INVALIDA", Map.of(),
          List.of(new ToolError("MODALIDAD_INVALIDA", null, "modalidad", mode, List.of("RETIRO", "ENTREGA"))))));
    }
    return carts.registerFulfillment(context.restaurantId(), context.conversationId(), new FulfillmentInput(normalizedMode, name, address, reference, hour))
        .flatMap(outcome -> {
          if (!outcome.errors().isEmpty()) {
            return carts.operationalState(context.restaurantId()).map(state -> {
              List<ToolError> errors = outcome.errors().stream().map(error -> new ToolError(error.code(), null, error.field(), error.value(),
                  switch (error.code()) {
                    case "ENTREGA_NO_DISPONIBLE" -> List.of("RETIRO");
                    case "HORA_FUERA_DE_HORARIO" -> state.openingHours();
                    default -> null;
                  })).toList();
              return ToolExecution.of(AgentToolResult.failure(errors.getFirst().codigo(), Map.of(), errors));
            });
          }
          List<String> missing = ConversationCartService.missing(outcome.cart());
          return withView(context, outcome.cart(), view -> missing.isEmpty()
              ? AgentToolResult.success("LISTO_PARA_CONFIRMAR", Map.of("resumen", view))
              : AgentToolResult.success("FALTAN_DATOS", Map.of("carrito", view, "faltan", missing)));
        });
  }

  private Mono<ToolExecution> summary(ToolContext context) {
    return carts.cart(context.restaurantId(), context.conversationId()).flatMap(cart -> {
      if ("SUBMITTED".equals(cart.status())) return Mono.just(ToolExecution.of(AgentToolResult.success("YA_CONFIRMADO",
          Map.of("pedido", orderCode(cart.submittedOrderId())))));
      List<String> missing = ConversationCartService.missing(cart);
      if (!missing.isEmpty()) {
        return Mono.just(ToolExecution.of(AgentToolResult.failure("FALTAN_DATOS", Map.of("faltan", missing),
            missing.stream().map(field -> new ToolError("FALTAN_DATOS", null, field, null, null)).toList())));
      }
      return withView(context, cart, view -> AgentToolResult.success("RESUMEN_LISTO", Map.of("resumen", view)));
    });
  }

  private Mono<ToolExecution> confirm(ToolContext context) {
    return carts.confirmFromAgent(context.restaurantId(), context.conversationId(), context.messageId(), context.customerText()).map(outcome -> {
      Cart cart = outcome.cart();
      return ToolExecution.of(switch (outcome.code()) {
        case "PEDIDO_CREADO", "YA_CONFIRMADO" -> AgentToolResult.success(outcome.code(), compact("pedido", orderCode(cart.submittedOrderId()),
            "total", money(cart.total()), "modalidad", cart.fulfillmentMode(), "estado", "PENDIENTE_DE_ACEPTACION_DEL_RESTAURANTE"));
        case "FALTAN_DATOS" -> AgentToolResult.failure("FALTAN_DATOS", Map.of("faltan", ConversationCartService.missing(cart)), List.of());
        default -> AgentToolResult.failure(outcome.code(), Map.of(), List.of());
      });
    });
  }

  private Mono<ToolExecution> handoff(ToolContext context, String reason) {
    String safe = reason.length() > 200 ? reason.substring(0, 200) : reason;
    return responses.handoff(context.restaurantId(), context.conversationId(), "Derivación del agente: " + safe,
            "El agente pidió atención del personal durante la conversación.")
        .thenReturn(new ToolExecution(AgentToolResult.success("DERIVADO", Map.of()), null, true));
  }

  /** Estado real de los pedidos recientes del cliente de esta conversación, del mismo restaurante. */
  private Mono<ToolExecution> orderStatus(ToolContext context) {
    return Mono.zip(carts.conversationCustomerId(context.restaurantId(), context.conversationId()), carts.restaurantZone(context.restaurantId()))
        .flatMap(values -> orders.customerHistory(context.restaurantId(), values.getT1()).map(history -> {
          if (history.recent().isEmpty()) return ToolExecution.of(AgentToolResult.success("SIN_PEDIDOS", Map.of()));
          List<Map<String, Object>> recent = history.recent().stream().limit(3).map(order -> compact(
              "pedido", order.publicCode(), "estado", orderState(order.status()), "modalidad", order.fulfillmentMode(),
              "en_camino", "DELIVERY".equals(order.fulfillmentMode()) && "DISPATCHED".equals(order.status()), "total", money(order.total()),
              "creado", order.createdAt().atZoneSameInstant(values.getT2()).format(DateTimeFormatter.ofPattern("dd/MM HH:mm")))).toList();
          return ToolExecution.of(AgentToolResult.success("OK", Map.of("pedidos", recent)));
        }))
        .defaultIfEmpty(ToolExecution.of(AgentToolResult.success("SIN_PEDIDOS", Map.of())));
  }

  static String orderState(String status) {
    return switch (status == null ? "" : status) {
      case "PENDING_DECISION" -> "PENDIENTE_DE_ACEPTACION";
      case "ACCEPTED" -> "ACEPTADO";
      case "PREPARING" -> "EN_PREPARACION";
      case "READY" -> "LISTO";
      case "DISPATCHED" -> "ENVIADO";
      case "COMPLETED" -> "FINALIZADO";
      case "REJECTED" -> "RECHAZADO";
      case "CANCELLED" -> "CANCELADO";
      case "EXPIRED" -> "VENCIDO";
      default -> "DESCONOCIDO";
    };
  }

  private Mono<ToolExecution> operationalState(ToolContext context) {
    return carts.operationalState(context.restaurantId()).map(state -> ToolExecution.of(AgentToolResult.success("OK", compact(
        "direccion_local", state.restaurantAddress(),
        "enlace_google_maps_local", state.restaurantMapsUrl(),
        "entrega_disponible", state.deliveryAvailable(),
        "tarifa_entrega", state.deliveryFee() == null ? null : money(state.deliveryFee()),
        "hora_local", state.now().format(HOUR),
        "horarios", state.openingHours(),
        "pedidos_disponibles_ahora", state.withinOpeningHoursNow()))));
  }

  // ---- Resolución de nombres contra el catálogo ----

  private record Resolved(List<AddItem> items, List<ToolError> errors, List<Map<String, Object>> notices) {}

  private Resolved resolve(List<CatalogDish> catalog, JsonNode items) {
    List<AddItem> resolved = new ArrayList<>();
    List<ToolError> errors = new ArrayList<>();
    List<Map<String, Object>> notices = new ArrayList<>();
    for (int index = 0; index < items.size(); index++) {
      JsonNode item = items.get(index);
      if (!item.isObject()) throw new InvalidArguments("items");
      String requested = text(item, "plato");
      Match<CatalogDish> dishMatch = match(requested, catalog, CatalogDish::name);
      if (dishMatch.found() == null) {
        AgentToolResult notFound = dishNotFound(dishMatch, requested, index, catalog);
        errors.addAll(notFound.errores());
        continue;
      }
      CatalogDish dish = dishMatch.found();
      List<CatalogVariant> available = dish.variants().stream().filter(CatalogVariant::available).toList();
      String variantName = nullable(item, "variante");
      CatalogVariant variant;
      if (variantName == null) {
        if (available.size() == 1) variant = available.getFirst();
        else {
          errors.add(available.isEmpty()
              ? new ToolError("NO_DISPONIBLE", index, "plato", dish.name(), availableDishes(catalog))
              : new ToolError("VARIANTE_REQUERIDA", index, "variante", null, available.stream().map(CatalogVariant::name).toList()));
          continue;
        }
      } else {
        variant = match(variantName, dish.variants(), CatalogVariant::name).found();
        if (variant == null && available.size() == 1 && match(variantName, List.of(dish), CatalogDish::name).found() != null) variant = available.getFirst();
        if (variant == null) {
          errors.add(new ToolError("OPCION_NO_PERMITIDA", index, "variante", variantName, available.stream().map(CatalogVariant::name).toList()));
          continue;
        }
        if (!variant.available()) {
          errors.add(new ToolError("NO_DISPONIBLE", index, "variante", variant.name(), available.stream().map(CatalogVariant::name).toList()));
          continue;
        }
      }
      int quantity = item.path("cantidad").canConvertToInt() ? item.path("cantidad").asInt() : 0;
      if (quantity < 1 || quantity > 20) {
        errors.add(new ToolError("CANTIDAD_INVALIDA", index, "cantidad", item.path("cantidad").asText(""), null));
        continue;
      }
      List<UUID> extras = new ArrayList<>();
      for (String name : strings(item, "extras")) {
        CatalogOption extra = match(name, dish.extras(), CatalogOption::name).found();
        if (extra == null) errors.add(new ToolError("OPCION_NO_PERMITIDA", index, "extras", name, names(dish.extras())));
        else if (!extras.contains(extra.id())) extras.add(extra.id());
      }
      List<UUID> removed = new ArrayList<>();
      for (String name : strings(item, "sin")) {
        CatalogOption removable = match(name, dish.removableIngredients(), CatalogOption::name).found();
        if (removable != null) {
          if (!removed.contains(removable.id())) removed.add(removable.id());
          continue;
        }
        CatalogOption extra = match(name, dish.extras(), CatalogOption::name).found();
        if (extra != null) {
          // «Sin yuca» sobre un extra opcional no es un ingrediente retirado: simplemente no se agrega.
          extras.remove(extra.id());
          notices.add(notice("EXTRA_NO_INCLUIDO", index, extra.name()));
        } else {
          errors.add(new ToolError("OPCION_NO_PERMITIDA", index, "sin", name, names(dish.removableIngredients())));
        }
      }
      List<UUID> instructions = new ArrayList<>();
      for (String name : strings(item, "instrucciones")) {
        CatalogOption instruction = match(name, dish.instructions(), CatalogOption::name).found();
        if (instruction == null) errors.add(new ToolError("OPCION_NO_PERMITIDA", index, "instrucciones", name, names(dish.instructions())));
        else if (!instructions.contains(instruction.id())) instructions.add(instruction.id());
      }
      resolved.add(new AddItem(variant.id(), quantity, extras, removed, instructions));
    }
    return new Resolved(resolved, errors, notices);
  }

  record Match<T>(T found, List<T> candidates) {}

  /** Coincidencia exacta, luego por palabras (con plurales simples). Más de una coincidencia es ambigua. */
  static <T> Match<T> match(String requested, List<T> options, Function<T, String> name) {
    String wanted = normalize(requested);
    if (wanted.isBlank()) return new Match<>(null, List.of());
    List<T> exact = options.stream().filter(option -> normalize(name.apply(option)).equals(wanted)).toList();
    if (exact.size() == 1) return new Match<>(exact.getFirst(), exact);
    List<String> tokens = tokens(wanted);
    if (tokens.isEmpty()) return new Match<>(null, List.of());
    List<T> partial = options.stream().filter(option -> tokens(normalize(name.apply(option))).containsAll(tokens)).toList();
    if (partial.size() == 1) return new Match<>(partial.getFirst(), partial);
    return new Match<>(null, partial);
  }

  private static List<String> tokens(String text) {
    List<String> tokens = new ArrayList<>();
    for (String token : text.split(" ")) {
      String singular = token.length() > 3 && token.endsWith("s") ? token.substring(0, token.length() - 1) : token;
      if (singular.isBlank() || STOPWORDS.contains(token) || STOPWORDS.contains(singular)) continue;
      tokens.add(singular);
    }
    return tokens;
  }

  private static AgentToolResult dishNotFound(Match<CatalogDish> match, String requested, Integer index, List<CatalogDish> catalog) {
    boolean ambiguous = match.candidates().size() > 1;
    String code = ambiguous ? "PLATO_AMBIGUO" : "PLATO_NO_ENCONTRADO";
    List<String> candidates = ambiguous ? match.candidates().stream().map(CatalogDish::name).toList() : availableDishes(catalog);
    return AgentToolResult.failure(code, Map.of(), List.of(new ToolError(code, index, "plato", requested, candidates)));
  }

  private static AgentToolResult unitNotFound(Cart cart, int unit) {
    List<String> units = cart.items().stream().map(item -> item.unitNumber() + ": " + item.dish()).toList();
    return AgentToolResult.failure("UNIDAD_NO_ENCONTRADA", Map.of(),
        List.of(new ToolError("UNIDAD_NO_ENCONTRADA", null, "unidad", String.valueOf(unit), units)));
  }

  private static List<String> availableDishes(List<CatalogDish> catalog) {
    return catalog.stream().filter(AgentToolExecutor::sellable).map(CatalogDish::name).limit(10).toList();
  }

  private static boolean sellable(CatalogDish dish) {
    return dish.variants().stream().anyMatch(CatalogVariant::available);
  }

  private static Map<String, Object> brief(CatalogDish dish) {
    return compact("nombre", dish.name(), "variantes", dish.variants().stream().filter(CatalogVariant::available)
        .map(variant -> variant.name() + " $" + money(variant.price())).toList());
  }

  private static List<String> names(List<CatalogOption> options) {
    return options.stream().map(CatalogOption::name).toList();
  }

  private static Map<String, Object> notice(String code, Integer item, String value) {
    return compact("codigo", code, "item", item, "valor", value);
  }

  private static Map<String, Object> data(Map<String, Object> view, List<Map<String, Object>> notices) {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("carrito", view);
    if (!notices.isEmpty()) data.put("avisos", notices);
    return data;
  }

  // ---- Vista del carrito para el modelo ----

  /** Arma la vista del carrito y adjunta la huella cuando el carrito está listo para confirmar. */
  private Mono<ToolExecution> withView(ToolContext context, Cart cart, Function<Map<String, Object>, AgentToolResult> build) {
    return carts.restaurantZone(context.restaurantId()).map(zone -> {
      String fingerprint = "CHECKOUT".equals(cart.status()) && ConversationCartService.missing(cart).isEmpty()
          ? ConversationCartService.fingerprint(cart) : null;
      return new ToolExecution(build.apply(view(cart, zone)), fingerprint, false);
    });
  }

  static Map<String, Object> view(Cart cart, ZoneId zone) {
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("estado", switch (cart.status()) {
      case "CHECKOUT" -> "LISTO_PARA_CONFIRMAR";
      case "SUBMITTED" -> "ENVIADO";
      default -> "ABIERTO";
    });
    view.put("unidades", cart.items().stream().map(item -> {
      Map<String, Object> unit = new LinkedHashMap<>();
      unit.put("unidad", item.unitNumber());
      unit.put("plato", item.dish());
      unit.put("variante", item.variant());
      List<Map<String, Object>> extras = item.options().stream().filter(option -> "EXTRA".equals(option.type()))
          .map(option -> compact("nombre", option.name(), "recargo", money(option.surcharge()))).toList();
      List<String> without = item.options().stream().filter(option -> "REMOVED_INGREDIENT".equals(option.type())).map(option -> option.name()).toList();
      if (!extras.isEmpty()) unit.put("extras", extras);
      if (!without.isEmpty()) unit.put("sin", without);
      List<String> instructions = item.options().stream().filter(option -> "INSTRUCTION".equals(option.type())).map(option -> option.name()).toList();
      if (!instructions.isEmpty()) unit.put("indicaciones", instructions);
      unit.put("subtotal", money(item.subtotal()));
      return unit;
    }).toList());
    view.put("subtotal", money(cart.subtotal()));
    if ("DELIVERY".equals(cart.fulfillmentMode())) view.put("tarifa_entrega", money(cart.deliveryFee()));
    view.put("total", money(cart.total()));
    if (cart.fulfillmentMode() != null) view.put("modalidad", "DELIVERY".equals(cart.fulfillmentMode()) ? "ENTREGA" : "RETIRO");
    if (cart.customerName() != null) view.put("nombre", cart.customerName());
    if (cart.deliveryAddress() != null) view.put("direccion", cart.deliveryAddress());
    if (cart.deliveryReference() != null) view.put("referencia", cart.deliveryReference());
    if (cart.pickupTime() != null) {
      var local = cart.pickupTime().atZoneSameInstant(zone);
      view.put("hora_retiro", local.format(HOUR));
      view.put("dia_retiro", local.toLocalDate().equals(LocalDate.now(zone)) ? "hoy" : "mañana");
    }
    if ("SUBMITTED".equals(cart.status())) view.put("pedido", orderCode(cart.submittedOrderId()));
    List<String> missing = ConversationCartService.missing(cart);
    if (!missing.isEmpty() && !"SUBMITTED".equals(cart.status())) view.put("faltan", missing);
    return view;
  }

  // ---- Lectura de argumentos ----

  static final class InvalidArguments extends RuntimeException {
    private final String field;

    InvalidArguments(String field) {
      super("invalid " + field, null, false, false);
      this.field = field;
    }
  }

  private JsonNode parse(String arguments) {
    try {
      JsonNode node = arguments == null || arguments.isBlank() ? mapper.createObjectNode() : mapper.readTree(arguments);
      if (!node.isObject()) throw new InvalidArguments("argumentos");
      return node;
    } catch (InvalidArguments invalid) {
      throw invalid;
    } catch (Exception invalid) {
      throw new InvalidArguments("argumentos");
    }
  }

  private static String text(JsonNode node, String field) {
    String value = nullable(node, field);
    if (value == null) throw new InvalidArguments(field);
    return value;
  }

  private static String nullable(JsonNode node, String field) {
    JsonNode value = node.path(field);
    if (value.isMissingNode() || value.isNull()) return null;
    if (!value.isTextual()) throw new InvalidArguments(field);
    String text = value.asText().trim();
    return text.isEmpty() ? null : text;
  }

  private static int integer(JsonNode node, String field) {
    JsonNode value = node.path(field);
    if (!value.canConvertToInt() || value.isTextual()) throw new InvalidArguments(field);
    return value.asInt();
  }

  private static JsonNode array(JsonNode node, String field) {
    JsonNode value = node.path(field);
    if (!value.isArray()) throw new InvalidArguments(field);
    return value;
  }

  private static List<String> strings(JsonNode node, String field) {
    JsonNode value = node.path(field);
    if (value.isMissingNode() || value.isNull()) return List.of();
    if (!value.isArray()) throw new InvalidArguments(field);
    List<String> values = new ArrayList<>();
    for (JsonNode element : value) {
      if (!element.isTextual()) throw new InvalidArguments(field);
      if (!element.asText().isBlank()) values.add(element.asText().trim());
    }
    return values;
  }

  private static List<Integer> integers(JsonNode node, String field) {
    List<Integer> values = new ArrayList<>();
    for (JsonNode element : array(node, field)) {
      if (!element.canConvertToInt() || element.isTextual()) throw new InvalidArguments(field);
      values.add(element.asInt());
    }
    return values;
  }

  // ---- Utilidades ----

  static String code(String apiCode) {
    return switch (apiCode == null ? "" : apiCode) {
      case "CART_SUBMITTED" -> "CARRITO_ENVIADO";
      case "CART_VARIANT_UNAVAILABLE" -> "NO_DISPONIBLE";
      case "CART_OPTION_INVALID" -> "OPCION_NO_PERMITIDA";
      case "CART_QUANTITY_INVALID" -> "CANTIDAD_INVALIDA";
      case "CART_ITEM_NOT_FOUND" -> "UNIDAD_NO_ENCONTRADA";
      case "CART_EMPTY" -> "CARRITO_VACIO";
      case "CUSTOMER_PHONE_REQUIRED" -> "TELEFONO_NO_DISPONIBLE";
      case "DELIVERY_FEE_NOT_CONFIGURED" -> "ENTREGA_NO_DISPONIBLE";
      default -> "ERROR_TEMPORAL";
    };
  }

  static String orderCode(UUID orderId) {
    return orderId == null ? null : "PED-" + orderId.toString().substring(0, 8).toUpperCase(Locale.ROOT);
  }

  private static String money(BigDecimal amount) {
    return (amount == null ? BigDecimal.ZERO : amount).setScale(2, RoundingMode.HALF_UP).toPlainString();
  }

  /** Mapa ordenado que omite valores nulos para no gastar tokens en campos vacíos. */
  private static Map<String, Object> compact(Object... pairs) {
    Map<String, Object> map = new LinkedHashMap<>();
    for (int index = 0; index < pairs.length; index += 2) {
      if (pairs[index + 1] != null) map.put((String) pairs[index], pairs[index + 1]);
    }
    return map;
  }

  static String normalize(String value) {
    return Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFD).replaceAll("\\p{M}", "")
        .toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
  }
}
