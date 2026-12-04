package ec.edu.ups.restaurant.administracion;

import ec.edu.ups.restaurant.security.Tenant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

@RestController
@RequestMapping("/api/v1")
public class MeController {
  @GetMapping("/me")
  public Mono<Map<String, Object>> me() {
    return Tenant.principal().map(user -> {
      Map<String, Object> result = new LinkedHashMap<>();
      result.put("id", user.id()); result.put("email", user.username()); result.put("restaurantId", user.restaurantId());
      result.put("roles", user.authorities().stream().map(a -> a.getAuthority()).toList());
      return result;
    });
  }
}
