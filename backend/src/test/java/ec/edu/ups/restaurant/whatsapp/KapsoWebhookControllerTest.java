package ec.edu.ups.restaurant.whatsapp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import ec.edu.ups.restaurant.common.ApiException;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;

class KapsoWebhookControllerTest {
  private static final String PHONE = "597907523413541";
  private static final String SECRET = "test-kapso-webhook-secret";
  private final KapsoProperties properties = new KapsoProperties("", SECRET, PHONE, "", "", "");
  private final WhatsAppWebhookService service = mock(WhatsAppWebhookService.class);
  private final KapsoWebhookController controller = new KapsoWebhookController(
    new KapsoWebhookSignatureVerifier(properties), properties, service, new ObjectMapper());

  @Test
  void signedRawMetaMessageReachesTheExistingWhatsAppService() throws Exception {
    String payload = payload(PHONE);
    when(service.acceptAll(anyList())).thenReturn(Mono.empty());
    assertThat(controller.receive(signature(payload), null, payload.getBytes(StandardCharsets.UTF_8)).block().getStatusCode().is2xxSuccessful())
      .isTrue();
    @SuppressWarnings("unchecked")
    ArgumentCaptor<java.util.List<WhatsAppWebhookService.IncomingMessage>> captured = ArgumentCaptor.forClass(java.util.List.class);
    verify(service).acceptAll(captured.capture());
    assertThat(captured.getValue()).hasSize(1);
    assertThat(captured.getValue().get(0).phoneNumberId()).isEqualTo(PHONE);
    assertThat(captured.getValue().get(0).text()).isEqualTo("Hola Dinia");
  }

  @Test
  void signedKapsoReceivedEventReachesTheExistingWhatsAppService() throws Exception {
    String payload = kapsoPayload(PHONE, "wamid.kapso.example");
    when(service.acceptAll(anyList())).thenReturn(Mono.empty());
    assertThat(controller.receive(signature(payload), "whatsapp.message.received", payload.getBytes(StandardCharsets.UTF_8))
      .block().getStatusCode().is2xxSuccessful()).isTrue();
    @SuppressWarnings("unchecked")
    ArgumentCaptor<java.util.List<WhatsAppWebhookService.IncomingMessage>> captured = ArgumentCaptor.forClass(java.util.List.class);
    verify(service).acceptAll(captured.capture());
    assertThat(captured.getValue()).hasSize(1);
    var message = captured.getValue().getFirst();
    assertThat(message.phoneNumberId()).isEqualTo(PHONE);
    assertThat(message.from()).isEqualTo("593999111222");
    assertThat(message.profileName()).isEqualTo("Ariel");
    assertThat(message.text()).isEqualTo("Hola Dinia");
  }

  @Test
  void batchedKapsoEventsAreRead() throws Exception {
    String payload = "{\"batch\":true,\"data\":[" + kapsoPayload(PHONE, "wamid.one") + ","
      + kapsoPayload(PHONE, "wamid.two") + "]}";
    when(service.acceptAll(anyList())).thenReturn(Mono.empty());
    controller.receive(signature(payload), "whatsapp.message.received", payload.getBytes(StandardCharsets.UTF_8)).block();
    @SuppressWarnings("unchecked")
    ArgumentCaptor<java.util.List<WhatsAppWebhookService.IncomingMessage>> captured = ArgumentCaptor.forClass(java.util.List.class);
    verify(service).acceptAll(captured.capture());
    assertThat(captured.getValue()).extracting(WhatsAppWebhookService.IncomingMessage::externalMessageId)
      .containsExactly("wamid.one", "wamid.two");
  }

  @Test
  void rejectsMissingSignatureAndAnotherReceiver() throws Exception {
    String payload = payload(PHONE);
    assertThatThrownBy(() -> controller.receive(null, null, payload.getBytes(StandardCharsets.UTF_8)).block())
      .isInstanceOf(ApiException.class).hasMessageContaining("Firma");
    String other = payload("another-number");
    assertThatThrownBy(() -> controller.receive(signature(other), null, other.getBytes(StandardCharsets.UTF_8)).block())
      .isInstanceOf(ApiException.class).hasMessageContaining("Número receptor");
  }

  private static String kapsoPayload(String phone, String id) {
    return "{\"phone_number_id\":\"" + phone + "\",\"message\":{\"id\":\"" + id + "\",\"from\":\"593999111222\","
      + "\"type\":\"text\",\"text\":{\"body\":\"Hola Dinia\"},\"kapso\":{\"direction\":\"inbound\"}},"
      + "\"conversation\":{\"contact_name\":\"Ariel\",\"phone_number\":\"593999111222\"}}";
  }

  private static String payload(String phone) {
    return "{\"object\":\"whatsapp_business_account\",\"entry\":[{\"id\":\"test-account\",\"changes\":[{\"field\":\"messages\",\"value\":{"
      + "\"metadata\":{\"phone_number_id\":\"" + phone + "\"},\"contacts\":[{\"wa_id\":\"593999111222\",\"profile\":{\"name\":\"Ariel\"}}],"
      + "\"messages\":[{\"from\":\"593999111222\",\"id\":\"wamid.example\",\"type\":\"text\",\"text\":{\"body\":\"Hola Dinia\"}}]}}]}]}";
  }

  private static String signature(String payload) throws Exception {
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
  }
}
