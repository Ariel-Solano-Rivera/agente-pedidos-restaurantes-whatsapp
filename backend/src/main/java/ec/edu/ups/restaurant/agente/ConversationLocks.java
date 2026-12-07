package ec.edu.ups.restaurant.agente;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

/**
 * Procesa en orden los mensajes de una misma conversación dentro de esta instancia, sin bloquear hilos: cada turno
 * espera a que termine el anterior de su conversación. Conversaciones distintas avanzan en paralelo. Con varias
 * instancias del backend haría falta un bloqueo compartido (TBD).
 */
final class ConversationLocks {
  private final ConcurrentHashMap<UUID, Mono<Void>> tails = new ConcurrentHashMap<>();

  <T> Mono<T> run(UUID conversationId, Supplier<Mono<T>> work) {
    return Mono.defer(() -> {
      Sinks.Empty<Void> done = Sinks.empty();
      Mono<Void> gate = done.asMono();
      Mono<Void> previous = tails.put(conversationId, gate);
      Mono<Void> wait = previous == null ? Mono.empty() : previous.onErrorResume(error -> Mono.empty());
      return wait.then(Mono.defer(work)).doFinally(signal -> {
        done.tryEmitEmpty();
        tails.remove(conversationId, gate);
      });
    });
  }

  int pending() {
    return tails.size();
  }
}
