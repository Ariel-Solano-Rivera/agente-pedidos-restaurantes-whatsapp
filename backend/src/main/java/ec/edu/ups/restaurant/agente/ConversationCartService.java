package ec.edu.ups.restaurant.agente;

import ec.edu.ups.restaurant.common.ApiException;
import ec.edu.ups.restaurant.pagos.PaymentWorkflowService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Carrito por conversación: guarda unidades configuradas y solo materializa un pedido tras la confirmación.
 * El canal (prueba RAG hoy, WhatsApp después) nunca calcula precios ni totales por su cuenta.
 */
@Service
public class ConversationCartService {
  private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2);
  private static final Pattern TIME = Pattern.compile("(?:a\\s+las|para\\s+las|a\\s+la)?\\s*(\\d{1,2})(?::(\\d{2}))?\\s*(a\\.?\\s*m\\.?|p\\.?\\s*m\\.?)?", Pattern.CASE_INSENSITIVE);
  private final DatabaseClient db;
  private final TransactionalOperator tx;
  private final PaymentWorkflowService payments;

  public ConversationCartService(DatabaseClient db, TransactionalOperator tx, PaymentWorkflowService payments) {
    this.db = db;
    this.tx = tx;
    this.payments = payments;
  }

  public record CatalogOption(UUID id, String name, BigDecimal surcharge) {}
  public record CatalogVariant(UUID id, String name, BigDecimal price, boolean available) {}
  public record CatalogDish(UUID id, String name, String description, String informationalIngredients, List<CatalogVariant> variants, List<CatalogOption> extras,
                            List<CatalogOption> removableIngredients, List<CatalogOption> instructions) {}
  public record CartOption(String type, String name, BigDecimal surcharge) {}
  public record CartItem(UUID id, UUID variantId, int unitNumber, String dish, String variant, BigDecimal basePrice, BigDecimal subtotal, List<CartOption> options) {}
  public record Cart(UUID id, String status, String checkoutStep, String fulfillmentMode, String customerName, String customerPhone, OffsetDateTime pickupTime,
                     UUID deliveryZoneId, String deliveryAddress, String deliveryReference, List<CartItem> items, BigDecimal subtotal,
                     BigDecimal deliveryFee, BigDecimal total, UUID submittedOrderId) {}
  public record AddItem(UUID variantId, int quantity, List<UUID> extraOptionIds, List<UUID> removedIngredientIds, List<UUID> instructionIds) {}
  public record Checkout(String fulfillmentMode, String customerName, String customerPhone, OffsetDateTime pickupTime, UUID deliveryZoneId,
                         String deliveryAddress, String deliveryReference) {}

  private record Variant(UUID id, UUID dishId, String dish, String name, BigDecimal price) {}
  private record StoredItem(UUID id, int unitNumber, UUID variantId, String dish, String variant, BigDecimal basePrice, BigDecimal subtotal) {}

  /** Crea el carrito junto con una conversación de prueba; repetirlo es inocuo. */
  public Mono<Void> create(UUID restaurantId, UUID conversationId) {
    return db.sql("INSERT INTO conversation_cart(id,restaurante_id,conversation_id) VALUES(:id,:r,:c) ON CONFLICT(restaurante_id,conversation_id) DO NOTHING")
      .bind("id", UUID.randomUUID()).bind("r", restaurantId).bind("c", conversationId).fetch().rowsUpdated().then();
  }

  public Mono<Cart> cart(UUID restaurantId, UUID conversationId) {
    return base(restaurantId, conversationId).flatMap(base -> cartFromBase(restaurantId, base));
  }

  /** Lectura para CRM: una conversación antigua sin carrito no crea datos al abrirla. */
  public Mono<Cart> cartIfPresent(UUID restaurantId, UUID conversationId) {
    return findBase(restaurantId, conversationId).flatMap(base -> cartFromBase(restaurantId, base));
  }

  private Mono<Cart> cartFromBase(UUID restaurantId, CartBase base) {
    return items(restaurantId, base.id())
      .collectList().flatMap(items -> deliveryFee(restaurantId, base).map(fee -> new Cart(base.id(), base.status(), base.checkoutStep(), base.fulfillmentMode(),
        base.customerName(), base.customerPhone(), base.pickupTime(), base.deliveryZoneId(), base.deliveryAddress(), base.deliveryReference(), items,
        sum(items), fee, sum(items).add(fee), base.submittedOrderId())));
  }

  public Mono<List<CatalogDish>> catalog(UUID restaurantId) {
    return db.sql("SELECT d.id,d.name,d.description,d.informational_ingredients FROM dish d WHERE d.restaurante_id=:r AND d.active=true ORDER BY d.name")
      .bind("r", restaurantId).map((row, meta) -> new Object[] { row.get("id", UUID.class), row.get("name", String.class), row.get("description", String.class), row.get("informational_ingredients", String.class) }).all()
      .concatMap(row -> {
        UUID dishId = (UUID) row[0];
        return Mono.zip(
          db.sql("SELECT v.id,v.name,v.price,(v.active AND NOT a.sold_out AND (NOT a.tracked OR a.on_hand-a.reserved>0)) available FROM sellable_variant v JOIN availability a ON a.restaurante_id=v.restaurante_id AND a.variant_id=v.id WHERE v.restaurante_id=:r AND v.dish_id=:d ORDER BY v.name")
            .bind("r", restaurantId).bind("d", dishId).map((r, m) -> new CatalogVariant(r.get("id", UUID.class), r.get("name", String.class), r.get("price", BigDecimal.class), Boolean.TRUE.equals(r.get("available", Boolean.class)))).all().collectList(),
          options("extra_option", "surcharge", restaurantId, dishId), options("removable_ingredient", "0", restaurantId, dishId), options("preparation_instruction", "0", restaurantId, dishId))
          .map(parts -> new CatalogDish(dishId, (String) row[1], (String) row[2], (String) row[3], parts.getT1(), parts.getT2(), parts.getT3(), parts.getT4()));
      }).collectList();
  }

  public Mono<Cart> add(UUID restaurantId, UUID conversationId, AddItem input) {
    int quantity = input.quantity() <= 0 ? 1 : input.quantity();
    if (quantity > 20) return Mono.error(new ApiException(HttpStatus.BAD_REQUEST, "CART_QUANTITY_INVALID", "Puedes agregar entre 1 y 20 unidades a la vez."));
    return tx.transactional(base(restaurantId, conversationId).flatMap(cart -> {
      if ("SUBMITTED".equals(cart.status())) return Mono.error(new ApiException(HttpStatus.CONFLICT, "CART_SUBMITTED", "Este carrito ya fue enviado. Inicia una conversación nueva."));
      return variant(restaurantId, input.variantId()).flatMap(variant -> selectedOptions(restaurantId, variant.dishId(), input)
        .flatMap(options -> nextUnit(cart.id()).flatMap(first -> Flux.range(0, quantity)
          .concatMap(offset -> insertItem(restaurantId, cart.id(), first + offset, variant, options))
          .then(touchCartAfterItemChange(restaurantId, cart.id()))
          .then())));
    })).then(cart(restaurantId, conversationId));
  }

  private Mono<Void> touchCartAfterItemChange(UUID restaurantId, UUID cartId) {
    return db.sql("UPDATE conversation_cart SET updated_at=now() WHERE id=:id AND restaurante_id=:r")
      .bind("id", cartId).bind("r", restaurantId).fetch().rowsUpdated().then();
  }

  public Mono<Cart> remove(UUID restaurantId, UUID conversationId, UUID itemId) {
    return tx.transactional(base(restaurantId, conversationId).flatMap(cart -> {
      if ("SUBMITTED".equals(cart.status())) return Mono.error(new ApiException(HttpStatus.CONFLICT, "CART_SUBMITTED", "Este carrito ya fue enviado."));
      return db.sql("DELETE FROM conversation_cart_item WHERE id=:item AND cart_id=:cart AND restaurante_id=:r").bind("item", itemId).bind("cart", cart.id()).bind("r", restaurantId).fetch().rowsUpdated()
        .flatMap(rows -> rows == 0 ? Mono.error(new ApiException(HttpStatus.NOT_FOUND, "CART_ITEM_NOT_FOUND", "La unidad no está en el carrito."))
          : db.sql("UPDATE conversation_cart SET status='ACTIVE',checkout_step='FULFILLMENT',fulfillment_mode=NULL,customer_name=NULL,customer_phone=NULL,pickup_time=NULL,delivery_zone_id=NULL,delivery_address=NULL,delivery_reference=NULL,delivery_fee_snapshot=NULL,updated_at=now() WHERE id=:id").bind("id", cart.id()).fetch().rowsUpdated()).then();
    })).then(cart(restaurantId, conversationId));
  }

  public Mono<Cart> checkout(UUID restaurantId, UUID conversationId, Checkout input) {
    return tx.transactional(base(restaurantId, conversationId).flatMap(cart -> {
      if ("SUBMITTED".equals(cart.status())) return Mono.error(new ApiException(HttpStatus.CONFLICT, "CART_SUBMITTED", "Este carrito ya fue enviado."));
      return items(restaurantId, cart.id()).collectList().flatMap(items -> {
        if (items.isEmpty()) return Mono.error(new ApiException(HttpStatus.BAD_REQUEST, "CART_EMPTY", "Agrega al menos un plato antes de continuar."));
        String mode = normalizedMode(input.fulfillmentMode());
        String name = required(input.customerName(), "CUSTOMER_NAME_REQUIRED", "Indica el nombre de quien recibirá el pedido.", 120);
        String phone = required(input.customerPhone(), "CUSTOMER_PHONE_REQUIRED", "Indica un teléfono de contacto.", 40);
        if ("PICKUP".equals(mode)) {
          if (input.pickupTime() == null) return Mono.error(new ApiException(HttpStatus.BAD_REQUEST, "PICKUP_TIME_REQUIRED", "Indica la hora acordada para retirar."));
          return updateCheckout(restaurantId, cart.id(), mode, name, phone, input.pickupTime(), ZERO, null, null);
        }
        String address = required(input.deliveryAddress(), "DELIVERY_ADDRESS_REQUIRED", "Indica la dirección de entrega.", 400);
        return flatFee(restaurantId).flatMap(fee -> updateCheckout(restaurantId, cart.id(), mode, name, phone, null, fee, address, optional(input.deliveryReference(), 300)));
      });
    })).then(cart(restaurantId, conversationId));
  }

  public Mono<Cart> confirm(UUID restaurantId, UUID conversationId) {
    return tx.transactional(lockCart(restaurantId, conversationId).then(base(restaurantId, conversationId)).flatMap(cart -> {
      if ("SUBMITTED".equals(cart.status())) return Mono.just(cart.submittedOrderId());
      return cart(restaurantId, conversationId).flatMap(full -> {
        if (!"CHECKOUT".equals(full.status())) return Mono.error(new ApiException(HttpStatus.CONFLICT, "CART_CHECKOUT_REQUIRED", "Completa y revisa los datos de entrega o retiro antes de confirmar."));
        Mono<Void> paymentReady = "DELIVERY".equals(full.fulfillmentMode())
          ? payments.bankConfigured(restaurantId).flatMap(ready -> ready ? Mono.empty()
            : Mono.error(new ApiException(HttpStatus.CONFLICT, "TRANSFER_ACCOUNT_REQUIRED", "El restaurante aún no tiene una cuenta de transferencia para entregas.")))
          : Mono.empty();
        return paymentReady.then(validateCurrentItems(restaurantId, full.items())).then(conversationCustomer(restaurantId, conversationId)
          .flatMap(customerId -> createOrder(restaurantId, conversationId, customerId, full)
            .flatMap(orderId -> db.sql("UPDATE conversation_cart SET status='SUBMITTED',checkout_step='SUBMITTED',submitted_order_id=:order,updated_at=now() WHERE id=:id AND restaurante_id=:r")
              .bind("order", orderId).bind("id", cart.id()).bind("r", restaurantId).fetch().rowsUpdated().thenReturn(orderId))));
      });
    })).then(cart(restaurantId, conversationId));
  }


  // ---- Operaciones estructuradas del agente con funciones: devuelven datos verificados, nunca frases. ----

  /** Datos de retiro o entrega propuestos por el modelo; {@code null} conserva el valor guardado. */
  public record FulfillmentInput(String mode, String name, String address, String reference, String pickupHour) {}
  public record FieldError(String code, String field, String value) {}
  public record FulfillmentOutcome(Cart cart, List<FieldError> errors) {}
  public record ConfirmOutcome(String code, Cart cart) {}
  private record RestaurantInfo(String name, String address, String timezone, BigDecimal latitude, BigDecimal longitude) {}
  public record OperationalState(String restaurantName, String restaurantAddress, boolean deliveryAvailable, BigDecimal deliveryFee,
                                 String timezone, OffsetDateTime now, List<String> openingHours, boolean withinOpeningHoursNow,
                                 String restaurantMapsUrl) {}

  private static String restaurantMapsUrl(BigDecimal latitude, BigDecimal longitude) {
    if (latitude == null || longitude == null) return null;
    return "https://www.google.com/maps/search/?api=1&query="
      + latitude.stripTrailingZeros().toPlainString() + "%2C" + longitude.stripTrailingZeros().toPlainString();
  }
  private record OpeningHour(int day, boolean closed, java.time.LocalTime opens, java.time.LocalTime closes) {}
  private record SummaryState(String fingerprint, UUID messageId) {}
  public enum ConfirmationText { EXPLICIT, SHORT_YES, NONE }

  private static final Pattern EXPLICIT_CONFIRMATION = Pattern.compile(
    "^((si|ok|dale|listo|perfecto|claro) )?((lo|te lo|se lo) )?(confirmo|confirmar|confirmado|confirmamos|confirmalo)( (el|mi) pedido| pedido| la solicitud| la orden| todo)?( (por favor|gracias))?$");
  private static final Pattern SHORT_YES = Pattern.compile(
    "^(si|sii|sip|claro|dale|ok|okay|de acuerdo|listo|correcto|perfecto|esta bien|asi esta bien|todo bien|de una|envialo|mandalo|pidelo)( si)?( (por favor|gracias))?$");
  private static final Pattern HOUR = Pattern.compile("^([01]?\\d|2[0-3]):([0-5]\\d)$");

  /** Clasifica de forma determinista si el texto del cliente confirma; el modelo nunca decide esto. */
  public static ConfirmationText confirmationText(String message) {
    String text = normalize(message).replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
    if (EXPLICIT_CONFIRMATION.matcher(text).matches()) return ConfirmationText.EXPLICIT;
    if (SHORT_YES.matcher(text).matches()) return ConfirmationText.SHORT_YES;
    return ConfirmationText.NONE;
  }

  /** Datos que faltan para poder preparar el resumen, en el orden en que conviene pedirlos. */
  public static List<String> missing(Cart cart) {
    List<String> missing = new ArrayList<>();
    if (cart.items().isEmpty()) missing.add("unidades");
    if (cart.fulfillmentMode() == null) missing.add("modalidad");
    if (cart.customerName() == null || cart.customerName().isBlank()) missing.add("nombre");
    if ("DELIVERY".equals(cart.fulfillmentMode()) && (cart.deliveryAddress() == null || cart.deliveryAddress().isBlank())) missing.add("direccion");
    if ("PICKUP".equals(cart.fulfillmentMode()) && cart.pickupTime() == null) missing.add("hora_retiro");
    return missing;
  }

  /** Huella del contenido que ve el cliente en el resumen: unidades, opciones, datos de entrega o retiro y total. */
  public static String fingerprint(Cart cart) {
    StringBuilder canonical = new StringBuilder();
    for (CartItem item : cart.items()) {
      canonical.append(item.unitNumber()).append('|').append(item.variantId()).append('|').append(money(item.subtotal()));
      item.options().forEach(option -> canonical.append('|').append(option.type()).append(':').append(option.name())
        .append(':').append(option.surcharge() == null ? "0" : money(option.surcharge())));
      canonical.append('\n');
    }
    canonical.append(cart.fulfillmentMode()).append('|').append(cart.customerName()).append('|').append(cart.deliveryAddress())
      .append('|').append(cart.deliveryReference()).append('|').append(cart.pickupTime() == null ? "" : cart.pickupTime().toInstant())
      .append('|').append(money(cart.deliveryFee())).append('|').append(money(cart.total()));
    try {
      byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(canonical.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
      return java.util.HexFormat.of().formatHex(digest);
    } catch (java.security.NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  /** Agrega todas las unidades o ninguna; conserva la modalidad y los datos ya capturados. */
  public Mono<Cart> addUnits(UUID restaurantId, UUID conversationId, List<AddItem> inputs) {
    return validQuantities(inputs).then(tx.transactional(lockCart(restaurantId, conversationId).then(base(restaurantId, conversationId)).flatMap(cart -> {
      if ("SUBMITTED".equals(cart.status())) return Mono.error(submitted());
      return nextUnit(cart.id()).flatMap(first -> insertAll(restaurantId, cart.id(), first, inputs))
        .then(touchCartAfterItemChange(restaurantId, cart.id()));
    }))).then(cart(restaurantId, conversationId));
  }

  /** Sustituye todas las unidades en una sola transacción; conserva modalidad, nombre, dirección u hora. */
  public Mono<Cart> replaceUnits(UUID restaurantId, UUID conversationId, List<AddItem> inputs) {
    if (inputs == null || inputs.isEmpty()) return Mono.error(new ApiException(HttpStatus.BAD_REQUEST, "CART_EMPTY", "Indica al menos una unidad."));
    return validQuantities(inputs).then(tx.transactional(lockCart(restaurantId, conversationId).then(base(restaurantId, conversationId)).flatMap(cart -> {
      if ("SUBMITTED".equals(cart.status())) return Mono.error(submitted());
      return db.sql("DELETE FROM conversation_cart_item WHERE restaurante_id=:r AND cart_id=:cart").bind("r", restaurantId).bind("cart", cart.id())
        .fetch().rowsUpdated().then(insertAll(restaurantId, cart.id(), 1, inputs)).then(touchCartAfterItemChange(restaurantId, cart.id()));
    }))).then(cart(restaurantId, conversationId));
  }

  /** Quita unidades por número; si el carrito queda vacío se descartan también los datos de entrega o retiro. */
  public Mono<Cart> removeUnits(UUID restaurantId, UUID conversationId, List<Integer> unitNumbers) {
    List<Integer> numbers = unitNumbers == null ? List.of() : unitNumbers.stream().distinct().toList();
    if (numbers.isEmpty()) return Mono.error(new ApiException(HttpStatus.BAD_REQUEST, "CART_ITEM_NOT_FOUND", "Indica qué unidad quitar."));
    return tx.transactional(lockCart(restaurantId, conversationId).then(base(restaurantId, conversationId)).flatMap(cart -> {
      if ("SUBMITTED".equals(cart.status())) return Mono.error(submitted());
      return db.sql("DELETE FROM conversation_cart_item WHERE restaurante_id=:r AND cart_id=:cart AND unit_number = ANY(:numbers)")
        .bind("r", restaurantId).bind("cart", cart.id()).bind("numbers", numbers.toArray(Integer[]::new)).fetch().rowsUpdated()
        .flatMap(rows -> rows != numbers.size()
          ? Mono.error(new ApiException(HttpStatus.NOT_FOUND, "CART_ITEM_NOT_FOUND", "La unidad no está en el carrito."))
          : db.sql("SELECT count(*) n FROM conversation_cart_item WHERE restaurante_id=:r AND cart_id=:cart").bind("r", restaurantId).bind("cart", cart.id())
            .map((row, meta) -> row.get("n", Long.class)).one()
            .flatMap(left -> left == 0 ? resetCheckout(restaurantId, cart.id()) : touchCartAfterItemChange(restaurantId, cart.id())));
    })).then(cart(restaurantId, conversationId));
  }

  /** Cambia opciones de una sola unidad sin duplicarla: agrega o quita extras e ingredientes retirados. */
  public Mono<Cart> editUnit(UUID restaurantId, UUID conversationId, int unitNumber, List<UUID> addExtraIds, List<UUID> addRemovedIds,
                            List<UUID> addInstructionIds, List<UUID> dropOptionIds) {
    return tx.transactional(lockCart(restaurantId, conversationId).then(base(restaurantId, conversationId)).flatMap(cart -> {
      if ("SUBMITTED".equals(cart.status())) return Mono.error(submitted());
      return db.sql("SELECT i.id,v.dish_id FROM conversation_cart_item i JOIN sellable_variant v ON v.id=i.variant_id AND v.restaurante_id=i.restaurante_id WHERE i.restaurante_id=:r AND i.cart_id=:cart AND i.unit_number=:n")
        .bind("r", restaurantId).bind("cart", cart.id()).bind("n", unitNumber)
        .map((row, meta) -> new UUID[] { row.get("id", UUID.class), row.get("dish_id", UUID.class) }).one()
        .switchIfEmpty(Mono.error(new ApiException(HttpStatus.NOT_FOUND, "CART_ITEM_NOT_FOUND", "La unidad no está en el carrito.")))
        .flatMap(found -> {
          UUID itemId = found[0];
          List<UUID> drop = dropOptionIds == null ? List.of() : dropOptionIds;
          Mono<Long> removed = drop.isEmpty() ? Mono.just(0L) : db.sql("DELETE FROM conversation_cart_item_option WHERE restaurante_id=:r AND cart_item_id=:item AND source_option_id = ANY(:ids)")
            .bind("r", restaurantId).bind("item", itemId).bind("ids", drop.toArray(UUID[]::new)).fetch().rowsUpdated();
          return removed.then(selectedOptions(restaurantId, found[1], new AddItem(null, 1, addExtraIds, addRemovedIds, addInstructionIds)))
            .flatMap(options -> db.sql("SELECT source_option_id FROM conversation_cart_item_option WHERE restaurante_id=:r AND cart_item_id=:item")
              .bind("r", restaurantId).bind("item", itemId).map((row, meta) -> row.get("source_option_id", UUID.class)).all().collectList()
              .flatMapMany(present -> Flux.fromIterable(options).filter(option -> !present.contains(option.id())))
              .concatMap(option -> insertOption(restaurantId, itemId, option)).then())
            .then(db.sql("UPDATE conversation_cart_item SET subtotal=base_price_snapshot+COALESCE((SELECT sum(surcharge_snapshot) FROM conversation_cart_item_option WHERE restaurante_id=:r AND cart_item_id=:item AND option_type='EXTRA'),0) WHERE id=:item AND restaurante_id=:r")
              .bind("r", restaurantId).bind("item", itemId).fetch().rowsUpdated())
            .then(touchCartAfterItemChange(restaurantId, cart.id()));
        });
    })).then(cart(restaurantId, conversationId));
  }

  /**
   * Guarda modalidad, nombre, dirección, referencia u hora (HH:MM). Todo o nada: con un dato inválido no cambia nada.
   * Con los datos completos el carrito pasa a CHECKOUT con el teléfono de la conversación y la tarifa vigente.
   */
  public Mono<FulfillmentOutcome> registerFulfillment(UUID restaurantId, UUID conversationId, FulfillmentInput input) {
    List<FieldError> errors = new ArrayList<>();
    String mode = input.mode() == null ? null : input.mode().trim().toUpperCase(java.util.Locale.ROOT);
    if (mode != null && !"PICKUP".equals(mode) && !"DELIVERY".equals(mode)) errors.add(new FieldError("MODALIDAD_INVALIDA", "modalidad", input.mode()));
    String name = clean(input.name());
    if (name != null && !validName(name)) errors.add(new FieldError("NOMBRE_INVALIDO", "nombre", name));
    String address = clean(input.address());
    if (address != null && (address.length() < 5 || address.length() > 400)) errors.add(new FieldError("DIRECCION_INVALIDA", "direccion", address));
    else if (address != null && !preciseAddress(address)) errors.add(new FieldError("DIRECCION_IMPRECISA", "direccion", address));
    String reference = clean(input.reference());
    if (reference != null && reference.length() > 300) errors.add(new FieldError("REFERENCIA_INVALIDA", "referencia", null));
    String hour = clean(input.pickupHour());
    if (hour != null && !HOUR.matcher(hour).matches()) errors.add(new FieldError("HORA_INVALIDA", "hora_retiro", hour));
    if (!errors.isEmpty()) return cart(restaurantId, conversationId).map(current -> new FulfillmentOutcome(current, errors));
    Mono<java.util.Optional<OffsetDateTime>> pickup = hour == null ? Mono.just(java.util.Optional.empty())
      : parsePickupTime(restaurantId, hour).map(java.util.Optional::of).defaultIfEmpty(java.util.Optional.empty());
    return pickup.flatMap(parsedHour -> (parsedHour.isEmpty() ? Mono.just(true) : withinOpeningHours(restaurantId, parsedHour.get())).flatMap(open -> !open
      ? cart(restaurantId, conversationId).map(current -> new FulfillmentOutcome(current, List.of(new FieldError("HORA_FUERA_DE_HORARIO", "hora_retiro", hour))))
      : tx.transactional(
      lockCart(restaurantId, conversationId).then(base(restaurantId, conversationId)).flatMap(current -> {
        if ("SUBMITTED".equals(current.status())) return Mono.<List<FieldError>>error(submitted());
        return items(restaurantId, current.id()).hasElements().flatMap(hasItems -> {
          if (!hasItems) return Mono.just(List.of(new FieldError("CARRITO_VACIO", "unidades", null)));
          String finalMode = mode != null ? mode : current.fulfillmentMode();
          String finalName = name != null ? name : current.customerName();
          boolean delivery = "DELIVERY".equals(finalMode);
          boolean pickupMode = "PICKUP".equals(finalMode);
          String finalAddress = delivery ? (address != null ? address : current.deliveryAddress()) : null;
          String finalReference = delivery ? (reference != null ? reference : current.deliveryReference()) : null;
          OffsetDateTime finalPickup = pickupMode ? parsedHour.orElse(current.pickupTime()) : null;
          boolean complete = finalMode != null && finalName != null && (delivery ? finalAddress != null : finalPickup != null);
          Mono<BigDecimal> fee = delivery ? flatFee(restaurantId) : Mono.just(ZERO);
          return fee.flatMap(amount -> {
            if (complete) {
              return conversationPhone(restaurantId, conversationId).flatMap(phone -> updateCheckout(restaurantId, current.id(), finalMode, finalName, phone,
                finalPickup, amount, finalAddress, finalReference)).thenReturn(List.<FieldError>of());
            }
            String step = finalMode == null ? "FULFILLMENT" : finalName == null ? "NAME" : delivery ? "ADDRESS" : "PICKUP_TIME";
            DatabaseClient.GenericExecuteSpec update = db.sql("UPDATE conversation_cart SET status='ACTIVE',checkout_step=:step,fulfillment_mode=:mode,customer_name=:name,pickup_time=:pickup,delivery_zone_id=NULL,delivery_fee_snapshot=:fee,delivery_address=:address,delivery_reference=:reference,updated_at=now() WHERE id=:id AND restaurante_id=:r")
              .bind("step", step).bind("id", current.id()).bind("r", restaurantId);
            update = finalMode == null ? update.bindNull("mode", String.class) : update.bind("mode", finalMode);
            update = finalName == null ? update.bindNull("name", String.class) : update.bind("name", finalName);
            update = finalPickup == null ? update.bindNull("pickup", OffsetDateTime.class) : update.bind("pickup", finalPickup);
            update = delivery ? update.bind("fee", amount) : update.bindNull("fee", BigDecimal.class);
            update = finalAddress == null ? update.bindNull("address", String.class) : update.bind("address", finalAddress);
            update = finalReference == null ? update.bindNull("reference", String.class) : update.bind("reference", finalReference);
            return update.fetch().rowsUpdated().thenReturn(List.<FieldError>of());
          });
        });
      }))
      .onErrorResume(ApiException.class, error -> "DELIVERY_FEE_NOT_CONFIGURED".equals(error.code())
        ? Mono.just(List.of(new FieldError("ENTREGA_NO_DISPONIBLE", "modalidad", "ENTREGA"))) : Mono.error(error))
      .flatMap(found -> cart(restaurantId, conversationId).map(current -> new FulfillmentOutcome(current, found)))));
  }

  /**
   * Una dirección de entrega debe permitir llegar: número, calle o vía, intersección o sector. «Mi casa» no basta.
   * Es una comprobación de texto; no geocodifica ni verifica cobertura.
   */
  static boolean preciseAddress(String address) {
    String text = " " + normalize(address).replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim() + " ";
    if (text.trim().length() < 8 || text.trim().split(" ").length < 2) return false;
    return text.matches(".*\\d.*")
      || text.matches(".*\\b(calle|av|avenida|pasaje|psje|via|camino|carretera|autopista|diagonal|transversal|ciudadela|cdla|urbanizacion|urb|barrio|sector|conjunto|edificio|edif|manzana|mz|villa|lote|km|kilometro|parroquia|recinto)\\b.*")
      || text.matches(".*\\b(y|e|entre|esquina|frente a|junto a)\\b.*\\b[a-z]{3,}\\b.*") && text.matches(".*\\b(y|e|entre|esquina)\\b.*");
  }

  /**
   * La hora de retiro debe caer en un horario de atención del día. Sin horarios configurados, o sin un intervalo
   * abierto para el día, no se admiten retiros.
   */
  Mono<Boolean> withinOpeningHours(UUID restaurantId, OffsetDateTime pickup) {
    return restaurantZone(restaurantId).flatMap(zone -> {
      var local = pickup.atZoneSameInstant(zone);
      int day = local.getDayOfWeek().getValue() % 7;
      java.time.LocalTime time = local.toLocalTime();
      return db.sql("SELECT day_of_week,closed,opens_at,closes_at FROM opening_hours WHERE restaurante_id=:r")
        .bind("r", restaurantId)
        .map((row, meta) -> new Object[] { row.get("day_of_week", Short.class).intValue(), Boolean.TRUE.equals(row.get("closed", Boolean.class)),
          row.get("opens_at", java.time.LocalTime.class), row.get("closes_at", java.time.LocalTime.class) })
        .all().collectList().map(rows -> {
          if (rows.isEmpty()) return false;
          List<Object[]> today = rows.stream().filter(row -> (int) row[0] == day).toList();
          if (today.isEmpty() || today.stream().anyMatch(row -> (boolean) row[1])) return false;
          return today.stream().anyMatch(row -> !time.isBefore((java.time.LocalTime) row[2]) && time.isBefore((java.time.LocalTime) row[3]));
        });
    });
  }

  /**
   * Tras enviar un pedido, la misma conversación (por ejemplo, el mismo número de WhatsApp) puede iniciar otro: se
   * vacía el carrito enviado y vuelve a `ACTIVE`. El pedido anterior conserva sus copias en Pedidos. Devuelve el
   * pedido anterior, o vacío si el carrito no estaba enviado.
   */
  public Mono<UUID> startNextOrder(UUID restaurantId, UUID conversationId) {
    return tx.transactional(lockCart(restaurantId, conversationId).then(base(restaurantId, conversationId)).flatMap(cart -> {
      if (!"SUBMITTED".equals(cart.status())) return Mono.empty();
      UUID correlation = UUID.randomUUID();
      return db.sql("DELETE FROM conversation_cart_item WHERE restaurante_id=:r AND cart_id=:cart").bind("r", restaurantId).bind("cart", cart.id()).fetch().rowsUpdated()
        .then(db.sql("UPDATE conversation_cart SET status='ACTIVE',checkout_step='ITEMS',fulfillment_mode=NULL,customer_name=NULL,customer_phone=NULL,pickup_time=NULL,delivery_zone_id=NULL,delivery_address=NULL,delivery_reference=NULL,delivery_fee_snapshot=NULL,submitted_order_id=NULL,summary_fingerprint=NULL,summary_message_id=NULL,updated_at=now() WHERE id=:id AND restaurante_id=:r")
          .bind("id", cart.id()).bind("r", restaurantId).fetch().rowsUpdated())
        .then(audit(restaurantId, "CONVERSATION_CART_RESTARTED", cart.id(), correlation))
        .thenReturn(cart.submittedOrderId());
    }));
  }

  public Mono<UUID> conversationCustomerId(UUID restaurantId, UUID conversationId) {
    return conversationCustomer(restaurantId, conversationId);
  }

  /** Recuerda la huella del resumen y la respuesta que lo mostró; el ciclo lo llama al guardar esa respuesta. */
  public Mono<Void> markSummaryShown(UUID restaurantId, UUID conversationId, String fingerprint, UUID replyMessageId) {
    return db.sql("UPDATE conversation_cart SET summary_fingerprint=:f,summary_message_id=:m WHERE restaurante_id=:r AND conversation_id=:c AND status<>'SUBMITTED'")
      .bind("f", fingerprint).bind("m", replyMessageId).bind("r", restaurantId).bind("c", conversationId).fetch().rowsUpdated().then();
  }

  /**
   * Crea la solicitud solo si el resumen vigente ya se mostró en una respuesta anterior y el cliente confirmó.
   * «Confirmo» basta; un «sí» corto solo cuenta si ese resumen fue la última respuesta del agente.
   */
  public Mono<ConfirmOutcome> confirmFromAgent(UUID restaurantId, UUID conversationId, UUID currentMessageId, String customerText) {
    return cart(restaurantId, conversationId).flatMap(current -> {
      if ("SUBMITTED".equals(current.status())) return Mono.just(new ConfirmOutcome("YA_CONFIRMADO", current));
      if (current.items().isEmpty()) return Mono.just(new ConfirmOutcome("CARRITO_VACIO", current));
      if (!"CHECKOUT".equals(current.status())) return Mono.just(new ConfirmOutcome("FALTAN_DATOS", current));
      return summaryState(restaurantId, conversationId).flatMap(state -> {
        if (state.fingerprint() == null || state.messageId() == null) return Mono.just(new ConfirmOutcome("RESUMEN_NO_MOSTRADO", current));
        if (!state.fingerprint().equals(fingerprint(current))) return Mono.just(new ConfirmOutcome("RESUMEN_DESACTUALIZADO", current));
        ConfirmationText kind = confirmationText(customerText);
        Mono<Boolean> accepted = switch (kind) {
          case EXPLICIT -> Mono.just(true);
          case SHORT_YES -> lastAgentMessage(restaurantId, conversationId, currentMessageId).map(state.messageId()::equals).defaultIfEmpty(false);
          case NONE -> Mono.just(false);
        };
        return accepted.flatMap(ok -> !ok ? Mono.just(new ConfirmOutcome("CONFIRMACION_NO_EXPLICITA", current))
          : confirm(restaurantId, conversationId).map(created -> new ConfirmOutcome("PEDIDO_CREADO", created))
            .onErrorResume(ApiException.class, error -> switch (error.code()) {
              case "CART_VARIANT_UNAVAILABLE" -> Mono.just(new ConfirmOutcome("NO_DISPONIBLE", current));
              default -> Mono.error(error);
            }));
      });
    });
  }

  public Mono<OperationalState> operationalState(UUID restaurantId) {
    Mono<RestaurantInfo> restaurant = db.sql("SELECT name, NULLIF(btrim(address), '') AS address, timezone, delivery_latitude, delivery_longitude FROM restaurant WHERE id=:r")
      .bind("r", restaurantId).map((row, meta) -> new RestaurantInfo(row.get("name", String.class),
        row.get("address", String.class), row.get("timezone", String.class),
        row.get("delivery_latitude", BigDecimal.class), row.get("delivery_longitude", BigDecimal.class))).one();
    Mono<java.util.Optional<BigDecimal>> fee = db.sql("SELECT delivery_flat_fee FROM operation_settings WHERE restaurante_id=:r")
      .bind("r", restaurantId).map((row, meta) -> java.util.Optional.ofNullable(row.get("delivery_flat_fee", BigDecimal.class)))
      .one().defaultIfEmpty(java.util.Optional.empty());
    Mono<List<OpeningHour>> hours = db.sql("SELECT day_of_week,closed,opens_at,closes_at FROM opening_hours WHERE restaurante_id=:r ORDER BY day_of_week,opens_at")
      .bind("r", restaurantId).map((row, meta) -> new OpeningHour(row.get("day_of_week", Short.class).intValue(),
        Boolean.TRUE.equals(row.get("closed", Boolean.class)), row.get("opens_at", java.time.LocalTime.class),
        row.get("closes_at", java.time.LocalTime.class))).all().collectList();
    return Mono.zip(restaurant, fee, hours).map(parts -> {
      RestaurantInfo info = parts.getT1();
      ZonedDateTime now = ZonedDateTime.now(ZoneId.of(info.timezone()));
      int today = now.getDayOfWeek().getValue() % 7;
      var todayHours = parts.getT3().stream().filter(hour -> hour.day() == today).toList();
      boolean open = !todayHours.isEmpty() && todayHours.stream().noneMatch(OpeningHour::closed)
        && todayHours.stream().anyMatch(hour -> !now.toLocalTime().isBefore(hour.opens()) && now.toLocalTime().isBefore(hour.closes()));
      List<String> formatted = parts.getT3().stream().map(hour -> {
        String day = java.time.DayOfWeek.of((hour.day() + 6) % 7 + 1)
          .getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.forLanguageTag("es-EC"));
        return hour.closed() ? day + ": cerrado" : day + ": " + hour.opens().toString().substring(0, 5)
          + "-" + hour.closes().toString().substring(0, 5);
      }).toList();
      return new OperationalState(info.name(), info.address(), parts.getT2().isPresent(), parts.getT2().orElse(null),
        info.timezone(), now.toOffsetDateTime(), formatted, open, restaurantMapsUrl(info.latitude(), info.longitude()));
    });
  }

  /** Indica si la huella guardada coincide con el carrito actual, es decir, si el cliente ya vio este resumen. */
  public Mono<Boolean> summaryShown(UUID restaurantId, UUID conversationId, Cart cart) {
    return summaryState(restaurantId, conversationId).map(state -> state.fingerprint() != null && state.messageId() != null
      && "CHECKOUT".equals(cart.status()) && state.fingerprint().equals(fingerprint(cart)));
  }

  /** Identificador del mensaje que mostró el resumen vigente; un botón anterior nunca confirma otro carrito. */
  public Mono<UUID> currentSummaryMessageId(UUID restaurantId, UUID conversationId) {
    return cartIfPresent(restaurantId, conversationId).flatMap(cart ->
      "CHECKOUT".equals(cart.status()) && missing(cart).isEmpty()
        ? summaryState(restaurantId, conversationId).flatMap(state ->
            state.messageId() != null && fingerprint(cart).equals(state.fingerprint())
              ? Mono.just(state.messageId()) : Mono.empty())
        : Mono.empty());
  }

  public Mono<ZoneId> restaurantZone(UUID restaurantId) {
    return db.sql("SELECT timezone FROM restaurant WHERE id=:r").bind("r", restaurantId).map((row, meta) -> ZoneId.of(row.get("timezone", String.class))).one();
  }

  private Mono<Void> validQuantities(List<AddItem> inputs) {
    if (inputs == null || inputs.isEmpty()) return Mono.error(new ApiException(HttpStatus.BAD_REQUEST, "CART_QUANTITY_INVALID", "Indica al menos una unidad."));
    boolean invalid = inputs.stream().anyMatch(input -> input.quantity() < 1 || input.quantity() > 20);
    return invalid ? Mono.error(new ApiException(HttpStatus.BAD_REQUEST, "CART_QUANTITY_INVALID", "Puedes agregar entre 1 y 20 unidades a la vez.")) : Mono.empty();
  }
  private Mono<Void> insertAll(UUID restaurantId, UUID cartId, int first, List<AddItem> inputs) {
    java.util.concurrent.atomic.AtomicInteger next = new java.util.concurrent.atomic.AtomicInteger(first);
    return Flux.fromIterable(inputs).concatMap(input -> variant(restaurantId, input.variantId())
      .flatMap(variant -> selectedOptions(restaurantId, variant.dishId(), input)
        .flatMap(options -> Flux.range(0, input.quantity()).concatMap(offset -> insertItem(restaurantId, cartId, next.getAndIncrement(), variant, options)).then()))).then();
  }
  private Mono<Void> lockCart(UUID restaurantId, UUID conversationId) {
    return create(restaurantId, conversationId).then(db.sql("SELECT id FROM conversation_cart WHERE restaurante_id=:r AND conversation_id=:c FOR UPDATE")
      .bind("r", restaurantId).bind("c", conversationId).map((row, meta) -> 1).all().then());
  }
  private Mono<Void> resetCheckout(UUID restaurantId, UUID cartId) {
    return db.sql("UPDATE conversation_cart SET status='ACTIVE',checkout_step='FULFILLMENT',fulfillment_mode=NULL,customer_name=NULL,customer_phone=NULL,pickup_time=NULL,delivery_zone_id=NULL,delivery_address=NULL,delivery_reference=NULL,delivery_fee_snapshot=NULL,summary_fingerprint=NULL,summary_message_id=NULL,updated_at=now() WHERE id=:id AND restaurante_id=:r")
      .bind("id", cartId).bind("r", restaurantId).fetch().rowsUpdated().then();
  }
  private Mono<SummaryState> summaryState(UUID restaurantId, UUID conversationId) {
    return db.sql("SELECT summary_fingerprint,summary_message_id FROM conversation_cart WHERE restaurante_id=:r AND conversation_id=:c")
      .bind("r", restaurantId).bind("c", conversationId)
      .map((row, meta) -> new SummaryState(row.get("summary_fingerprint", String.class), row.get("summary_message_id", UUID.class))).one()
      .defaultIfEmpty(new SummaryState(null, null));
  }
  private Mono<UUID> lastAgentMessage(UUID restaurantId, UUID conversationId, UUID currentMessageId) {
    return db.sql("SELECT m.id FROM conversation_message m WHERE m.restaurante_id=:r AND m.conversation_id=:c AND m.author_type IN ('AGENT','STAFF') AND m.id<>:current "
        + "AND m.created_at <= COALESCE((SELECT created_at FROM conversation_message WHERE id=:current AND restaurante_id=:r), now()) ORDER BY m.created_at DESC LIMIT 1")
      .bind("r", restaurantId).bind("c", conversationId).bind("current", currentMessageId)
      .map((row, meta) -> row.get("id", UUID.class)).one();
  }
  private Mono<Void> insertOption(UUID restaurantId, UUID itemId, SelectedOption option) {
    return db.sql("INSERT INTO conversation_cart_item_option(id,restaurante_id,cart_item_id,option_type,source_option_id,name_snapshot,surcharge_snapshot) VALUES(:id,:r,:item,:type,:source,:name,:amount)")
      .bind("id", UUID.randomUUID()).bind("r", restaurantId).bind("item", itemId).bind("type", option.type()).bind("source", option.id()).bind("name", option.name()).bind("amount", option.surcharge()).fetch().rowsUpdated().then();
  }
  private static ApiException submitted() {
    return new ApiException(HttpStatus.CONFLICT, "CART_SUBMITTED", "Este carrito ya fue enviado. Inicia una conversación nueva.");
  }
  private static String clean(String value) {
    if (value == null) return null;
    String text = value.trim();
    return text.isEmpty() ? null : text;
  }

  private Mono<CartBase> base(UUID restaurantId, UUID conversationId) {
    return findBase(restaurantId, conversationId)
      .switchIfEmpty(Mono.defer(() -> create(restaurantId, conversationId).then(findBase(restaurantId, conversationId))));
  }

  private Mono<CartBase> findBase(UUID restaurantId, UUID conversationId) {
    return db.sql("SELECT id,status,checkout_step,fulfillment_mode,customer_name,customer_phone,pickup_time,delivery_zone_id,delivery_fee_snapshot,delivery_address,delivery_reference,submitted_order_id FROM conversation_cart WHERE restaurante_id=:r AND conversation_id=:c")
      .bind("r", restaurantId).bind("c", conversationId)
      .map((row, meta) -> new CartBase(row.get("id", UUID.class), row.get("status", String.class), row.get("checkout_step", String.class), row.get("fulfillment_mode", String.class), row.get("customer_name", String.class), row.get("customer_phone", String.class), row.get("pickup_time", OffsetDateTime.class), row.get("delivery_zone_id", UUID.class), row.get("delivery_fee_snapshot", BigDecimal.class), row.get("delivery_address", String.class), row.get("delivery_reference", String.class), row.get("submitted_order_id", UUID.class))).one();
  }
  private record CartBase(UUID id, String status, String checkoutStep, String fulfillmentMode, String customerName, String customerPhone, OffsetDateTime pickupTime,
                          UUID deliveryZoneId, BigDecimal deliveryFeeSnapshot, String deliveryAddress, String deliveryReference, UUID submittedOrderId) {}

  private Mono<Variant> variant(UUID restaurantId, UUID variantId) {
    return db.sql("SELECT v.id,v.dish_id,d.name dish,v.name,v.price FROM sellable_variant v JOIN dish d ON d.id=v.dish_id AND d.restaurante_id=v.restaurante_id JOIN availability a ON a.variant_id=v.id AND a.restaurante_id=v.restaurante_id WHERE v.id=:id AND v.restaurante_id=:r AND d.active=true AND v.active=true AND NOT a.sold_out AND (NOT a.tracked OR a.on_hand-a.reserved>0)")
      .bind("id", variantId).bind("r", restaurantId).map((row, meta) -> new Variant(row.get("id", UUID.class), row.get("dish_id", UUID.class), row.get("dish", String.class), row.get("name", String.class), row.get("price", BigDecimal.class))).one()
      .switchIfEmpty(Mono.error(new ApiException(HttpStatus.CONFLICT, "CART_VARIANT_UNAVAILABLE", "La presentación elegida ya no está disponible.")));
  }

  private Mono<List<SelectedOption>> selectedOptions(UUID restaurantId, UUID dishId, AddItem input) {
    return Mono.zip(selected("extra_option", "EXTRA", "surcharge", restaurantId, dishId, input.extraOptionIds()),
      selected("removable_ingredient", "REMOVED_INGREDIENT", "0", restaurantId, dishId, input.removedIngredientIds()),
      selected("preparation_instruction", "INSTRUCTION", "0", restaurantId, dishId, input.instructionIds()))
      .map(parts -> { List<SelectedOption> all = new ArrayList<>(); all.addAll(parts.getT1()); all.addAll(parts.getT2()); all.addAll(parts.getT3()); return all; });
  }
  private record SelectedOption(UUID id, String type, String name, BigDecimal surcharge) {}
  private Mono<List<SelectedOption>> selected(String table, String type, String amountColumn, UUID restaurantId, UUID dishId, List<UUID> ids) {
    List<UUID> safe = ids == null ? List.of() : ids.stream().distinct().toList();
    if (safe.isEmpty()) return Mono.just(List.of());
    String active = "preparation_instruction".equals(table) ? "active=true" : ("removable_ingredient".equals(table) ? "removable=true" : "active=true");
    return db.sql("SELECT id," + ("preparation_instruction".equals(table) ? "instruction" : "name") + " name," + amountColumn + " amount FROM " + table + " WHERE restaurante_id=:r AND dish_id=:d AND " + active + " AND id = ANY(:ids)")
      .bind("r", restaurantId).bind("d", dishId).bind("ids", safe.toArray(UUID[]::new))
      .map((row, meta) -> new SelectedOption(row.get("id", UUID.class), type, row.get("name", String.class), row.get("amount", BigDecimal.class))).all().collectList()
      .flatMap(found -> found.size() == safe.size() ? Mono.just(found) : Mono.error(new ApiException(HttpStatus.BAD_REQUEST, "CART_OPTION_INVALID", "Una personalización no corresponde al plato elegido.")));
  }
  private Mono<List<CatalogOption>> options(String table, String amountColumn, UUID restaurantId, UUID dishId) {
    String name = "preparation_instruction".equals(table) ? "instruction" : "name";
    String active = "preparation_instruction".equals(table) ? "active=true" : ("removable_ingredient".equals(table) ? "removable=true" : "active=true");
    return db.sql("SELECT id," + name + " name," + amountColumn + " amount FROM " + table + " WHERE restaurante_id=:r AND dish_id=:d AND " + active + " ORDER BY " + name)
      .bind("r", restaurantId).bind("d", dishId).map((row, meta) -> new CatalogOption(row.get("id", UUID.class), row.get("name", String.class), row.get("amount", BigDecimal.class))).all().collectList();
  }
  private Mono<Integer> nextUnit(UUID cartId) { return db.sql("SELECT COALESCE(max(unit_number),0)+1 n FROM conversation_cart_item WHERE cart_id=:id").bind("id", cartId).map((row, meta) -> row.get("n", Integer.class)).one(); }
  private Mono<Void> insertItem(UUID restaurantId, UUID cartId, int number, Variant variant, List<SelectedOption> options) {
    UUID itemId = UUID.randomUUID(); BigDecimal subtotal = variant.price().add(options.stream().filter(option -> "EXTRA".equals(option.type())).map(SelectedOption::surcharge).reduce(ZERO, BigDecimal::add));
    return db.sql("INSERT INTO conversation_cart_item(id,restaurante_id,cart_id,variant_id,unit_number,dish_name_snapshot,variant_name_snapshot,base_price_snapshot,subtotal) VALUES(:id,:r,:cart,:variant,:number,:dish,:name,:price,:subtotal)")
      .bind("id", itemId).bind("r", restaurantId).bind("cart", cartId).bind("variant", variant.id()).bind("number", number).bind("dish", variant.dish()).bind("name", variant.name()).bind("price", variant.price()).bind("subtotal", subtotal).fetch().rowsUpdated()
      .thenMany(Flux.fromIterable(options).concatMap(option -> db.sql("INSERT INTO conversation_cart_item_option(id,restaurante_id,cart_item_id,option_type,source_option_id,name_snapshot,surcharge_snapshot) VALUES(:id,:r,:item,:type,:source,:name,:amount)")
        .bind("id", UUID.randomUUID()).bind("r", restaurantId).bind("item", itemId).bind("type", option.type()).bind("source", option.id()).bind("name", option.name()).bind("amount", option.surcharge()).fetch().rowsUpdated())).then();
  }
  private Flux<CartItem> items(UUID restaurantId, UUID cartId) {
    return db.sql("SELECT id,unit_number,variant_id,dish_name_snapshot,variant_name_snapshot,base_price_snapshot,subtotal FROM conversation_cart_item WHERE restaurante_id=:r AND cart_id=:cart ORDER BY unit_number")
      .bind("r", restaurantId).bind("cart", cartId).map((row, meta) -> new StoredItem(row.get("id", UUID.class), row.get("unit_number", Integer.class), row.get("variant_id", UUID.class), row.get("dish_name_snapshot", String.class), row.get("variant_name_snapshot", String.class), row.get("base_price_snapshot", BigDecimal.class), row.get("subtotal", BigDecimal.class))).all()
      .concatMap(item -> db.sql("SELECT option_type,name_snapshot,surcharge_snapshot FROM conversation_cart_item_option WHERE restaurante_id=:r AND cart_item_id=:item ORDER BY option_type,name_snapshot")
        .bind("r", restaurantId).bind("item", item.id()).map((row, meta) -> new CartOption(row.get("option_type", String.class), row.get("name_snapshot", String.class), row.get("surcharge_snapshot", BigDecimal.class))).all().collectList()
        .map(options -> new CartItem(item.id(), item.variantId(), item.unitNumber(), item.dish(), item.variant(), item.basePrice(), item.subtotal(), options)));
  }
  private Mono<BigDecimal> deliveryFee(UUID restaurantId, CartBase cart) {
    if (!"DELIVERY".equals(cart.fulfillmentMode())) return Mono.just(ZERO);
    if (cart.deliveryFeeSnapshot() != null) return Mono.just(cart.deliveryFeeSnapshot());
    return db.sql("SELECT delivery_flat_fee FROM operation_settings WHERE restaurante_id=:r")
      .bind("r", restaurantId).map((row, meta) -> java.util.Optional.ofNullable(row.get("delivery_flat_fee", BigDecimal.class)))
      .one().flatMap(value -> Mono.justOrEmpty(value)).defaultIfEmpty(ZERO);
  }
  private Mono<BigDecimal> flatFee(UUID restaurantId) {
    return db.sql("SELECT delivery_flat_fee FROM operation_settings WHERE restaurante_id=:r")
      .bind("r", restaurantId).map((row, meta) -> java.util.Optional.ofNullable(row.get("delivery_flat_fee", BigDecimal.class)))
      .one().flatMap(value -> Mono.justOrEmpty(value))
      .switchIfEmpty(Mono.error(new ApiException(HttpStatus.CONFLICT, "DELIVERY_FEE_NOT_CONFIGURED", "El restaurante todavía no ofrece entrega a domicilio. Puedes elegir retiro.")));
  }
  private Mono<Void> updateCheckout(UUID restaurantId, UUID cartId, String mode, String name, String phone, OffsetDateTime pickup, BigDecimal fee, String address, String reference) {
    DatabaseClient.GenericExecuteSpec query = db.sql("UPDATE conversation_cart SET status='CHECKOUT',checkout_step='CONFIRMATION',fulfillment_mode=:mode,customer_name=:name,customer_phone=:phone,pickup_time=:pickup,delivery_zone_id=NULL,delivery_fee_snapshot=:fee,delivery_address=:address,delivery_reference=:reference,updated_at=now() WHERE id=:id AND restaurante_id=:r")
      .bind("mode", mode).bind("name", name).bind("phone", phone).bind("fee", fee).bind("id", cartId).bind("r", restaurantId);
    query = pickup == null ? query.bindNull("pickup", OffsetDateTime.class) : query.bind("pickup", pickup);
    query = address == null ? query.bindNull("address", String.class) : query.bind("address", address);
    query = reference == null ? query.bindNull("reference", String.class) : query.bind("reference", reference);
    return query.fetch().rowsUpdated().then();
  }
  private Mono<String> conversationPhone(UUID restaurantId, UUID conversationId) {
    return db.sql("SELECT cu.phone FROM conversation c JOIN customer cu ON cu.id=c.customer_id AND cu.restaurante_id=c.restaurante_id WHERE c.restaurante_id=:r AND c.id=:c")
      .bind("r", restaurantId).bind("c", conversationId).map((row, meta) -> row.get("phone", String.class)).one()
      .switchIfEmpty(Mono.error(new ApiException(HttpStatus.CONFLICT, "CUSTOMER_PHONE_REQUIRED", "No se pudo identificar el teléfono de contacto de esta conversación.")));
  }
  private Mono<OffsetDateTime> parsePickupTime(UUID restaurantId, String message) {
    Matcher matcher = TIME.matcher(message == null ? "" : message.trim());
    if (!matcher.find()) return Mono.justOrEmpty((OffsetDateTime) null);
    int hour = Integer.parseInt(matcher.group(1));
    int minute = matcher.group(2) == null ? 0 : Integer.parseInt(matcher.group(2));
    String meridiem = normalize(matcher.group(3));
    if (minute > 59 || hour > 23 || hour == 0 && !meridiem.isBlank()) return Mono.justOrEmpty((OffsetDateTime) null);
    if (!meridiem.isBlank()) { if (hour < 1 || hour > 12) return Mono.justOrEmpty((OffsetDateTime) null); if (meridiem.startsWith("p") && hour < 12) hour += 12; if (meridiem.startsWith("a") && hour == 12) hour = 0; }
    int finalHour = hour;
    return db.sql("SELECT timezone FROM restaurant WHERE id=:r").bind("r", restaurantId).map((row, meta) -> row.get("timezone", String.class)).one()
      .map(timezone -> { ZonedDateTime now = ZonedDateTime.now(ZoneId.of(timezone)); ZonedDateTime parsed = now.withHour(finalHour).withMinute(minute).withSecond(0).withNano(0); return parsed.isBefore(now) ? parsed.plusDays(1).toOffsetDateTime() : parsed.toOffsetDateTime(); });
  }
  private Mono<UUID> conversationCustomer(UUID restaurantId, UUID conversationId) { return db.sql("SELECT customer_id FROM conversation WHERE restaurante_id=:r AND id=:id").bind("r", restaurantId).bind("id", conversationId).map((row, meta) -> row.get("customer_id", UUID.class)).one(); }
  private Mono<Void> validateCurrentItems(UUID restaurantId, List<CartItem> items) {
    return Flux.fromIterable(items).concatMap(item -> variant(restaurantId, item.variantId())).then();
  }

  private Mono<UUID> createOrder(UUID restaurantId, UUID conversationId, UUID customerId, Cart cart) {
    UUID orderId = UUID.randomUUID(); UUID correlation = UUID.randomUUID();
    DatabaseClient.GenericExecuteSpec insert = db.sql("INSERT INTO customer_order(id,restaurante_id,customer_id,customer_name,customer_phone,status,payment_status,fulfillment_mode,pickup_time,delivery_address,delivery_reference,delivery_zone_id,delivery_fee,subtotal,total,confirmed_by_customer_at,correlation_id) VALUES(:id,:r,:customer,:name,:phone,'PENDING_DECISION','PENDING',:mode,:pickup,:address,:reference,:zone,:fee,:subtotal,:total,now(),:corr)")
      .bind("id", orderId).bind("r", restaurantId).bind("customer", customerId).bind("name", cart.customerName()).bind("phone", cart.customerPhone()).bind("mode", cart.fulfillmentMode()).bind("fee", cart.deliveryFee()).bind("subtotal", cart.subtotal()).bind("total", cart.total()).bind("corr", correlation)
      ;
    insert = cart.pickupTime() == null ? insert.bindNull("pickup", OffsetDateTime.class) : insert.bind("pickup", cart.pickupTime());
    insert = cart.deliveryAddress() == null ? insert.bindNull("address", String.class) : insert.bind("address", cart.deliveryAddress());
    insert = cart.deliveryReference() == null ? insert.bindNull("reference", String.class) : insert.bind("reference", cart.deliveryReference());
    insert = cart.deliveryZoneId() == null ? insert.bindNull("zone", UUID.class) : insert.bind("zone", cart.deliveryZoneId());
    return insert.fetch().rowsUpdated()
      .thenMany(Flux.fromIterable(cart.items()).concatMap(item -> insertOrderUnit(restaurantId, orderId, item))).then()
      .then(payments.create(restaurantId, orderId, conversationId, cart.fulfillmentMode(), cart.total()))
      .then(audit(restaurantId, "CONVERSATION_ORDER_CREATED", orderId, correlation)).thenReturn(orderId);
  }
  private Mono<Void> insertOrderUnit(UUID restaurantId, UUID orderId, CartItem item) {
    UUID unitId = UUID.randomUUID();
    return db.sql("INSERT INTO order_unit(id,restaurante_id,order_id,unit_number,dish_name_snapshot,variant_name_snapshot,base_price_snapshot,subtotal) VALUES(:id,:r,:order,:number,:dish,:variant,:price,:subtotal)")
      .bind("id", unitId).bind("r", restaurantId).bind("order", orderId).bind("number", item.unitNumber()).bind("dish", item.dish()).bind("variant", item.variant()).bind("price", item.basePrice()).bind("subtotal", item.subtotal()).fetch().rowsUpdated()
      .thenMany(Flux.fromIterable(item.options()).concatMap(option -> db.sql("INSERT INTO order_unit_option(id,restaurante_id,order_unit_id,option_type,name_snapshot,surcharge_snapshot) VALUES(:id,:r,:unit,:type,:name,:amount)")
        .bind("id", UUID.randomUUID()).bind("r", restaurantId).bind("unit", unitId).bind("type", option.type()).bind("name", option.name()).bind("amount", option.surcharge()).fetch().rowsUpdated())).then();
  }
  private Mono<Void> audit(UUID restaurantId, String action, UUID entityId, UUID correlation) { return db.sql("INSERT INTO audit_log(id,restaurante_id,action,entity_type,entity_id,correlation_id) VALUES(:id,:r,:action,'ORDER',:entity,:corr)").bind("id", UUID.randomUUID()).bind("r", restaurantId).bind("action", action).bind("entity", entityId).bind("corr", correlation).fetch().rowsUpdated().then(); }
  private static BigDecimal sum(List<CartItem> items) { return items.stream().map(CartItem::subtotal).reduce(ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP); }
  private static String normalizedMode(String value) { String mode = value == null ? "" : value.trim().toUpperCase(); if (!"PICKUP".equals(mode) && !"DELIVERY".equals(mode)) throw new ApiException(HttpStatus.BAD_REQUEST, "FULFILLMENT_REQUIRED", "Elige retiro o entrega."); return mode; }
  private static String required(String value, String code, String message, int max) { String text = value == null ? "" : value.trim(); if (text.isBlank()) throw new ApiException(HttpStatus.BAD_REQUEST, code, message); if (text.length() > max) throw new ApiException(HttpStatus.BAD_REQUEST, "CART_FIELD_TOO_LONG", "Uno de los datos supera el tamaño permitido."); return text; }
  private static String optional(String value, int max) { String text = value == null ? "" : value.trim(); if (text.length() > max) throw new ApiException(HttpStatus.BAD_REQUEST, "CART_FIELD_TOO_LONG", "Uno de los datos supera el tamaño permitido."); return text.isBlank() ? null : text; }
  private static boolean validName(String value) { return value != null && value.matches("(?U)^[\\p{L}][\\p{L} .'-]{1,119}$"); }
  private static String money(BigDecimal amount) { return amount.setScale(2, RoundingMode.HALF_UP).toPlainString(); }
  private static String normalize(String value) { return Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim(); }
}
