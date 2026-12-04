package ec.edu.ups.restaurant.security;

import java.util.UUID;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.ReactiveUserDetailsService;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

@Service
public class AppUserDetailsService implements ReactiveUserDetailsService {
  private final DatabaseClient db;
  public AppUserDetailsService(DatabaseClient db) { this.db = db; }
  @Override public Mono<UserDetails> findByUsername(String username) {
    return db.sql("SELECT u.id, u.restaurante_id, u.email, u.password_hash, u.role, (u.active AND r.active) active FROM app_user u JOIN restaurant r ON r.id=u.restaurante_id WHERE u.email=:email "
        + "UNION ALL SELECT p.id, NULL::uuid restaurante_id, p.email, p.password_hash, 'PLATFORM_ADMIN' role, p.active FROM platform_user p WHERE p.email=:email")
      .bind("email", username.toLowerCase())
      .map((row, meta) -> (UserDetails) new AppPrincipal(row.get("id", UUID.class), row.get("restaurante_id", UUID.class),
        row.get("email", String.class), row.get("password_hash", String.class),
        java.util.List.of(new SimpleGrantedAuthority("ROLE_" + row.get("role", String.class))), Boolean.TRUE.equals(row.get("active", Boolean.class))))
      .one();
  }
}
