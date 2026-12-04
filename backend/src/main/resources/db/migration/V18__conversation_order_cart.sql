-- Carrito persistente de una conversación. El pedido solo se crea tras la confirmación explícita del cliente.
CREATE TABLE conversation_cart (
  id UUID PRIMARY KEY,
  restaurante_id UUID NOT NULL REFERENCES restaurant(id),
  conversation_id UUID NOT NULL,
  status VARCHAR(24) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','CHECKOUT','SUBMITTED','CANCELLED')),
  fulfillment_mode VARCHAR(20) CHECK (fulfillment_mode IN ('PICKUP','DELIVERY')),
  customer_name VARCHAR(120),
  customer_phone VARCHAR(40),
  pickup_time TIMESTAMPTZ,
  delivery_zone_id UUID,
  delivery_address VARCHAR(400),
  delivery_reference VARCHAR(300),
  submitted_order_id UUID REFERENCES customer_order(id),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (restaurante_id, conversation_id),
  FOREIGN KEY (restaurante_id, conversation_id) REFERENCES conversation(restaurante_id, id),
  FOREIGN KEY (restaurante_id, delivery_zone_id) REFERENCES delivery_zone(restaurante_id, id)
);
CREATE INDEX conversation_cart_open_idx ON conversation_cart(restaurante_id, conversation_id) WHERE status <> 'SUBMITTED';

-- Se conserva una unidad por fila para que sus personalizaciones nunca se mezclen entre sí.
CREATE TABLE conversation_cart_item (
  id UUID PRIMARY KEY,
  restaurante_id UUID NOT NULL REFERENCES restaurant(id),
  cart_id UUID NOT NULL REFERENCES conversation_cart(id) ON DELETE CASCADE,
  variant_id UUID NOT NULL,
  unit_number INTEGER NOT NULL CHECK (unit_number > 0),
  dish_name_snapshot VARCHAR(140) NOT NULL,
  variant_name_snapshot VARCHAR(140) NOT NULL,
  base_price_snapshot NUMERIC(12,2) NOT NULL CHECK (base_price_snapshot >= 0),
  subtotal NUMERIC(12,2) NOT NULL CHECK (subtotal >= 0),
  UNIQUE (cart_id, unit_number)
);
CREATE INDEX conversation_cart_item_cart_idx ON conversation_cart_item(restaurante_id, cart_id, unit_number);

CREATE TABLE conversation_cart_item_option (
  id UUID PRIMARY KEY,
  restaurante_id UUID NOT NULL REFERENCES restaurant(id),
  cart_item_id UUID NOT NULL REFERENCES conversation_cart_item(id) ON DELETE CASCADE,
  option_type VARCHAR(30) NOT NULL CHECK (option_type IN ('EXTRA','REMOVED_INGREDIENT','INSTRUCTION')),
  source_option_id UUID NOT NULL,
  name_snapshot VARCHAR(200) NOT NULL,
  surcharge_snapshot NUMERIC(12,2) NOT NULL DEFAULT 0 CHECK (surcharge_snapshot >= 0)
);
CREATE INDEX conversation_cart_item_option_idx ON conversation_cart_item_option(restaurante_id, cart_item_id);
