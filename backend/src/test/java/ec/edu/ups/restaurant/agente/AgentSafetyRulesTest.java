package ec.edu.ups.restaurant.agente;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/** Reglas deterministas que no dependen del modelo: alergias, precisión de la dirección y orden por conversación. */
class AgentSafetyRulesTest {

  @Test
  void allergyDetectionUsesWholeWordsAndRecognizesReactions() {
    assertThat(ConversationResponseService.mentionsAllergy("Soy alérgico al maní")).isTrue();
    assertThat(ConversationResponseService.mentionsAllergy("El camarón me hincha la cara")).isTrue();
    assertThat(ConversationResponseService.mentionsAllergy("Me salen ronchas con los mariscos")).isTrue();
    assertThat(ConversationResponseService.mentionsAllergy("La cebolla me hace daño")).isTrue();
    assertThat(ConversationResponseService.mentionsAllergy("No tolero la lactosa")).isTrue();
    assertThat(ConversationResponseService.mentionsAllergy("Tuve una reacción alérgica la otra vez")).isTrue();
    assertThat(ConversationResponseService.mentionsAllergy("Me encanta su humanidad")).isFalse();
    assertThat(ConversationResponseService.mentionsAllergy("Somos hinchas del equipo, ¿qué nos recomiendas?")).isFalse();
    assertThat(ConversationResponseService.mentionsAllergy("Quiero un encebollado sin cebolla para mañana")).isFalse();
  }

  @Test
  void aDeliveryAddressMustBeReachable() {
    assertThat(ConversationCartService.preciseAddress("Av. Solano y 12 de Abril")).isTrue();
    assertThat(ConversationCartService.preciseAddress("Calle Larga 7-45")).isTrue();
    assertThat(ConversationCartService.preciseAddress("Barrio El Vecino, junto a la iglesia")).isTrue();
    assertThat(ConversationCartService.preciseAddress("Gran Colombia y Tarqui")).isTrue();
    assertThat(ConversationCartService.preciseAddress("mi casa")).isFalse();
    assertThat(ConversationCartService.preciseAddress("llévamelo a mi casa")).isFalse();
    assertThat(ConversationCartService.preciseAddress("donde siempre")).isFalse();
  }

  @Test
  void turnsOfTheSameConversationRunOneAtATimeAndOthersRunInParallel() {
    ConversationLocks locks = new ConversationLocks();
    UUID same = UUID.randomUUID();
    AtomicInteger inFlight = new AtomicInteger();
    AtomicInteger peak = new AtomicInteger();
    Mono<Integer> turn = Mono.defer(() -> {
      peak.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
      // Se descuenta al terminar el trabajo, antes de completar el turno.
      return Mono.delay(Duration.ofMillis(50)).doOnNext(tick -> inFlight.decrementAndGet()).thenReturn(1);
    });
    StepVerifier.create(Flux.merge(locks.run(same, () -> turn), locks.run(same, () -> turn), locks.run(same, () -> turn)).count())
        .expectNext(3L).verifyComplete();
    assertThat(peak.get()).isEqualTo(1);

    peak.set(0);
    StepVerifier.create(Flux.merge(locks.run(UUID.randomUUID(), () -> turn), locks.run(UUID.randomUUID(), () -> turn)).count())
        .expectNext(2L).verifyComplete();
    assertThat(peak.get()).isEqualTo(2);
    assertThat(locks.pending()).isZero();

    StepVerifier.create(locks.run(same, () -> Mono.<Integer>error(new IllegalStateException("falla"))))
        .expectError(IllegalStateException.class).verify();
    StepVerifier.create(locks.run(same, () -> Mono.just(7))).expectNext(7).verifyComplete();
  }
}
