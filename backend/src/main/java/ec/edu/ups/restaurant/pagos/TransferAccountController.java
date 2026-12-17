package ec.edu.ups.restaurant.pagos;

import ec.edu.ups.restaurant.common.ApiException;
import ec.edu.ups.restaurant.security.AppPrincipal;
import ec.edu.ups.restaurant.security.Tenant;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.reactive.TransactionalOperator;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@RestController
@RequestMapping("/api/v1/admin/transfer-accounts")
@PreAuthorize("hasRole('ADMIN')")
public class TransferAccountController {
  public record AccountInput(UUID bankId, String accountType, String accountNumber, String holderName,
                             String holderDocument, String contactEmail) {}
  public record Account(UUID id, UUID bankId, String bankName, String accountType, String accountNumber,
                        String holderName, String holderDocument, String contactEmail) {}
  private final DatabaseClient db;
  private final TransactionalOperator tx;

  public TransferAccountController(DatabaseClient db, TransactionalOperator tx) {
    this.db = db;
    this.tx = tx;
  }

  @GetMapping
  public Flux<Account> list() {
    return Tenant.restaurantId().flatMapMany(r -> db.sql(select() + " WHERE a.restaurante_id=:r ORDER BY a.created_at,a.id")
      .bind("r", r).map((row, meta) -> account(row)).all());
  }

  @PostMapping
  public Mono<Account> create(@RequestBody AccountInput input, @AuthenticationPrincipal AppPrincipal user) {
    AccountInput clean = validate(input);
    return Tenant.restaurantId().flatMap(r -> tx.transactional(activeBank(r, clean.bankId()).flatMap(ignored -> {
      UUID id = UUID.randomUUID();
      return bindAccount(db.sql("INSERT INTO bank_transfer_account(id,restaurante_id,bank_catalog_id,account_type,account_number,holder_name,holder_document,contact_email,updated_by) "
          + "VALUES(:id,:r,:bank,:type,:number,:holder,:document,:email,:user)"), clean)
        .bind("id", id).bind("r", r).bind("user", user.id()).fetch().rowsUpdated()
        .then(audit(r, user.id(), id, "TRANSFER_ACCOUNT_CREATED")).then(find(r, id));
    })));
  }

  @PutMapping("/{id}")
  public Mono<Account> update(@PathVariable UUID id, @RequestBody AccountInput input,
                              @AuthenticationPrincipal AppPrincipal user) {
    AccountInput clean = validate(input);
    return Tenant.restaurantId().flatMap(r -> tx.transactional(activeBank(r, clean.bankId())
      .then(bindAccount(db.sql("UPDATE bank_transfer_account SET bank_catalog_id=:bank,account_type=:type,account_number=:number,holder_name=:holder,holder_document=:document,contact_email=:email,updated_at=now(),updated_by=:user "
        + "WHERE id=:id AND restaurante_id=:r"), clean)
        .bind("id", id).bind("r", r).bind("user", user.id()).fetch().rowsUpdated())
      .flatMap(rows -> rows == 0 ? Mono.error(notFound()) : audit(r, user.id(), id, "TRANSFER_ACCOUNT_UPDATED").then(find(r, id)))));
  }

  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public Mono<Void> delete(@PathVariable UUID id, @AuthenticationPrincipal AppPrincipal user) {
    return Tenant.restaurantId().flatMap(r -> tx.transactional(db.sql("DELETE FROM bank_transfer_account WHERE id=:id AND restaurante_id=:r")
      .bind("id", id).bind("r", r).fetch().rowsUpdated()
      .flatMap(rows -> rows == 0 ? Mono.error(notFound()) : audit(r, user.id(), id, "TRANSFER_ACCOUNT_DELETED"))));
  }

  private Mono<String> activeBank(UUID r, UUID id) {
    return db.sql("SELECT name FROM bank_catalog WHERE id=:id AND restaurante_id=:r AND active=true")
      .bind("id", id).bind("r", r).map((row, meta) -> row.get("name", String.class)).one()
      .switchIfEmpty(Mono.error(new ApiException(HttpStatus.BAD_REQUEST, "TRANSFER_BANK_INVALID", "Selecciona un banco activo del catálogo.")));
  }

  private Mono<Account> find(UUID r, UUID id) {
    return db.sql(select() + " WHERE a.restaurante_id=:r AND a.id=:id")
      .bind("r", r).bind("id", id).map((row, meta) -> account(row)).one()
      .switchIfEmpty(Mono.error(notFound()));
  }

  private static String select() {
    return "SELECT a.id,a.bank_catalog_id,b.name bank_name,a.account_type,a.account_number,a.holder_name,a.holder_document,a.contact_email "
      + "FROM bank_transfer_account a JOIN bank_catalog b ON b.id=a.bank_catalog_id AND b.restaurante_id=a.restaurante_id";
  }

  private Mono<Void> audit(UUID r, UUID user, UUID account, String action) {
    return db.sql("INSERT INTO audit_log(id,restaurante_id,actor_user_id,action,entity_type,entity_id,correlation_id) "
        + "VALUES(:id,:r,:user,:action,'TRANSFER_ACCOUNT',:account,:corr)")
      .bind("id", UUID.randomUUID()).bind("r", r).bind("user", user).bind("action", action)
      .bind("account", account).bind("corr", UUID.randomUUID()).fetch().rowsUpdated().then();
  }

  private static DatabaseClient.GenericExecuteSpec bindAccount(DatabaseClient.GenericExecuteSpec query, AccountInput account) {
    return query.bind("bank", account.bankId()).bind("type", account.accountType())
      .bind("number", account.accountNumber()).bind("holder", account.holderName())
      .bind("document", account.holderDocument()).bind("email", account.contactEmail());
  }

  private static Account account(io.r2dbc.spi.Readable row) {
    return new Account(row.get("id", UUID.class), row.get("bank_catalog_id", UUID.class), row.get("bank_name", String.class),
      row.get("account_type", String.class), row.get("account_number", String.class), row.get("holder_name", String.class),
      row.get("holder_document", String.class), row.get("contact_email", String.class));
  }

  private static AccountInput validate(AccountInput input) {
    if (input == null || input.bankId() == null) throw invalid();
    String type = required(input.accountType(), 30).toUpperCase();
    String number = required(input.accountNumber(), 60);
    String holder = required(input.holderName(), 120);
    String document = optional(input.holderDocument(), 40);
    String email = optional(input.contactEmail(), 120);
    if (!type.equals("AHORROS") && !type.equals("CORRIENTE") || !number.matches("[0-9 -]{4,60}")
        || !email.isEmpty() && !email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) throw invalid();
    return new AccountInput(input.bankId(), type, number, holder, document, email);
  }

  private static String required(String value, int max) {
    String clean = optional(value, max);
    if (clean.isEmpty()) throw invalid();
    return clean;
  }

  private static String optional(String value, int max) {
    String clean = value == null ? "" : value.trim();
    if (clean.length() > max || clean.chars().anyMatch(Character::isISOControl)) throw invalid();
    return clean;
  }

  private static ApiException invalid() {
    return new ApiException(HttpStatus.BAD_REQUEST, "TRANSFER_ACCOUNT_INVALID", "Revisa los datos de la cuenta bancaria.");
  }

  private static ApiException notFound() {
    return new ApiException(HttpStatus.NOT_FOUND, "TRANSFER_ACCOUNT_NOT_FOUND", "Cuenta bancaria no encontrada.");
  }
}
