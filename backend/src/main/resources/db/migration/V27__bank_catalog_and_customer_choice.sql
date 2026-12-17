-- Los bancos son un catálogo por restaurante; la cuenta se elige para cada pago.
CREATE TABLE bank_catalog (
  id UUID PRIMARY KEY,
  restaurante_id UUID NOT NULL REFERENCES restaurant(id),
  name VARCHAR(120) NOT NULL,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  UNIQUE(restaurante_id,id),
  UNIQUE(restaurante_id,name)
);

INSERT INTO bank_catalog(id,restaurante_id,name,active)
SELECT gen_random_uuid(),restaurante_id,bank_name,true
FROM bank_transfer_account GROUP BY restaurante_id,bank_name;

ALTER TABLE bank_transfer_account ADD COLUMN bank_catalog_id UUID;
UPDATE bank_transfer_account a SET bank_catalog_id=b.id
FROM bank_catalog b WHERE b.restaurante_id=a.restaurante_id AND b.name=a.bank_name;
ALTER TABLE bank_transfer_account ALTER COLUMN bank_catalog_id SET NOT NULL;
ALTER TABLE bank_transfer_account ADD CONSTRAINT bank_transfer_account_catalog_fk
  FOREIGN KEY(restaurante_id,bank_catalog_id) REFERENCES bank_catalog(restaurante_id,id);
ALTER TABLE bank_transfer_account DROP COLUMN bank_name;
DROP INDEX bank_transfer_account_one_default;
ALTER TABLE bank_transfer_account DROP COLUMN is_default;
