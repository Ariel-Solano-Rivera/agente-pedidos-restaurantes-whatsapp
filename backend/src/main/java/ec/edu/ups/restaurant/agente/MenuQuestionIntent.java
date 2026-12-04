package ec.edu.ups.restaurant.agente;

import java.text.Normalizer;
import java.util.Locale;

/** Distingue preguntas sobre personalización de instrucciones para agregar unidades. */
public final class MenuQuestionIntent {
  private MenuQuestionIntent() {}

  public static boolean asksAboutRemovableIngredients(String message) {
    String text = Normalizer.normalize(message == null ? "" : message, Normalizer.Form.NFD)
      .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    return text.matches(".*\\b(que|cuales|cual)\\b.*\\b(quitar[a-z]*|retirar[a-z]*|sacar[a-z]*)\\b.*")
      || text.matches(".*\\b(puedo|puede|podemos)\\b.*\\b(quitar[a-z]*|retirar[a-z]*|sacar[a-z]*)\\b.*")
      || text.matches(".*\\bsolo (la|el)\\b.*");
  }
}
