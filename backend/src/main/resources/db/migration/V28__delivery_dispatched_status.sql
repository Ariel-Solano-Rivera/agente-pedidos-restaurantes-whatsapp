ALTER TABLE customer_order DROP CONSTRAINT customer_order_status_chk;
ALTER TABLE customer_order ADD CONSTRAINT customer_order_status_chk
  CHECK (status IN ('PENDING_DECISION','ACCEPTED','REJECTED','PREPARING','READY','DISPATCHED','COMPLETED','CANCELLED','EXPIRED'));
