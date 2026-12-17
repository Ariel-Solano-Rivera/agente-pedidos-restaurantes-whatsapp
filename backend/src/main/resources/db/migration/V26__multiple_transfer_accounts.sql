-- Conserva la cuenta V25 y permite varias cuentas por restaurante con una predeterminada.
ALTER TABLE bank_transfer_account DROP CONSTRAINT bank_transfer_account_pkey;
ALTER TABLE bank_transfer_account ADD COLUMN id UUID;
UPDATE bank_transfer_account SET id = gen_random_uuid();
ALTER TABLE bank_transfer_account ALTER COLUMN id SET NOT NULL;
ALTER TABLE bank_transfer_account ADD CONSTRAINT bank_transfer_account_pkey PRIMARY KEY (id);
ALTER TABLE bank_transfer_account ADD COLUMN is_default BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE bank_transfer_account ADD COLUMN created_at TIMESTAMPTZ NOT NULL DEFAULT now();
UPDATE bank_transfer_account SET is_default = true;
CREATE UNIQUE INDEX bank_transfer_account_one_default ON bank_transfer_account(restaurante_id) WHERE is_default;
CREATE INDEX bank_transfer_account_restaurant ON bank_transfer_account(restaurante_id,created_at,id);
