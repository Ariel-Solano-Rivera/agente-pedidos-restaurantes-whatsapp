package ec.edu.ups.restaurant.security;

import java.util.UUID;
import ec.edu.ups.restaurant.common.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import reactor.core.publisher.Mono;

public final class Tenant {
  private Tenant() {}
  public static Mono<AppPrincipal> principal() {
    return ReactiveSecurityContextHolder.getContext().map(context -> (AppPrincipal) context.getAuthentication().getPrincipal());
  }
  public static Mono<UUID> restaurantId() {
    return principal().flatMap(user -> user.restaurantId() == null
      ? Mono.error(new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Esta cuenta no pertenece a un restaurante"))
      : Mono.just(user.restaurantId()));
  }
}
