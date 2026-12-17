package ec.edu.ups.restaurant.agente;

import static org.assertj.core.api.Assertions.assertThat;

import ec.edu.ups.restaurant.agente.AgentToolExecutor.ToolContext;
import ec.edu.ups.restaurant.agente.AgentToolExecutor.ToolExecution;
import ec.edu.ups.restaurant.agente.ConversationCartService.ConfirmationText;
import ec.edu.ups.restaurant.support.IntegrationTest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;

/** Cada función del agente contra PostgreSQL real, con los datos ficticios de Mar Azul y Sierra Verde. */
class AgentToolExecutorIntegrationTest extends IntegrationTest {
  private static final UUID MAR_AZUL = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID SIERRA_VERDE = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final String ENCEBOLLADO = "11111111-1111-1111-1111-111111111301";

  @Autowired AgentToolExecutor executor;
  @Autowired ConversationCartService carts;

  @BeforeEach
  void openEveryDay() {
    openEveryDay(MAR_AZUL);
  }

  @Test
  void addsDifferentlyConfiguredUnitsInOneCall() {
    ToolContext context = context(ADMIN, MAR_AZUL, "Dos encebollados, uno sin cebolla y otro normal, y una limonada");
    ToolExecution execution = call(context, "agregar_unidades", """
        {"items":[{"plato":"encebollado","variante":null,"cantidad":1,"extras":[],"sin":["cebolla"]},
                  {"plato":"Encebollado clásico","variante":null,"cantidad":1,"extras":[],"sin":[]},
                  {"plato":"limonadas","variante":null,"cantidad":1,"extras":[],"sin":[]}]}""");

    assertThat(execution.result().ok()).isTrue();
    assertThat(execution.result().codigo()).isEqualTo("OK");
    List<Map<String, Object>> units = units(execution);
    assertThat(units).extracting(unit -> unit.get("plato")).containsExactly("Encebollado clásico", "Encebollado clásico", "Limonada");
    assertThat(units.get(0).get("sin")).isEqualTo(List.of("Cebolla"));
    assertThat(units.get(1)).doesNotContainKey("sin");
    assertThat(execution.result().datos().get("unidades_agregadas")).isEqualTo(List.of(1, 2, 3));
    assertThat(cart(execution).get("total")).isEqualTo("12.50");
    assertThat(execution.summaryFingerprint()).isNull();
  }

  @Test
  void withoutAnOptionalExtraIsNeverStoredAsARemovedIngredient() {
    ToolContext context = context(ADMIN, MAR_AZUL, "Un encebollado sin yuca");
    ToolExecution execution = call(context, "agregar_unidades", """
        {"items":[{"plato":"Encebollado clásico","variante":null,"cantidad":1,"extras":[],"sin":["yuca"]}]}""");

    assertThat(execution.result().ok()).isTrue();
    assertThat(units(execution).getFirst()).doesNotContainKeys("sin", "extras");
    assertThat(execution.result().datos().get("avisos")).asList().singleElement()
        .satisfies(notice -> assertThat(map(notice)).containsEntry("codigo", "EXTRA_NO_INCLUIDO").containsEntry("valor", "Porción de yuca"));
    Long removedYuca = db.sql("SELECT count(*) n FROM conversation_cart_item_option o JOIN conversation_cart_item i ON i.id=o.cart_item_id "
        + "JOIN conversation_cart c ON c.id=i.cart_id WHERE c.conversation_id=:c AND o.option_type='REMOVED_INGREDIENT'")
        .bind("c", context.conversationId()).map((row, meta) -> row.get("n", Long.class)).one().block();
    assertThat(removedYuca).isZero();
  }

  @Test
  void invalidUnitsChangeNothingAndOfferVerifiedAlternatives() {
    ToolContext context = context(ADMIN, MAR_AZUL, "Una limonada y una pizza");
    ToolExecution unknown = call(context, "agregar_unidades", """
        {"items":[{"plato":"Limonada","variante":null,"cantidad":1,"extras":[],"sin":[]},
                  {"plato":"Pizza hawaiana","variante":null,"cantidad":1,"extras":[],"sin":[]}]}""");
    assertThat(unknown.result().ok()).isFalse();
    assertThat(unknown.result().codigo()).isEqualTo("PLATO_NO_ENCONTRADO");
    assertThat(unknown.result().errores().getFirst().item()).isEqualTo(1);
    assertThat(unknown.result().errores().getFirst().candidatos()).contains("Encebollado clásico", "Limonada");

    ToolExecution notRemovable = call(context, "agregar_unidades", """
        {"items":[{"plato":"Encebollado clásico","variante":null,"cantidad":1,"extras":[],"sin":["arroz"]}]}""");
    assertThat(notRemovable.result().codigo()).isEqualTo("OPCION_NO_PERMITIDA");
    assertThat(notRemovable.result().errores().getFirst().candidatos()).containsExactlyInAnyOrder("Cebolla", "Pescado");

    ToolExecution tooMany = call(context, "agregar_unidades", """
        {"items":[{"plato":"Limonada","variante":null,"cantidad":25,"extras":[],"sin":[]}]}""");
    assertThat(tooMany.result().codigo()).isEqualTo("CANTIDAD_INVALIDA");

    assertThat(units(call(context, "ver_carrito", "{}"))).isEmpty();
  }

  @Test
  void soldOutDishIsNotAddedAndAlternativesAreOffered() {
    Map<String, Object> created = as(ADMIN).post().uri("/api/v1/admin/dishes").bodyValue(Map.of(
            "categoryId", "11111111-1111-1111-1111-111111111202", "name", "Batido agotado ficticio", "description", "Prueba", "active", true,
            "variants", List.of(Map.of("presentationId", "11111111-1111-1111-1111-111111113002", "price", 2.00, "active", true))))
        .exchange().expectStatus().isCreated().expectBody(new ParameterizedTypeReference<Map<String, Object>>() {}).returnResult().getResponseBody();
    db.sql("UPDATE availability SET sold_out=true WHERE variant_id IN (SELECT id FROM sellable_variant WHERE dish_id=:d)")
        .bind("d", UUID.fromString((String) created.get("id"))).fetch().rowsUpdated().block();
    ToolContext context = context(ADMIN, MAR_AZUL, "Un batido agotado ficticio");

    ToolExecution execution = call(context, "agregar_unidades", """
        {"items":[{"plato":"Batido agotado ficticio","variante":null,"cantidad":1,"extras":[],"sin":[]}]}""");

    assertThat(execution.result().codigo()).isEqualTo("NO_DISPONIBLE");
    assertThat(execution.result().errores().getFirst().candidatos()).contains("Encebollado clásico").doesNotContain("Batido agotado ficticio");
    assertThat(units(call(context, "ver_carrito", "{}"))).isEmpty();
  }

  @Test
  void editsOneUnitWithoutDuplicatingIt() {
    ToolContext context = context(ADMIN, MAR_AZUL, "Un encebollado con camarón");
    call(context, "agregar_unidades", """
        {"items":[{"plato":"Encebollado clásico","variante":null,"cantidad":1,"extras":["camarón extra"],"sin":[]}]}""");

    ToolExecution edited = call(context, "editar_unidad", """
        {"unidad":1,"agregar_extras":[],"quitar_extras":["Camarón"],"sin":["pescado"],"restaurar":[]}""");
    assertThat(edited.result().codigo()).isEqualTo("OK");
    assertThat(units(edited)).singleElement().satisfies(unit -> {
      assertThat(unit.get("sin")).isEqualTo(List.of("Pescado"));
      assertThat(unit).doesNotContainKey("extras");
      assertThat(unit.get("subtotal")).isEqualTo("5.50");
    });

    ToolExecution noYuca = call(context, "editar_unidad", """
        {"unidad":1,"agregar_extras":[],"quitar_extras":[],"sin":["yuca"],"restaurar":[]}""");
    assertThat(noYuca.result().codigo()).isEqualTo("SIN_CAMBIOS");
    assertThat(noYuca.result().datos().get("avisos")).asList().hasSize(1);

    ToolExecution restored = call(context, "editar_unidad", """
        {"unidad":1,"agregar_extras":[],"quitar_extras":[],"sin":[],"restaurar":["pescado"]}""");
    assertThat(units(restored).getFirst()).doesNotContainKey("sin");

    ToolExecution missing = call(context, "editar_unidad", """
        {"unidad":7,"agregar_extras":[],"quitar_extras":[],"sin":["cebolla"],"restaurar":[]}""");
    assertThat(missing.result().codigo()).isEqualTo("UNIDAD_NO_ENCONTRADA");
    assertThat(missing.result().errores().getFirst().candidatos()).containsExactly("1: Encebollado clásico");
  }

  @Test
  void partialFulfillmentAsksOnlyForWhatIsMissingAndInvalidDataChangesNothing() {
    ToolContext context = context(ADMIN, MAR_AZUL, "A domicilio y agrégame una limonada");
    call(context, "agregar_unidades", """
        {"items":[{"plato":"Limonada","variante":null,"cantidad":1,"extras":[],"sin":[]}]}""");

    ToolExecution partial = call(context, "registrar_entrega", """
        {"modalidad":"ENTREGA","nombre":null,"direccion":null,"referencia":null,"hora_retiro":null}""");
    assertThat(partial.result().codigo()).isEqualTo("FALTAN_DATOS");
    assertThat(partial.result().datos().get("faltan")).isEqualTo(List.of("nombre", "direccion"));
    assertThat(cart(partial)).containsEntry("modalidad", "ENTREGA").containsEntry("tarifa_entrega", "2.00");
    assertThat(partial.summaryFingerprint()).isNull();

    ToolExecution badName = call(context, "registrar_entrega", """
        {"modalidad":null,"nombre":"12345","direccion":"Av. Solano y 12 de Abril","referencia":null,"hora_retiro":null}""");
    assertThat(badName.result().codigo()).isEqualTo("NOMBRE_INVALIDO");
    assertThat(call(context, "ver_carrito", "{}").result().datos().get("carrito")).asInstanceOf(
        org.assertj.core.api.InstanceOfAssertFactories.MAP).doesNotContainKey("direccion");

    ToolExecution badHour = call(context, "registrar_entrega", """
        {"modalidad":"RETIRO","nombre":null,"direccion":null,"referencia":null,"hora_retiro":"1pm"}""");
    assertThat(badHour.result().codigo()).isEqualTo("HORA_INVALIDA");
  }

  @Test
  void removingAUnitAndSwitchingToPickupKeepsTheNameAndDropsTheAddress() {
    ToolContext context = context(ADMIN, MAR_AZUL, "Quiero un encebollado sin cebolla y una limonada, para domicilio. Soy Ana");
    call(context, "agregar_unidades", """
        {"items":[{"plato":"Encebollado clásico","variante":null,"cantidad":1,"extras":[],"sin":["cebolla"]},
                  {"plato":"Limonada","variante":null,"cantidad":1,"extras":[],"sin":[]}]}""");
    ToolExecution delivery = call(context, "registrar_entrega", """
        {"modalidad":"ENTREGA","nombre":"Ana","direccion":"Av. Solano y 12 de Abril","referencia":null,"hora_retiro":null}""");
    assertThat(delivery.result().codigo()).isEqualTo("LISTO_PARA_CONFIRMAR");
    assertThat(delivery.summaryFingerprint()).hasSize(64);
    assertThat(map(delivery.result().datos().get("resumen"))).containsEntry("total", "9.00").containsEntry("estado", "LISTO_PARA_CONFIRMAR");

    ToolExecution removed = call(context, "quitar_unidades", "{\"unidades\":[2]}");
    assertThat(cart(removed)).containsEntry("modalidad", "ENTREGA").containsEntry("nombre", "Ana").containsEntry("total", "7.50");

    ToolExecution pickup = call(context, "registrar_entrega", """
        {"modalidad":"RETIRO","nombre":null,"direccion":null,"referencia":null,"hora_retiro":"13:30"}""");
    assertThat(pickup.result().codigo()).isEqualTo("LISTO_PARA_CONFIRMAR");
    Map<String, Object> summary = map(pickup.result().datos().get("resumen"));
    assertThat(summary).containsEntry("modalidad", "RETIRO").containsEntry("nombre", "Ana").containsEntry("hora_retiro", "13:30")
        .containsEntry("total", "5.50").doesNotContainKeys("direccion", "tarifa_entrega");
    assertThat(pickup.summaryFingerprint()).isNotEqualTo(delivery.summaryFingerprint());

    ToolExecution replaced = call(context, "reemplazar_carrito", """
        {"items":[{"plato":"Limonada","variante":null,"cantidad":2,"extras":[],"sin":[]}]}""");
    assertThat(units(replaced)).extracting(unit -> unit.get("unidad")).containsExactly(1, 2);
    assertThat(cart(replaced)).containsEntry("modalidad", "RETIRO").containsEntry("hora_retiro", "13:30");

    ToolExecution unknownUnit = call(context, "quitar_unidades", "{\"unidades\":[9]}");
    assertThat(unknownUnit.result().codigo()).isEqualTo("UNIDAD_NO_ENCONTRADA");

    ToolExecution empty = call(context, "quitar_unidades", "{\"unidades\":[1,2]}");
    assertThat(cart(empty)).doesNotContainKeys("modalidad", "nombre").containsEntry("faltan", List.of("unidades", "modalidad", "nombre"));
  }

  @Test
  void confirmationRequiresTheCurrentSummaryAlreadyShownAndExplicitConsent() {
    ToolContext first = context(ADMIN, MAR_AZUL, "Una limonada para retirar a las 13:30, soy Ana");
    call(first, "agregar_unidades", """
        {"items":[{"plato":"Limonada","variante":null,"cantidad":1,"extras":[],"sin":[]}]}""");
    ToolExecution ready = call(first, "registrar_entrega", """
        {"modalidad":"RETIRO","nombre":"Ana","direccion":null,"referencia":null,"hora_retiro":"13:30"}""");

    assertThat(call(first, "confirmar_pedido", "{}").result().codigo()).isEqualTo("RESUMEN_NO_MOSTRADO");

    UUID summaryReply = message(first.conversationId(), "AGENT", "Resumen: Limonada, total $1.50. ¿Confirmas?");
    carts.markSummaryShown(MAR_AZUL, first.conversationId(), ready.summaryFingerprint(), summaryReply).block();
    message(first.conversationId(), "AGENT", "¿Algo más?");
    ToolContext lateYes = next(first, "sí");
    assertThat(call(lateYes, "confirmar_pedido", "{}").result().codigo()).isEqualTo("CONFIRMACION_NO_EXPLICITA");

    ToolContext changed = next(first, "agrega otra limonada");
    call(changed, "agregar_unidades", """
        {"items":[{"plato":"Limonada","variante":null,"cantidad":1,"extras":[],"sin":[]}]}""");
    ToolContext staleConfirm = next(first, "confirmo");
    assertThat(call(staleConfirm, "confirmar_pedido", "{}").result().codigo()).isEqualTo("RESUMEN_DESACTUALIZADO");

    ToolExecution refreshed = call(staleConfirm, "preparar_resumen", "{}");
    assertThat(refreshed.result().codigo()).isEqualTo("RESUMEN_LISTO");
    UUID refreshedReply = message(first.conversationId(), "AGENT", "Resumen: 2 limonadas, total $3.00. ¿Confirmas?");
    carts.markSummaryShown(MAR_AZUL, first.conversationId(), refreshed.summaryFingerprint(), refreshedReply).block();

    Long before = orders();
    ToolContext explicit = next(first, "Sí, confirmo el pedido");
    ToolExecution created = call(explicit, "confirmar_pedido", "{}");
    assertThat(created.result().codigo()).isEqualTo("PEDIDO_CREADO");
    assertThat((String) created.result().datos().get("pedido")).startsWith("PED-");
    ToolExecution again = call(next(first, "confirmo"), "confirmar_pedido", "{}");
    assertThat(again.result().codigo()).isEqualTo("YA_CONFIRMADO");
    assertThat(again.result().datos().get("pedido")).isEqualTo(created.result().datos().get("pedido"));
    assertThat(orders()).isEqualTo(before + 1);

    ToolExecution status = call(next(first, "¿ya está listo mi pedido?"), "estado_pedido", "{}");
    assertThat(status.result().codigo()).isEqualTo("OK");
    assertThat(map(((List<?>) status.result().datos().get("pedidos")).getFirst()))
        .containsEntry("pedido", created.result().datos().get("pedido")).containsEntry("estado", "PENDIENTE_DE_ACEPTACION");

    // El mismo chat puede hacer un pedido nuevo; el anterior queda intacto en Pedidos.
    assertThat(call(explicit, "quitar_unidades", "{\"unidades\":[1]}").result().codigo()).isEqualTo("CARRITO_ENVIADO");
    ToolExecution nextOrder = call(next(first, "quiero otra limonada"), "agregar_unidades", """
        {"items":[{"plato":"Limonada","variante":null,"cantidad":1,"extras":[],"sin":[]}]}""");
    assertThat(nextOrder.result().codigo()).isEqualTo("OK");
    assertThat(nextOrder.result().datos().get("avisos")).asList().singleElement()
        .satisfies(notice -> assertThat(map(notice)).containsEntry("codigo", "PEDIDO_ANTERIOR_ENVIADO").containsEntry("valor", created.result().datos().get("pedido")));
    assertThat(cart(nextOrder)).containsEntry("estado", "ABIERTO").doesNotContainKeys("nombre", "modalidad", "pedido");
    assertThat(units(nextOrder)).extracting(unit -> unit.get("unidad")).containsExactly(1);
    assertThat(orders()).isEqualTo(before + 1);
  }

  @Test
  void pickupOutsideOpeningHoursAndVagueAddressesAreRejectedWithoutChanges() {
    ToolContext context = context(ADMIN, MAR_AZUL, "Una limonada para retirar a las 3 de la mañana");
    call(context, "agregar_unidades", """
        {"items":[{"plato":"Limonada","variante":null,"cantidad":1,"extras":[],"sin":[]}]}""");

    ToolExecution night = call(context, "registrar_entrega", """
        {"modalidad":"RETIRO","nombre":"Ana","direccion":null,"referencia":null,"hora_retiro":"03:00"}""");
    assertThat(night.result().codigo()).isEqualTo("HORA_FUERA_DE_HORARIO");
    assertThat(night.result().errores().getFirst().candidatos()).isNotEmpty();
    assertThat(map(call(context, "ver_carrito", "{}").result().datos().get("carrito"))).doesNotContainKeys("hora_retiro", "nombre", "modalidad");

    ToolExecution vague = call(context, "registrar_entrega", """
        {"modalidad":"ENTREGA","nombre":"Ana","direccion":"a mi casa","referencia":null,"hora_retiro":null}""");
    assertThat(vague.result().codigo()).isEqualTo("DIRECCION_IMPRECISA");
    ToolExecution precise = call(context, "registrar_entrega", """
        {"modalidad":"ENTREGA","nombre":"Ana","direccion":"Calle Larga 7-45 y Benigno Malo","referencia":null,"hora_retiro":null}""");
    assertThat(precise.result().codigo()).isEqualTo("LISTO_PARA_CONFIRMAR");
  }

  @Test
  void configuredPreparationInstructionsAreKeptPerUnitAndOthersAreRejected() {
    ToolContext context = context(ADMIN, MAR_AZUL, "Un encebollado con ají aparte");
    ToolExecution added = call(context, "agregar_unidades", """
        {"items":[{"plato":"Encebollado clásico","variante":null,"cantidad":1,"extras":[],"sin":[],"instrucciones":["ají aparte"]}]}""");
    assertThat(added.result().codigo()).isEqualTo("OK");
    assertThat(units(added).getFirst().get("indicaciones")).isEqualTo(List.of("Ají aparte"));

    ToolExecution unknown = call(context, "agregar_unidades", """
        {"items":[{"plato":"Encebollado clásico","variante":null,"cantidad":1,"extras":[],"sin":[],"instrucciones":["bien cocido"]}]}""");
    assertThat(unknown.result().codigo()).isEqualTo("OPCION_NO_PERMITIDA");
    assertThat(unknown.result().errores().getFirst().candidatos()).containsExactly("Ají aparte");

    ToolExecution removed = call(context, "editar_unidad", """
        {"unidad":1,"agregar_extras":[],"quitar_extras":[],"sin":[],"restaurar":[],"agregar_instrucciones":[],"quitar_instrucciones":["ají aparte"]}""");
    assertThat(units(removed).getFirst()).doesNotContainKey("indicaciones");
    assertThat(units(removed)).hasSize(1);
    assertThat(map(call(context, "ver_plato", "{\"plato\":\"encebollado\"}").result().datos().get("plato")).get("indicaciones"))
        .isEqualTo(List.of("Ají aparte"));
    assertThat(call(context, "estado_pedido", "{}").result().codigo()).isEqualTo("SIN_PEDIDOS");
  }

  @Test
  void aShortYesConfirmsOnlyRightAfterTheSummary() {
    ToolContext context = context(ADMIN, MAR_AZUL, "Una limonada");
    call(context, "agregar_unidades", """
        {"items":[{"plato":"Limonada","variante":null,"cantidad":1,"extras":[],"sin":[]}]}""");
    ToolExecution ready = call(context, "registrar_entrega", """
        {"modalidad":"RETIRO","nombre":"Luis","direccion":null,"referencia":null,"hora_retiro":"14:00"}""");
    UUID summaryReply = message(context.conversationId(), "AGENT", "Resumen con total $1.50. ¿Confirmas?");
    carts.markSummaryShown(MAR_AZUL, context.conversationId(), ready.summaryFingerprint(), summaryReply).block();

    assertThat(call(next(context, "Sí"), "confirmar_pedido", "{}").result().codigo()).isEqualTo("PEDIDO_CREADO");
  }

  @Test
  void classifiesConfirmationTextDeterministically() {
    assertThat(ConversationCartService.confirmationText("Sí, confirmo el pedido")).isEqualTo(ConfirmationText.EXPLICIT);
    assertThat(ConversationCartService.confirmationText("confirmar")).isEqualTo(ConfirmationText.EXPLICIT);
    assertThat(ConversationCartService.confirmationText("sí")).isEqualTo(ConfirmationText.SHORT_YES);
    assertThat(ConversationCartService.confirmationText("Dale, por favor")).isEqualTo(ConfirmationText.SHORT_YES);
    assertThat(ConversationCartService.confirmationText("sí, pero sin cebolla")).isEqualTo(ConfirmationText.NONE);
    assertThat(ConversationCartService.confirmationText("¿qué lleva el encebollado?")).isEqualTo(ConfirmationText.NONE);
  }

  @Test
  void readingFunctionsNeverChangeTheCart() {
    ToolContext context = context(ADMIN, MAR_AZUL, "¿Qué lleva el encebollado?");
    ToolExecution dish = call(context, "ver_plato", "{\"plato\":\"encebollado\"}");
    assertThat(dish.result().codigo()).isEqualTo("OK");
    Map<String, Object> data = map(dish.result().datos().get("plato"));
    assertThat(data.get("nombre")).isEqualTo("Encebollado clásico");
    assertThat(data.get("retirables")).asList().containsExactlyInAnyOrder("Cebolla", "Pescado");
    assertThat(data.get("extras")).asList().hasSize(2);

    assertThat(call(context, "buscar_menu", "{\"consulta\":\"encebollado\"}").result().datos()).containsKey("platos");
    ToolExecution nothing = call(context, "buscar_menu", "{\"consulta\":\"sushi tempura\"}");
    assertThat(nothing.result().codigo()).isEqualTo("SIN_COINCIDENCIAS");
    assertThat(nothing.result().datos()).containsKey("menu_disponible");
    assertThat(call(context, "buscar_menu", "{\"consulta\":\"menú\"}").result().codigo()).isEqualTo("OK");
    assertThat(call(context, "ver_plato", "{\"plato\":\"pizza\"}").result().codigo()).isEqualTo("PLATO_NO_ENCONTRADO");

    ToolExecution state = call(context, "estado_operativo", "{}");
    assertThat(state.result().datos()).containsEntry("entrega_disponible", true)
        .containsEntry("tarifa_entrega", "2.00");
    assertThat(units(call(context, "ver_carrito", "{}"))).isEmpty();
  }

  @Test
  void handoffSuspendsTheAgentAndInvalidCallsAreReportedAsData() {
    ToolContext context = context(ADMIN, MAR_AZUL, "Quiero hablar con una persona");
    assertThat(call(context, "agregar_unidades", "{}").result().codigo()).isEqualTo("ARGUMENTOS_INVALIDOS");
    assertThat(call(context, "agregar_unidades", "{no es json").result().codigo()).isEqualTo("ARGUMENTOS_INVALIDOS");
    assertThat(call(context, "borrar_todo", "{}").result().codigo()).isEqualTo("FUNCION_DESCONOCIDA");

    ToolExecution handoff = call(context, "derivar_a_persona", "{\"motivo\":\"El cliente pidió hablar con una persona\"}");
    assertThat(handoff.result().codigo()).isEqualTo("DERIVADO");
    assertThat(handoff.handoff()).isTrue();
    String mode = db.sql("SELECT control_mode FROM conversation WHERE id=:c").bind("c", context.conversationId())
        .map((row, meta) -> row.get("control_mode", String.class)).one().block();
    assertThat(mode).isEqualTo("HUMAN");
    Long open = db.sql("SELECT count(*) n FROM human_handoff WHERE conversation_id=:c AND status='OPEN'").bind("c", context.conversationId())
        .map((row, meta) -> row.get("n", Long.class)).one().block();
    assertThat(open).isEqualTo(1);
  }

  @Test
  void anotherRestaurantCannotOrderFromMarAzul() {
    openEveryDay(SIERRA_VERDE);
    ToolContext context = context(OTHER_ADMIN, SIERRA_VERDE, "Un encebollado");
    ToolExecution execution = call(context, "agregar_unidades", """
        {"items":[{"plato":"Encebollado clásico","variante":null,"cantidad":1,"extras":[],"sin":[]}]}""");
    assertThat(execution.result().codigo()).isEqualTo("PLATO_NO_ENCONTRADO");
    assertThat(execution.result().errores().getFirst().candidatos()).contains("Sopa serrana").doesNotContain("Encebollado clásico", "Limonada");
  }

  @Test
  void closedTodayBlocksOrderChangesButStillAllowsMenuAndScheduleQuestions() {
    int today = ZonedDateTime.now(ZoneId.of("America/Guayaquil")).getDayOfWeek().getValue() % 7;
    UUID closed = UUID.randomUUID();
    db.sql("INSERT INTO opening_hours(id,restaurante_id,day_of_week,closed) VALUES(:id,:r,:day,true)")
        .bind("id", closed).bind("r", MAR_AZUL).bind("day", today).fetch().rowsUpdated().block();
    try {
      ToolContext context = context(ADMIN, MAR_AZUL, "Quiero un encebollado");
      ToolExecution blocked = call(context, "agregar_unidades", """
          {"items":[{"plato":"Encebollado clásico","variante":null,"cantidad":1,"extras":[],"sin":[]}]}""");
      assertThat(blocked.result().codigo()).isEqualTo("FUERA_DE_HORARIO");
      assertThat(blocked.result().datos()).containsEntry("pedidos_disponibles_ahora", false);
      assertThat(units(call(context, "ver_carrito", "{}"))).isEmpty();
      assertThat(call(context, "ver_plato", "{\"plato\":\"encebollado\"}").result().codigo()).isEqualTo("OK");
      assertThat(call(context, "estado_operativo", "{}").result().datos())
          .containsEntry("pedidos_disponibles_ahora", false);
    } finally {
      db.sql("DELETE FROM opening_hours WHERE id=:id").bind("id", closed).fetch().rowsUpdated().block();
    }
  }

  private ToolContext context(String admin, UUID restaurant, String text) {
    var conversation = as(admin).post().uri("/api/v1/admin/rag-test/conversations").exchange()
        .expectStatus().isCreated().expectBody(RagTestChatController.ChatState.class).returnResult().getResponseBody();
    assertThat(conversation).isNotNull();
    UUID message = message(conversation.id(), "CUSTOMER", text);
    return new ToolContext(restaurant, conversation.id(), message, UUID.randomUUID(), text);
  }

  @Test
  void dishToolUsesRegisteredIngredientsAndSignalsWhenTheyAreMissing() {
    String original = db.sql("SELECT informational_ingredients FROM dish WHERE id=:id AND restaurante_id=:r")
      .bind("id", UUID.fromString(ENCEBOLLADO)).bind("r", MAR_AZUL)
      .map((row, meta) -> row.get("informational_ingredients", String.class)).one().block();
    ToolContext context = context(ADMIN, MAR_AZUL, "¿Qué lleva el encebollado?");
    try {
      db.sql("UPDATE dish SET informational_ingredients='Pescado, cilantro y limón' WHERE id=:id AND restaurante_id=:r")
        .bind("id", UUID.fromString(ENCEBOLLADO)).bind("r", MAR_AZUL).fetch().rowsUpdated().block();
      Map<String, Object> known = map(call(context, "ver_plato", "{\"plato\":\"encebollado\"}").result().datos().get("plato"));
      assertThat(known).containsEntry("ingredientes", "Pescado, cilantro y limón").containsEntry("ingredientes_registrados", true);
      db.sql("UPDATE dish SET informational_ingredients='' WHERE id=:id AND restaurante_id=:r")
        .bind("id", UUID.fromString(ENCEBOLLADO)).bind("r", MAR_AZUL).fetch().rowsUpdated().block();
      Map<String, Object> missing = map(call(context, "ver_plato", "{\"plato\":\"encebollado\"}").result().datos().get("plato"));
      assertThat(missing).containsEntry("ingredientes_registrados", false);
    } finally {
      db.sql("UPDATE dish SET informational_ingredients=:ingredients WHERE id=:id AND restaurante_id=:r")
        .bind("ingredients", original == null ? "" : original).bind("id", UUID.fromString(ENCEBOLLADO)).bind("r", MAR_AZUL)
        .fetch().rowsUpdated().block();
    }
  }

  private ToolContext next(ToolContext previous, String text) {
    UUID message = message(previous.conversationId(), "CUSTOMER", text);
    return new ToolContext(previous.restaurantId(), previous.conversationId(), message, UUID.randomUUID(), text);
  }

  private UUID message(UUID conversation, String author, String body) {
    UUID id = UUID.randomUUID();
    db.sql("INSERT INTO conversation_message(id,restaurante_id,conversation_id,author_type,body,correlation_id) "
            + "SELECT :id,restaurante_id,id,:author,:body,:corr FROM conversation WHERE id=:c")
        .bind("id", id).bind("author", author).bind("body", body).bind("corr", UUID.randomUUID()).bind("c", conversation)
        .fetch().rowsUpdated().block();
    return id;
  }

  private Long orders() {
    return db.sql("SELECT count(*) n FROM customer_order").map((row, meta) -> row.get("n", Long.class)).one().block();
  }

  private ToolExecution call(ToolContext context, String tool, String arguments) {
    return executor.execute(context, tool, arguments).block();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> map(Object value) {
    return (Map<String, Object>) value;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> cart(ToolExecution execution) {
    Map<String, Object> data = execution.result().datos();
    return (Map<String, Object>) (data.containsKey("carrito") ? data.get("carrito") : data.get("resumen"));
  }

  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> units(ToolExecution execution) {
    return (List<Map<String, Object>>) cart(execution).get("unidades");
  }
}
