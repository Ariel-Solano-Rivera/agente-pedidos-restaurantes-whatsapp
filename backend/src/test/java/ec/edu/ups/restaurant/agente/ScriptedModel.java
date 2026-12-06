package ec.edu.ups.restaurant.agente;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ModelOutput;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ModelRequest;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ModelTurn;
import ec.edu.ups.restaurant.agente.LanguageModelPort.TokenUsage;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ToolCall;
import ec.edu.ups.restaurant.agente.LanguageModelPort.ToolOutput;
import ec.edu.ups.restaurant.agente.LanguageModelPort.UserInput;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import reactor.core.publisher.Mono;

/**
 * Modelo guionado para pruebas: cada paso decide la vuelta a partir de lo que el backend le envió. Repite el último
 * paso si el ciclo pide más vueltas y guarda cada petición para revisar contexto, funciones y resultados.
 */
public final class ScriptedModel {
  private static final ObjectMapper JSON = new ObjectMapper();
  public final List<ModelRequest> requests = new CopyOnWriteArrayList<>();
  private final LanguageModelPort mock;

  public ScriptedModel(LanguageModelPort mock) {
    this.mock = mock;
  }

  @SafeVarargs
  public final ScriptedModel script(Function<ModelRequest, ModelTurn>... steps) {
    requests.clear();
    AtomicInteger index = new AtomicInteger();
    doAnswer(invocation -> {
      ModelRequest request = invocation.getArgument(0);
      requests.add(request);
      return Mono.just(steps[Math.min(index.getAndIncrement(), steps.length - 1)].apply(request));
    }).when(mock).next(any());
    return this;
  }

  public static ModelTurn call(String name, String arguments) {
    return new ModelTurn("", List.of(new ToolCall("call_" + UUID.randomUUID(), name, arguments)),
        new ModelOutput("openai", List.of()), new TokenUsage(1000, 500, 40, 10), false);
  }

  public static ModelTurn text(String text) {
    return new ModelTurn(text, List.of(), new ModelOutput("openai", List.of()), new TokenUsage(1000, 500, 60, 0), false);
  }

  /** Último resultado de función que recibió el modelo, como JSON. */
  public static JsonNode lastOutput(ModelRequest request) {
    ToolOutput output = (ToolOutput) request.transcript().stream().filter(ToolOutput.class::isInstance)
        .reduce((first, second) -> second).orElseThrow();
    try {
      return JSON.readTree(output.output());
    } catch (Exception invalid) {
      throw new IllegalStateException(invalid);
    }
  }

  /** Contexto verificado que el backend armó para la primera vuelta del mensaje. */
  public String context() {
    return ((UserInput) requests.getFirst().transcript().getFirst()).text();
  }
}
