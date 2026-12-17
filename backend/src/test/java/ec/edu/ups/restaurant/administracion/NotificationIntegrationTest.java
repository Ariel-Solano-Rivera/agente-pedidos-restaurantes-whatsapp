package ec.edu.ups.restaurant.administracion;

import static org.assertj.core.api.Assertions.assertThat;

import ec.edu.ups.restaurant.support.IntegrationTest;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;

class NotificationIntegrationTest extends IntegrationTest {
  private static final ParameterizedTypeReference<Map<String, Object>> JSON = new ParameterizedTypeReference<>() {};

  private UUID restaurant(String email) {
    return db.sql("SELECT restaurante_id FROM app_user WHERE email=:email").bind("email", email)
      .map((row, metadata) -> row.get("restaurante_id", UUID.class)).one().block();
  }

  private Map<String, Object> feed(String email) {
    return as(email).get().uri("/api/v1/notifications").exchange().expectStatus().isOk()
      .expectBody(JSON).returnResult().getResponseBody();
  }

  @SuppressWarnings("unchecked")
  private List<Map<String, Object>> items(String email) { return (List<Map<String, Object>>) feed(email).get("items"); }

  @Test
  void handoffIsTenantScopedAndReadStateBelongsToEachUser() {
    UUID restaurant = restaurant(ADMIN);
    UUID conversation = UUID.randomUUID();
    db.sql("INSERT INTO conversation(id,restaurante_id,customer_name,control_mode,correlation_id) VALUES(:id,:r,'Cliente de prueba','HUMAN',:c)")
      .bind("id", conversation).bind("r", restaurant).bind("c", UUID.randomUUID()).fetch().rowsUpdated().block();
    db.sql("INSERT INTO human_handoff(id,restaurante_id,conversation_id,reason,context_summary,status) "
      + "VALUES(:id,:r,:c,'Consulta','Prueba','OPEN')")
      .bind("id", UUID.randomUUID()).bind("r", restaurant).bind("c", conversation).fetch().rowsUpdated().block();
    db.sql("INSERT INTO conversation_message(id,restaurante_id,conversation_id,author_type,body,correlation_id) "
      + "VALUES(:id,:r,:c,'CUSTOMER','Necesito ayuda',:corr)")
      .bind("id", UUID.randomUUID()).bind("r", restaurant).bind("c", conversation)
      .bind("corr", UUID.randomUUID()).fetch().rowsUpdated().block();
    Map<String, Object> notice = items(ADMIN).stream().filter(item -> conversation.toString().equals(item.get("targetId")) && "HANDOFF_OPENED".equals(item.get("kind"))).findFirst().orElseThrow();
    assertThat(notice).containsEntry("kind", "HANDOFF_OPENED").containsEntry("read", false);
    assertThat(items(ADMIN)).anyMatch(item -> conversation.toString().equals(item.get("targetId")) && "CUSTOMER_WAITING".equals(item.get("kind")));
    assertThat(items(CAJA)).anyMatch(item -> notice.get("id").equals(item.get("id")));
    assertThat(items(COCINA)).noneMatch(item -> notice.get("id").equals(item.get("id")));
    assertThat(items(OTHER_ADMIN)).noneMatch(item -> notice.get("id").equals(item.get("id")));
    as(PLATFORM).get().uri("/api/v1/notifications").exchange().expectStatus().isForbidden();
    NotificationController.Notice streamed = as(ADMIN).get()
      .uri("/api/v1/notifications/stream?after={id}", ((Number) notice.get("id")).longValue() - 1)
      .accept(MediaType.TEXT_EVENT_STREAM).exchange().expectStatus().isOk()
      .returnResult(NotificationController.Notice.class).getResponseBody().next().block(Duration.ofSeconds(8));
    assertThat(streamed).isNotNull();
    assertThat(streamed.id()).isEqualTo(((Number) notice.get("id")).longValue());

    as(ADMIN).post().uri("/api/v1/notifications/{id}/read", notice.get("id")).exchange().expectStatus().isNoContent();
    assertThat(items(ADMIN)).anyMatch(item -> notice.get("id").equals(item.get("id")) && Boolean.TRUE.equals(item.get("read")));
    assertThat(items(CAJA)).anyMatch(item -> notice.get("id").equals(item.get("id")) && Boolean.FALSE.equals(item.get("read")));
    as(OTHER_ADMIN).post().uri("/api/v1/notifications/{id}/read", notice.get("id")).exchange().expectStatus().isNoContent();
    assertThat(items(CAJA)).anyMatch(item -> notice.get("id").equals(item.get("id")) && Boolean.FALSE.equals(item.get("read")));
    assertThat(feed(ADMIN)).containsEntry("readCount", 1);
    as(ADMIN).delete().uri("/api/v1/notifications/read").exchange().expectStatus().isNoContent();
    assertThat(items(ADMIN)).noneMatch(item -> notice.get("id").equals(item.get("id")));
    assertThat(items(ADMIN)).anyMatch(item -> conversation.toString().equals(item.get("targetId")) && "CUSTOMER_WAITING".equals(item.get("kind")));
    assertThat(feed(ADMIN)).containsEntry("readCount", 0);
    assertThat(items(CAJA)).anyMatch(item -> notice.get("id").equals(item.get("id")));
    as(ADMIN).delete().uri("/api/v1/notifications/read").exchange().expectStatus().isNoContent();
  }

  @Test
  void newOrderNotifiesOfficeButLaterStatusChangesDoNotNotify() {
    UUID restaurant = restaurant(ADMIN);
    UUID order = UUID.randomUUID();
    db.sql("INSERT INTO customer_order(id,restaurante_id,customer_name,status,payment_status,fulfillment_mode,delivery_fee,subtotal,total,correlation_id) "
      + "VALUES(:id,:r,'Cliente de prueba','PENDING_DECISION','PENDING','PICKUP',0,:subtotal,:total,:corr)")
      .bind("id", order).bind("r", restaurant).bind("subtotal", new BigDecimal("5.50"))
      .bind("total", new BigDecimal("5.50")).bind("corr", UUID.randomUUID()).fetch().rowsUpdated().block();
    assertThat(items(ADMIN)).anyMatch(item -> order.toString().equals(item.get("targetId")) && "ORDER_CREATED".equals(item.get("kind")));
    assertThat(items(COCINA)).noneMatch(item -> order.toString().equals(item.get("targetId")) && "ORDER_CREATED".equals(item.get("kind")));
    db.sql("UPDATE customer_order SET status='ACCEPTED' WHERE id=:id").bind("id", order).fetch().rowsUpdated().block();
    db.sql("UPDATE customer_order SET status='PREPARING' WHERE id=:id").bind("id", order).fetch().rowsUpdated().block();
    assertThat(items(ADMIN)).noneMatch(item -> order.toString().equals(item.get("targetId")) && "ORDER_STATUS".equals(item.get("kind")));
    assertThat(items(COCINA)).noneMatch(item -> order.toString().equals(item.get("targetId")));
    UUID payment = UUID.randomUUID();
    db.sql("INSERT INTO payment(id,restaurante_id,order_id,method,amount,status) VALUES(:id,:r,:o,'TRANSFER',5.50,'PENDING')")
      .bind("id", payment).bind("r", restaurant).bind("o", order).fetch().rowsUpdated().block();
    db.sql("UPDATE payment SET status='PENDING_VERIFICATION' WHERE id=:id").bind("id", payment).fetch().rowsUpdated().block();
    assertThat(items(ADMIN)).anyMatch(item -> payment.toString().equals(item.get("targetId")) && "PAYMENT_REVIEW".equals(item.get("kind")));
    assertThat(items(COCINA)).noneMatch(item -> payment.toString().equals(item.get("targetId")));
    db.sql("INSERT INTO payment_notification(order_id,restaurante_id,status,body) VALUES(:o,:r,'STAFF','Avisar al cliente')")
      .bind("o", order).bind("r", restaurant).fetch().rowsUpdated().block();
    assertThat(items(ADMIN)).noneMatch(item -> "MESSAGE_REVIEW".equals(item.get("kind")));
  }
}
