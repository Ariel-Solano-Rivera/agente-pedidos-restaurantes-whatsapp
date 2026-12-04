package ec.edu.ups.restaurant.menurag;

import ec.edu.ups.restaurant.agente.LanguageModelPort.MenuFact;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/** Recuperación textual aislada por restaurante; los precios y la disponibilidad se calculan desde las tablas vigentes. */
@Service
public class MenuRagService {
  private static final Set<String> STOP_WORDS = Set.of(
      "algo", "como", "con", "del", "desde", "esta", "este", "hay", "menu", "para", "plato", "platos", "por", "que",
      "quiero", "sobre", "tiene", "tienen", "tienes", "una", "uno", "opcion", "opciones", "muestrame", "muestra", "mostrar",
      "ofrece", "ofrecen", "ofreces", "vende", "venden", "vendes", "recomienda", "recomiendas", "comer", "lista", "dame", "me", "hola", "buenas",
      "buenos", "dias", "tardes", "noches", "hey");

  private static final String MENU_DOCUMENTS = """
    docs AS (
      SELECT d.id,d.name,c.name category,COALESCE(d.description,'') description,COALESCE(d.informational_ingredients,'') ingredients,
        COALESCE(string_agg(DISTINCT (v.name || ': $' || v.price::text), ', ' ORDER BY (v.name || ': $' || v.price::text)), '') variants,
        COALESCE(string_agg(DISTINCT CASE WHEN e.active THEN (e.name || ': +$' || e.surcharge::text) END, ', '), '') extras,
        COALESCE(string_agg(DISTINCT CASE WHEN ri.removable THEN ri.name END, ', '), '') removable_ingredients,
        COALESCE(bool_or(v.active AND NOT a.sold_out AND (NOT a.tracked OR a.on_hand-a.reserved > 0)), false) available,
        unaccent(lower(concat_ws(' ',d.name,c.name,d.description,d.informational_ingredients,
          string_agg(DISTINCT v.name, ' '),string_agg(DISTINCT CASE WHEN e.active THEN e.name END, ' '),
          string_agg(DISTINCT CASE WHEN ri.removable THEN ri.name END, ' ')))) search_text
      FROM dish d
      JOIN category c ON c.id=d.category_id AND c.restaurante_id=d.restaurante_id
      JOIN sellable_variant v ON v.dish_id=d.id AND v.restaurante_id=d.restaurante_id
      JOIN availability a ON a.variant_id=v.id AND a.restaurante_id=v.restaurante_id
      LEFT JOIN extra_option e ON e.dish_id=d.id AND e.restaurante_id=d.restaurante_id
      LEFT JOIN removable_ingredient ri ON ri.dish_id=d.id AND ri.restaurante_id=d.restaurante_id
      WHERE d.restaurante_id=:r AND d.active=true
      GROUP BY d.id,d.name,c.name,d.description,d.informational_ingredients
    )
    """;

  private static final String SEARCH = """
    WITH terms AS (
      SELECT term FROM regexp_split_to_table(unaccent(lower(:q)), '[^a-z0-9áéíóúüñ]+') term
      WHERE char_length(term) >= 3
        AND term NOT IN ('algo','como','con','del','desde','esta','este','hay','menu','para','plato','platos','por','que','quiero','sobre','tiene','tienen','tienes','una','uno','opcion','opciones','muestrame','muestra','mostrar','ofrece','ofrecen','vende','venden','recomienda','recomiendas','comer','lista','dame','me')
    ),
    """ + MENU_DOCUMENTS + """
    , ranked AS (
      SELECT docs.*,
        COALESCE((SELECT count(*) FROM terms t WHERE docs.search_text LIKE '%' || t.term || '%' OR word_similarity(t.term,docs.search_text) >= 0.55),0) matches,
        COALESCE((SELECT max(word_similarity(t.term,docs.search_text)) FROM terms t),0) score
      FROM docs
    )
    SELECT name,category,description,ingredients,variants,extras,removable_ingredients,available
    FROM ranked WHERE matches > 0 OR similarity(search_text,unaccent(lower(:q))) >= 0.18
    ORDER BY matches DESC,score DESC,name LIMIT 5
    """;

  private static final String BROWSE = "WITH " + MENU_DOCUMENTS + """
    SELECT name,category,description,ingredients,variants,extras,removable_ingredients,available
    FROM docs
    ORDER BY available DESC,category,name LIMIT 5
    """;

  private final DatabaseClient db;

  public MenuRagService(DatabaseClient db) { this.db = db; }

  public Mono<List<MenuFact>> search(UUID restaurantId, String query) {
    return search(restaurantId, query, List.of());
  }

  /** Una pregunta general conserva el tema de la última consulta del cliente o muestra un resumen verificable del menú. */
  public Mono<List<MenuFact>> search(UUID restaurantId, String query, List<String> recentMessages) {
    if (query == null || query.isBlank()) return Mono.just(java.util.List.of());
    if (isGeneralMenuQuestion(query)) {
      String previousQuestion = lastSpecificCustomerQuestion(recentMessages);
      if (previousQuestion == null) return browse(restaurantId);
      return searchSpecific(restaurantId, previousQuestion)
        .flatMap(facts -> facts.isEmpty() ? browse(restaurantId) : Mono.just(facts));
    }
    // El canal solo atiende el menú: si una frase libre no coincide, igual ofrece opciones verificables en vez de dejar al agente sin contexto.
    return searchSpecific(restaurantId, query)
      .flatMap(facts -> facts.isEmpty() ? browse(restaurantId) : Mono.just(facts));
  }

  private Mono<List<MenuFact>> searchSpecific(UUID restaurantId, String query) {
    return db.sql(SEARCH).bind("q", query).bind("r", restaurantId)
      .map(MenuRagService::fact).all().collectList();
  }

  private Mono<List<MenuFact>> browse(UUID restaurantId) {
    return db.sql(BROWSE).bind("r", restaurantId).map(MenuRagService::fact).all().collectList();
  }

  private static MenuFact fact(io.r2dbc.spi.Readable row, io.r2dbc.spi.RowMetadata metadata) {
    return new MenuFact(
      row.get("name", String.class), row.get("category", String.class), row.get("description", String.class), row.get("ingredients", String.class),
      row.get("variants", String.class), row.get("extras", String.class), row.get("removable_ingredients", String.class), Boolean.TRUE.equals(row.get("available", Boolean.class)));
  }

  private static String lastSpecificCustomerQuestion(List<String> recentMessages) {
    for (int index = recentMessages.size() - 1; index >= 0; index--) {
      String message = recentMessages.get(index);
      if (!message.startsWith("CUSTOMER: ")) continue;
      String question = message.substring("CUSTOMER: ".length()).trim();
      if (!question.isBlank() && !isGeneralMenuQuestion(question)) return question;
    }
    return null;
  }

  private static boolean isGeneralMenuQuestion(String query) {
    String normalized = Normalizer.normalize(query, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    String[] terms = normalized.split("[^a-z0-9]+");
    boolean menuCue = false;
    for (String term : terms) {
      if (term.isBlank()) continue;
      if (Set.of("menu", "opciones", "opcion", "tiene", "tienen", "tienes", "hay", "muestrame", "muestra", "mostrar", "ofrece", "ofrecen", "ofreces", "vende", "venden", "vendes", "recomienda", "recomiendas").contains(term)) menuCue = true;
      if (term.length() >= 3 && !STOP_WORDS.contains(term)) return false;
    }
    return menuCue;
  }
}
