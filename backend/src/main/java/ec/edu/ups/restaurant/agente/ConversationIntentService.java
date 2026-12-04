package ec.edu.ups.restaurant.agente;

import ec.edu.ups.restaurant.agente.LanguageModelPort.IntentContext;
import ec.edu.ups.restaurant.agente.LanguageModelPort.IntentDecision;
import ec.edu.ups.restaurant.agente.LanguageModelPort.IntentAction;
import ec.edu.ups.restaurant.agente.LanguageModelPort.IntentItem;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ToolResult;
import ec.edu.ups.restaurant.common.ApiException;
import java.text.Normalizer;
import java.util.Collections;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Flux;

/** Interpreta una intención propuesta por IA; las operaciones siguen validadas por el dominio. */
@Service
public class ConversationIntentService {
  private final DatabaseClient db;
  private final LanguageModelPort model;
  private final ConversationCartService carts;
  private final ConversationResponseService responses;
  private final ConversationAgentService agent;

  public ConversationIntentService(DatabaseClient db, LanguageModelPort model, ConversationCartService carts,
                                   ConversationResponseService responses, ConversationAgentService agent) {
    this.db = db;
    this.model = model;
    this.carts = carts;
    this.responses = responses;
    this.agent = agent;
  }

  public Mono<ConversationResponseService.Outcome> respond(UUID restaurantId, UUID conversationId, UUID messageId,
                                                            String customerName, String message) {
    if (responses.requiresHuman(message) || MenuQuestionIntent.asksAboutRemovableIngredients(message))
      return responses.respond(restaurantId, conversationId, messageId, customerName, message);
    return Mono.zip(carts.cart(restaurantId, conversationId), carts.catalog(restaurantId), history(restaurantId, conversationId, messageId))
      .flatMap(values -> {
        var cart = values.getT1();
        if (acceptsHumanConsultation(message, values.getT3()))
          return responses.handoff(restaurantId, conversationId, "Consulta de personalización",
              "El cliente aceptó que una persona revise la personalización solicitada.")
            .thenReturn(new ConversationResponseService.Outcome(
              "Claro, una persona del restaurante revisará tu solicitud y continuará contigo por este chat.", "HANDOFF"));
        List<String> catalog = values.getT2().stream().map(dish -> dish.name() + "; disponibles: "
          + dish.variants().stream().anyMatch(ConversationCartService.CatalogVariant::available)
          + "; retirables del plato: " + dish.removableIngredients().stream().map(ConversationCartService.CatalogOption::name).toList()
          + "; extras opcionales (no forman parte del plato base): "
          + dish.extras().stream().map(ConversationCartService.CatalogOption::name).toList()).toList();
        IntentContext context = new IntentContext(message, values.getT3(), catalog,
          cart.items().stream().map(item -> item.dish() + " [" + item.id() + "]; retirados: "
            + item.options().stream().filter(option -> "REMOVED_INGREDIENT".equals(option.type()))
              .map(ConversationCartService.CartOption::name).toList()).toList(),
          cart.checkoutStep(), cart.fulfillmentMode());
        if (isDishFollowUpQuestion(message, values.getT2()))
          return responses.respond(restaurantId, conversationId, messageId, customerName, message);
        return menuAvailabilityResponse(restaurantId, conversationId, messageId, customerName, message, values.getT2())
          .switchIfEmpty(optionalExtraResponse(restaurantId, conversationId, messageId, customerName, message,
          cart, values.getT2(), values.getT3()).switchIfEmpty(Mono.defer(() -> {
          Mono<IntentDecision> proposed = model.interpret(context);
          // Los dobles de prueba anteriores no implementan aún el nuevo puerto.
          return proposed == null ? Mono.empty() : proposed;
        }).flatMap(decision -> execute(restaurantId, conversationId, messageId, customerName, message, cart, values.getT2(), decision))
          .switchIfEmpty(legacy(restaurantId, conversationId, messageId, customerName, message))));
      });
  }

  private Mono<ConversationResponseService.Outcome> menuAvailabilityResponse(UUID restaurantId, UUID conversationId,
      UUID messageId, String customerName, String message, List<ConversationCartService.CatalogDish> catalog) {
    String plain = normalize(message);
    boolean greeting = plain.matches("^(hola|buenas|buenos dias)( como (vas|estas|esta))?$");
    if (!greeting && !(plain.contains("solo") && plain.contains("disponib"))) return Mono.empty();
    List<Map<String, Object>> available = catalog.stream().flatMap(dish -> dish.variants().stream()
      .filter(ConversationCartService.CatalogVariant::available)
      .map(variant -> Map.<String, Object>of("dish", dish.name(), "variant", variant.name(),
        "price", variant.price().toPlainString()))).toList();
    ToolResult result = new ToolResult("MENU_AVAILABILITY", Map.of("offers", available,
      "completeCatalog", true, "availableCount", available.size()));
    return agent.replyWithToolResult(restaurantId, conversationId, messageId, customerName, message, result)
      .flatMap(reply -> {
        boolean invalid = claimsConfirmed(reply) || normalize(reply).contains("objetos activos")
          || available.stream().anyMatch(offer -> !normalize(reply).contains(normalize((String) offer.get("dish"))));
        return invalid && greeting ? Mono.just(new ConversationResponseService.Outcome(greetingMenuFallback(available), "RESPONDED"))
          : invalid ? Mono.error(new ApiException(HttpStatus.BAD_GATEWAY, "LLM_RESPONSE_INVALID", "No pude redactar una respuesta fiel al menú."))
          : Mono.just(new ConversationResponseService.Outcome(reply, "RESPONDED"));
      }).onErrorResume(ApiException.class, error -> greeting
        ? Mono.just(new ConversationResponseService.Outcome(greetingMenuFallback(available), "RESPONDED"))
        : Mono.error(error));
  }

  private static String greetingMenuFallback(List<Map<String, Object>> available) {
    if (available.isEmpty()) return "Hola, gracias por escribirnos. Por ahora no tenemos platos disponibles. ¿Quieres consultar algo más?";
    return "Hola, gracias por escribirnos. Hoy tenemos:\n"
      + String.join("\n", available.stream().map(offer -> "- " + offer.get("dish") + ": $" + offer.get("price")).toList())
      + "\n¿Qué te gustaría conocer o pedir?";
  }

  private static boolean isDishFollowUpQuestion(String message, List<ConversationCartService.CatalogDish> catalog) {
    String plain = normalize(message);
    return catalog.stream().anyMatch(dish -> plain.matches("^y (el|la|los|las) "
      + java.util.regex.Pattern.quote(normalize(dish.name()).split(" ")[0]) + "( (clasico|clasica))?$") );
  }

  /** Resuelve la exclusión de un extra opcional con el catálogo vigente y entrega ese hecho a la IA para redactar. */
  private Mono<ConversationResponseService.Outcome> optionalExtraResponse(UUID restaurantId, UUID conversationId,
      UUID messageId, String customerName, String message, ConversationCartService.Cart cart,
      List<ConversationCartService.CatalogDish> catalog, List<String> history) {
    String plain = normalize(message);
    if (!plain.matches(".*\\b(sin|quita\\w*|retira\\w*|omitir|no quiero|no tenga|no le pongas)\\b.*")) return Mono.empty();
    List<ConversationCartService.CatalogDish> candidates = catalog.stream()
      .filter(dish -> dish.extras().stream().anyMatch(extra -> mentionsExtra(plain, extra.name())))
      .toList();
    if (candidates.isEmpty()) return Mono.empty();
    List<ConversationCartService.CatalogDish> referenced = candidates.stream()
      .filter(dish -> plain.contains(normalize(dish.name()))).toList();
    if (referenced.isEmpty() && !cart.items().isEmpty()) referenced = candidates.stream()
      .filter(dish -> cart.items().stream().anyMatch(item -> normalize(item.dish()).equals(normalize(dish.name())))).toList();
    if (referenced.isEmpty()) {
      for (int i = history.size() - 1; i >= 0 && referenced.isEmpty(); i--) {
        String line = normalize(history.get(i));
        referenced = candidates.stream().filter(dish -> line.contains(normalize(dish.name()))).toList();
      }
    }
    if (referenced.isEmpty() && candidates.size() == 1) referenced = candidates;
    if (referenced.size() != 1) {
      ToolResult result = new ToolResult("OPTIONAL_EXTRA", Map.of("needsTarget", true,
        "candidateDishes", candidates.stream().map(ConversationCartService.CatalogDish::name).toList(),
        "changed", false));
      return agent.replyWithToolResult(restaurantId, conversationId, messageId, customerName, message, result)
        .map(reply -> new ConversationResponseService.Outcome(reply, "RESPONDED"));
    }
    var dish = referenced.getFirst();
    var extra = dish.extras().stream().filter(option -> mentionsExtra(plain, option.name()))
      .findFirst().orElseThrow();
    List<ConversationCartService.CartItem> matching = cart.items().stream()
      .filter(item -> normalize(item.dish()).equals(normalize(dish.name()))).toList();
    if (matching.isEmpty() && plain.matches(".*\\b(quiero|dame|ponme|pido)\\b.*")
        && plain.contains(normalize(dish.name()).split(" ")[0])) return Mono.empty();
    List<ConversationCartService.CatalogDish> additions = catalog.stream()
      .filter(candidate -> !candidate.id().equals(dish.id()))
      .filter(candidate -> requestsAddOfDish(plain, candidate.name()))
      .filter(candidate -> candidate.variants().stream().anyMatch(ConversationCartService.CatalogVariant::available))
      .toList();
    Mono<Void> addRequested = additions.size() == 1 && !"SUBMITTED".equals(cart.status())
      ? carts.applyPlannedOrder(restaurantId, conversationId,
          List.of(new IntentItem(additions.getFirst().name(), 1, List.of())), false).then()
      : Mono.empty();
    Mono<ConversationCartService.ExtraExclusionResult> verified = addRequested.then(matching.size() == 1
      ? carts.excludeOptionalExtra(restaurantId, conversationId, matching.getFirst(), extra.name())
      : carts.cart(restaurantId, conversationId).map(current -> new ConversationCartService.ExtraExclusionResult(
          false, "SUBMITTED".equals(current.status()), current)));
    return verified.flatMap(outcome -> {
      return carts.cart(restaurantId, conversationId).flatMap(updated -> {
        ToolResult result = new ToolResult("OPTIONAL_EXTRA", Map.ofEntries(
        Map.entry("dish", dish.name()), Map.entry("option", extra.name()), Map.entry("optionType", "EXTRA"),
        Map.entry("optional", true),
        Map.entry("wasInCart", matching.size() == 1 && matching.getFirst().options().stream()
          .anyMatch(option -> "EXTRA".equals(option.type()) && normalize(option.name()).equals(normalize(extra.name())))),
        Map.entry("changed", outcome.changed()), Map.entry("needsTarget", matching.size() > 1),
        Map.entry("addedDishes", additions.stream().map(ConversationCartService.CatalogDish::name).toList()),
        Map.entry("cartItems", updated.items().stream().map(ConversationCartService.CartItem::dish).toList()),
        Map.entry("cartStatus", updated.status()), Map.entry("cartItemCount", updated.items().size()),
        Map.entry("cartTotal", updated.total().toPlainString()), Map.entry("nextStep", updated.checkoutStep())));
        return agent.replyWithToolResult(restaurantId, conversationId, messageId, customerName, message, result)
          .flatMap(reply -> {
            String normalizedReply = normalize(reply);
            boolean invalid = !mentionsExtra(normalizedReply, extra.name()) || claimsConfirmed(reply)
              || normalizedReply.contains("no se puede") || normalizedReply.contains("consultar")
              || additions.stream().anyMatch(added -> !mentionsDish(normalizedReply, added.name()));
            return invalid ? Mono.error(new ApiException(HttpStatus.BAD_GATEWAY, "LLM_RESPONSE_INVALID", "No pude redactar una respuesta fiel al pedido."))
              : Mono.just(new ConversationResponseService.Outcome(reply, "RESPONDED"));
          })
          .onErrorResume(ApiException.class, error -> Mono.just(new ConversationResponseService.Outcome(
            optionalExtraFallback(dish.name(), extra.name(), additions, outcome.changed(), updated), "RESPONDED")));
      });
    });
  }

  private static boolean acceptsHumanConsultation(String message, List<String> history) {
    String answer = normalize(message).replaceAll("[^a-z\\s]", " ").replaceAll("\\s+", " ").trim();
    if (!answer.matches("^(si|claro|de acuerdo|por favor|hazlo|consultalo|consulta|si por favor|si consultalo|si hazlo|si gracias)$")) return false;
    for (int i = history.size() - 1; i >= 0; i--) {
      String line = history.get(i);
      if (!line.startsWith("AGENT: ")) continue;
      String lastReply = normalize(line.substring("AGENT: ".length()));
      return lastReply.contains("consult") && lastReply.matches(".*\\b(quieres|deseas|puedo|quieres que|deseas que)\\b.*");
    }
    return false;
  }

  private static boolean mentionsExtra(String plainMessage, String extraName) {
    String normalizedExtra = normalize(extraName);
    if (plainMessage.matches(".*\\b" + java.util.regex.Pattern.quote(normalizedExtra) + "\\b.*")) return true;
    String[] words = normalizedExtra.split(" ");
    String key = words[words.length - 1];
    return key.length() >= 4 && plainMessage.matches(".*\\b" + java.util.regex.Pattern.quote(key) + "\\b.*");
  }

  private static boolean requestsAddOfDish(String plainMessage, String dishName) {
    String first = normalize(dishName).split(" ")[0];
    return first.length() >= 4 && plainMessage.matches(".*\\b(agrega\\w*|anade\\w*|suma\\w*)\\b(?:\\s+\\w+){0,4}\\s+"
      + java.util.regex.Pattern.quote(first) + "\\b.*");
  }

  private String optionalExtraFallback(String dish, String extra,
      List<ConversationCartService.CatalogDish> additions, boolean changed, ConversationCartService.Cart cart) {
    String option = changed ? "Quité " + extra + " de " + dish + ". "
      : extra + " es un extra opcional y no estaba incluido en " + dish + ". ";
    String added = additions.isEmpty() ? "" : "Agregué "
      + String.join(" y ", additions.stream().map(ConversationCartService.CatalogDish::name).toList()) + ". ";
    return added + option + carts.nextCartResponse(cart);
  }

  private Mono<ConversationResponseService.Outcome> execute(UUID restaurantId, UUID conversationId, UUID messageId,
                                                               String customerName, String message, ConversationCartService.Cart cart,
                                                               List<ConversationCartService.CatalogDish> catalog, IntentDecision decision) {
    List<IntentDecision> plan = plan(message, cart, catalog, decision);
    if (plan.size() > 1) return Flux.fromIterable(plan).concatMap(step -> perform(restaurantId, conversationId, message, cart, step))
      .then(carts.cart(restaurantId, conversationId)).flatMap(updated -> {
        if ("CHECKOUT".equals(updated.status()))
          return Mono.just(new ConversationResponseService.Outcome(carts.nextCartResponse(updated), "RESPONDED"));
        List<Map<String, Object>> lines = updated.items().stream().map(item -> Map.<String, Object>of(
          "dish", item.dish(), "variant", item.variant(), "removedIngredients", item.options().stream()
            .filter(option -> "REMOVED_INGREDIENT".equals(option.type())).map(ConversationCartService.CartOption::name).toList(),
          "subtotal", item.subtotal().toPlainString())).toList();
        Map<String, Object> data = new HashMap<>();
        data.put("items", lines);
        data.put("actionsApplied", plan.stream().map(IntentDecision::action).toList());
        data.put("fulfillmentMode", updated.fulfillmentMode() == null ? "UNSET" : updated.fulfillmentMode());
        data.put("checkoutStep", updated.checkoutStep());
        data.put("total", updated.total().toPlainString());
        data.put("orderSubmitted", "SUBMITTED".equals(updated.status()));
        return agent.replyWithToolResult(restaurantId, conversationId, messageId, customerName, message,
          new ToolResult("CART_UPDATE", data)).flatMap(reply ->
            claimsConfirmed(reply) || updated.items().stream().anyMatch(item -> !normalize(reply).contains(normalize(item.dish()).split(" ")[0]))
              ? Mono.error(new ApiException(HttpStatus.BAD_GATEWAY, "LLM_RESPONSE_INVALID", "No pude redactar una respuesta fiel al pedido."))
              : Mono.just(new ConversationResponseService.Outcome(reply, "RESPONDED")));
      });
    if (plan.size() == 1) decision = plan.getFirst();
    return executeSingle(restaurantId, conversationId, messageId, customerName, message, cart, decision);
  }

  private List<IntentDecision> plan(String message, ConversationCartService.Cart cart,
      List<ConversationCartService.CatalogDish> catalog, IntentDecision decision) {
    List<IntentDecision> steps = new ArrayList<>();
    if (decision.actions() != null && !decision.actions().isEmpty()) {
      for (IntentAction action : decision.actions()) steps.add(new IntentDecision(action.action(), action.items(),
        action.targetDish(), action.mode(), action.name(), action.address(), action.reference(), action.hour()));
    } else if ("ADD".equals(decision.action()) && decision.items() != null && decision.items().size() > 1) {
      for (IntentItem item : decision.items()) steps.add(new IntentDecision("ADD", List.of(item), null,
        null, null, null, null, null));
    } else steps.add(decision);
    String plain = normalize(message);
    for (int i = 0; i < steps.size(); i++) {
      IntentDecision step = steps.get(i);
      if ("ADD".equals(step.action()) && step.items() != null && step.items().size() == 1
          && isExistingUnitEdit(message, cart, step)) {
        steps.set(i, new IntentDecision("EDIT", step.items(), step.items().getFirst().dish(),
          null, null, null, null, null));
      }
    }
    boolean correction = plain.matches(".*\\b(falta|agrega|agregar|y una|y un)\\b.*");
    if (correction && !"REPLACE".equals(decision.action())) for (var dish : catalog) {
      if (!mentionsDish(plain, dish.name()) || cart.items().stream().anyMatch(item -> normalize(item.dish()).equals(normalize(dish.name())))) continue;
      boolean planned = steps.stream().anyMatch(step -> step.items() != null && step.items().stream()
        .anyMatch(item -> normalize(item.dish()).equals(normalize(dish.name())) && "ADD".equals(step.action())));
      if (planned || dish.variants().stream().noneMatch(ConversationCartService.CatalogVariant::available)) continue;
      steps.removeIf(step -> "EDIT".equals(step.action()) && (step.items() == null || step.items().isEmpty()
        || step.items().stream().allMatch(item -> item.removedIngredients() == null || item.removedIngredients().isEmpty())));
      steps.add(new IntentDecision("ADD", List.of(new IntentItem(dish.name(), 1, List.of())),
        null, null, null, null, null, null));
    }
    if (cart.items().size() == 1 && steps.stream().noneMatch(step -> "REPLACE".equals(step.action()))) {
      var current = cart.items().getFirst();
      catalog.stream().filter(dish -> normalize(dish.name()).equals(normalize(current.dish()))).findFirst()
        .ifPresent(dish -> {
          List<String> missing = dish.removableIngredients().stream()
            .map(ConversationCartService.CatalogOption::name)
            .filter(name -> plain.matches(".*\\bsin\\s+" + java.util.regex.Pattern.quote(normalize(name)) + "\\b.*"))
            .filter(name -> current.options().stream().noneMatch(option -> "REMOVED_INGREDIENT".equals(option.type())
              && normalize(option.name()).equals(normalize(name))))
            .filter(name -> steps.stream().noneMatch(step -> "EDIT".equals(step.action()) && step.items() != null
              && step.items().stream().anyMatch(item -> item.removedIngredients() != null
                && item.removedIngredients().stream().anyMatch(removed -> normalize(removed).equals(normalize(name))))))
            .toList();
          if (!missing.isEmpty()) steps.add(0, new IntentDecision("EDIT",
            List.of(new IntentItem(dish.name(), 1, missing)), dish.name(), null, null, null, null, null));
        });
    }
    String mode = decision.mode();
    if (mode == null && plain.matches(".*\\b(domicilio|entrega|envio)\\b.*")) mode = "DELIVERY";
    if (mode == null && plain.matches(".*\\b(retiro|retirar|recoger)\\b.*")) mode = "PICKUP";
    String chosenMode = mode;
    if (chosenMode != null && !chosenMode.equals(cart.fulfillmentMode())) {
      boolean hasMode = steps.stream().anyMatch(step -> "CHECKOUT".equals(step.action()) && step.mode() != null);
      if (!hasMode) steps.add(new IntentDecision("CHECKOUT", List.of(), null, chosenMode,
        decision.name(), decision.address(), decision.reference(), decision.hour()));
    }
    if (steps.size() > 1 && steps.stream().anyMatch(step -> List.of("ADD", "EDIT", "CHECKOUT", "REPLACE", "REMOVE").contains(step.action())))
      steps.removeIf(step -> "QUERY".equals(step.action()) || "CLARIFY".equals(step.action()));
    steps.sort((a, b) -> Boolean.compare("CHECKOUT".equals(a.action()), "CHECKOUT".equals(b.action())));
    return steps;
  }

  private static boolean mentionsDish(String message, String dishName) {
    String name = normalize(dishName);
    String first = name.split(" ")[0];
    return first.length() >= 4 && message.matches(".*\\b" + java.util.regex.Pattern.quote(first) + "\\b.*");
  }

  private Mono<String> perform(UUID restaurantId, UUID conversationId, String message,
      ConversationCartService.Cart cart, IntentDecision decision) {
    return switch (decision.action()) {
      case "ADD" -> isExistingUnitEdit(message, cart, decision)
        ? carts.editPlannedItem(restaurantId, conversationId, decision.items().getFirst().dish(),
            decision.items().getFirst().removedIngredients())
        : carts.applyPlannedOrder(restaurantId, conversationId, decision.items(), false);
      case "EDIT" -> decision.items() == null || decision.items().size() != 1
        ? Mono.just("¿Qué plato deseas personalizar?")
        : carts.editPlannedItem(restaurantId, conversationId,
            decision.targetDish() == null ? decision.items().getFirst().dish() : decision.targetDish(),
            decision.items().getFirst().removedIngredients());
      case "CHECKOUT" -> carts.applyPlannedCheckout(restaurantId, conversationId, decision, message);
      default -> Mono.empty();
    };
  }

  private Mono<ConversationResponseService.Outcome> executeSingle(UUID restaurantId, UUID conversationId, UUID messageId,
                                                               String customerName, String message, ConversationCartService.Cart cart, IntentDecision decision) {
    Mono<String> operation = switch (decision.action()) {
      case "ADD" -> isExistingUnitEdit(message, cart, decision)
        ? carts.editPlannedItem(restaurantId, conversationId, decision.items().getFirst().dish(),
            decision.items().getFirst().removedIngredients())
        : carts.applyPlannedOrder(restaurantId, conversationId, decision.items(), false);
      case "EDIT" -> decision.items() == null || decision.items().size() != 1
        ? Mono.just("¿Qué plato deseas personalizar?")
        : carts.editPlannedItem(restaurantId, conversationId,
            decision.targetDish() == null ? decision.items().getFirst().dish() : decision.targetDish(),
            decision.items().getFirst().removedIngredients());
      case "REPLACE" -> carts.applyPlannedOrder(restaurantId, conversationId, decision.items(), true);
      case "REMOVE" -> decision.targetDish() == null ? Mono.just("¿Cuál plato deseas quitar del pedido?")
        : carts.removePlannedItem(restaurantId, conversationId, decision.targetDish());
      case "CHECKOUT" -> carts.applyPlannedCheckout(restaurantId, conversationId, decision, message)
        .switchIfEmpty(Mono.just("Primero elige un plato del menú para preparar tu pedido."));
      case "CONFIRM" -> carts.cart(restaurantId, conversationId).flatMap(current ->
        "CHECKOUT".equals(current.status()) && explicitConfirmation(message)
          ? carts.tryHandleNaturalCheckout(restaurantId, conversationId, message)
          : Mono.just("Revisa el resumen del pedido y, si estás de acuerdo, responde «confirmar»."));
      case "CLARIFY" -> Mono.just("¿Quieres información de un plato o deseas agregarlo a tu pedido? Cuéntame cuál y cómo lo prefieres.");
      case "QUERY" -> Mono.empty();
      default -> Mono.just("No entendí qué deseas hacer. ¿Podrías explicármelo de otra manera?");
    };
    if ("QUERY".equals(decision.action())) return responses.respond(restaurantId, conversationId, messageId, customerName, message)
      .map(outcome -> cart.status().equals("SUBMITTED") || !claimsConfirmed(outcome.body()) ? outcome
        : new ConversationResponseService.Outcome("Aún no he enviado tu pedido. " + carts.nextCheckoutPrompt(cart), "RESPONDED"));
    return operation.map(answer -> new ConversationResponseService.Outcome(answer, "RESPONDED"));
  }

  private Mono<ConversationResponseService.Outcome> legacy(UUID restaurantId, UUID conversationId, UUID messageId,
                                                              String customerName, String message) {
    return carts.tryHandleNaturalOrder(restaurantId, conversationId, message)
      .switchIfEmpty(carts.tryHandleNaturalCheckout(restaurantId, conversationId, message))
      .map(answer -> new ConversationResponseService.Outcome(answer, "RESPONDED"))
      .switchIfEmpty(responses.respond(restaurantId, conversationId, messageId, customerName, message));
  }

  private Mono<List<String>> history(UUID restaurantId, UUID conversationId, UUID currentMessageId) {
    return db.sql("SELECT author_type,body FROM conversation_message WHERE restaurante_id=:r AND conversation_id=:c AND id<>:m ORDER BY created_at DESC,id DESC LIMIT 12")
      .bind("r", restaurantId).bind("c", conversationId).bind("m", currentMessageId)
      .map((row, metadata) -> row.get("author_type", String.class) + ": " + row.get("body", String.class)).all().collectList()
      .map(messages -> { Collections.reverse(messages); return messages; });
  }

  private static boolean isExistingUnitEdit(String message, ConversationCartService.Cart cart, IntentDecision decision) {
    if (decision.items() == null || decision.items().size() != 1 || decision.items().getFirst().quantity() != 1
        || cart.items().size() != 1) return false;
    String plain = normalize(message);
    return normalize(cart.items().getFirst().dish()).equals(normalize(decision.items().getFirst().dish()))
      && plain.matches(".*\\b(tambien|ademas|quitale|retirale)\\b.*")
      && !plain.matches(".*\\b(otro|otra|adicional|uno mas|una mas)\\b.*");
  }

  private static boolean claimsConfirmed(String message) {
    String plain = normalize(message);
    return plain.matches(".*\\b(pedido|solicitud)\\b.{0,45}\\b(confirmad[oa]|enviad[oa]|recibid[oa]|list[oa])\\b.*")
      || plain.matches(".*\\b(queda|quedo|esta) confirmad[oa]\\b.*");
  }

  private static String normalize(String message) {
    return Normalizer.normalize(message == null ? "" : message, Normalizer.Form.NFD)
      .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
  }

  private static boolean explicitConfirmation(String message) {
    String plain = Normalizer.normalize(message, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    plain = plain.replaceAll("[^a-z ]", " ").replaceAll("\\s+", " ").trim();
    return plain.matches("^(si )?(lo )?(confirmo|confirmar|confirmado)( el pedido| pedido| la solicitud)?$");
  }
}
