package ec.edu.ups.restaurant.agente;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ToolDefinition;
import java.util.List;
import java.util.Set;

/**
 * Funciones que el modelo puede pedir. Los esquemas son estrictos: todas las propiedades son requeridas, las
 * opcionales admiten null y no hay propiedades adicionales. El restaurante y la conversación nunca son argumentos.
 */
public final class AgentTools {
  public static final Set<String> MUTATING = Set.of("agregar_unidades", "editar_unidad", "quitar_unidades",
      "reemplazar_carrito", "registrar_entrega", "confirmar_pedido", "derivar_a_persona",
      "elegir_pago", "avisar_pago");

  private static final String EMPTY = """
      {"type":"object","properties":{},"required":[],"additionalProperties":false}""";
  private static final String ITEMS = """
      {"type":"array","description":"Unidades a pedir; una entrada por cada configuración distinta.","items":{"type":"object","properties":{
        "plato":{"type":"string","description":"Nombre del plato tal como aparece en el menú."},
        "variante":{"type":["string","null"],"description":"Presentación; null si el plato tiene una sola disponible."},
        "cantidad":{"type":"integer","description":"Unidades idénticas con esta configuración, de 1 a 20."},
        "extras":{"type":"array","items":{"type":"string"},"description":"Extras con recargo que el cliente pidió agregar."},
        "sin":{"type":"array","items":{"type":"string"},"description":"Ingredientes que el cliente no quiere."},
        "instrucciones":{"type":"array","items":{"type":"string"},"description":"Indicaciones de preparación configuradas en el plato, como «Ají aparte»."}
      },"required":["plato","variante","cantidad","extras","sin","instrucciones"],"additionalProperties":false}}""";

  public static final List<ToolDefinition> DEFINITIONS = List.of(
      tool("buscar_menu", "Busca platos del menú por nombre, ingrediente o categoría. Úsala para recomendar u orientar.", """
          {"type":"object","properties":{"consulta":{"type":"string","description":"Texto a buscar, por ejemplo «pescado» o «bebidas»."}},
           "required":["consulta"],"additionalProperties":false}"""),
      tool("ver_plato", "Devuelve precio vigente, disponibilidad, ingredientes, extras e ingredientes retirables de un plato.", """
          {"type":"object","properties":{"plato":{"type":"string","description":"Nombre del plato."}},
           "required":["plato"],"additionalProperties":false}"""),
      tool("ver_carrito", "Devuelve el carrito actual con sus unidades numeradas, total y datos de entrega o retiro.", EMPTY),
      tool("agregar_unidades", "Agrega unidades al carrito. Todo o nada: si una unidad no es válida no se agrega ninguna.",
          "{\"type\":\"object\",\"properties\":{\"items\":" + ITEMS + "},\"required\":[\"items\"],\"additionalProperties\":false}"),
      tool("editar_unidad", "Cambia las opciones de una unidad del carrito sin duplicarla.", """
          {"type":"object","properties":{
            "unidad":{"type":"integer","description":"Número de unidad según el carrito."},
            "agregar_extras":{"type":"array","items":{"type":"string"}},
            "quitar_extras":{"type":"array","items":{"type":"string"}},
            "sin":{"type":"array","items":{"type":"string"},"description":"Ingredientes que ahora no quiere."},
            "restaurar":{"type":"array","items":{"type":"string"},"description":"Ingredientes retirados que vuelve a querer."},
            "agregar_instrucciones":{"type":"array","items":{"type":"string"}},
            "quitar_instrucciones":{"type":"array","items":{"type":"string"}}
          },"required":["unidad","agregar_extras","quitar_extras","sin","restaurar","agregar_instrucciones","quitar_instrucciones"],"additionalProperties":false}"""),
      tool("quitar_unidades", "Quita unidades del carrito por número. Conserva los datos de entrega o retiro.", """
          {"type":"object","properties":{"unidades":{"type":"array","items":{"type":"integer"}}},
           "required":["unidades"],"additionalProperties":false}"""),
      tool("reemplazar_carrito", "Sustituye todo el carrito cuando el cliente cambia de opinión («mejor solo…»). Conserva los datos de entrega o retiro.",
          "{\"type\":\"object\",\"properties\":{\"items\":" + ITEMS + "},\"required\":[\"items\"],\"additionalProperties\":false}"),
      tool("registrar_entrega", "Guarda modalidad y datos del cliente. Usa null para lo que no dijo. FALTAN_DATOS enumera los campos obligatorios pendientes; la referencia es opcional. Si todo queda completo devuelve el resumen.", """
          {"type":"object","properties":{
            "modalidad":{"type":["string","null"],"description":"RETIRO o ENTREGA (a domicilio)."},
            "nombre":{"type":["string","null"],"description":"Nombre de quien recibe o retira."},
            "direccion":{"type":["string","null"],"description":"Dirección de entrega."},
            "referencia":{"type":["string","null"],"description":"Referencia para encontrar la dirección."},
            "hora_retiro":{"type":["string","null"],"description":"Hora de retiro en formato 24 h HH:MM."}
          },"required":["modalidad","nombre","direccion","referencia","hora_retiro"],"additionalProperties":false}"""),
      tool("preparar_resumen", "Devuelve el resumen con total para que el cliente lo revise antes de confirmar.", EMPTY),
      tool("confirmar_pedido", "Envía la solicitud al restaurante. Solo funciona si el cliente ya vio el resumen vigente y lo confirmó.", EMPTY),
      tool("derivar_a_persona", "Pasa la conversación al personal del restaurante. El agente deja de responder.", """
          {"type":"object","properties":{"motivo":{"type":"string","description":"Motivo breve, sin datos personales."}},
           "required":["motivo"],"additionalProperties":false}"""),
      tool("estado_operativo", "Consulta la dirección del local para retiro y su enlace de Google Maps, si se reciben pedidos, la tarifa de entrega, la hora local y los horarios.", EMPTY),
      tool("estado_pedido", "Devuelve el estado real de los pedidos recientes del cliente: pendiente, aceptado, en preparación, listo, etc.", EMPTY),
      tool("consultar_pago", "Consulta importe, estado y cuentas para transferir tras la aceptación. Usa banco solo si el cliente pide un banco específico. No hay que elegir cuenta.", """
          {"type":"object","properties":{"pedido":{"type":["string","null"]},"banco":{"type":["string","null"],"description":"Nombre del banco solicitado o null para todas las cuentas"}},
           "required":["pedido","banco"],"additionalProperties":false}"""),
      tool("elegir_pago", "Registra transferencia o pago en el local para retiro; domicilio exige transferencia. Los datos bancarios solo se entregan después de la aceptación del restaurante.", """
          {"type":"object","properties":{"pedido":{"type":["string","null"]},"medio":{"type":"string","description":"TRANSFER o CASH"}},
           "required":["pedido","medio"],"additionalProperties":false}"""),
      tool("avisar_pago", "Solo si el cliente avisa espontáneamente que transfirió. Basta con enviar el comprobante para la revisión humana.", """
          {"type":"object","properties":{"pedido":{"type":["string","null"]}},"required":["pedido"],"additionalProperties":false}"""));

  private AgentTools() {}

  private static ToolDefinition tool(String name, String description, String schema) {
    try {
      JsonNode parameters = new ObjectMapper().readTree(schema);
      return new ToolDefinition(name, description, parameters);
    } catch (Exception invalid) {
      throw new IllegalStateException("Esquema inválido para " + name, invalid);
    }
  }
}
