-- Invariant-carrying constraints and indexes (Architecture section 3, ADR-0008).
-- Names are part of the contract: later error mapping relies on them.

-- app_user / geo
ALTER TABLE app_user ADD CONSTRAINT ck_user_role CHECK (role IN ('CUSTOMER', 'RESTAURANT', 'RIDER', 'ADMIN'));
ALTER TABLE customer ADD CONSTRAINT ck_customer_geo CHECK (
    (home_lat IS NULL OR home_lat BETWEEN -90 AND 90) AND (home_lng IS NULL OR home_lng BETWEEN -180 AND 180));
ALTER TABLE restaurant ADD CONSTRAINT ck_restaurant_geo CHECK (lat BETWEEN -90 AND 90 AND lng BETWEEN -180 AND 180);
ALTER TABLE restaurant ADD CONSTRAINT ck_restaurant_prep CHECK (default_prep_minutes >= 0);
ALTER TABLE menu_item ADD CONSTRAINT ck_menu_item_price CHECK (price >= 0);
ALTER TABLE rider_location_sample ADD CONSTRAINT ck_sample_geo CHECK (lat BETWEEN -90 AND 90 AND lng BETWEEN -180 AND 180);

-- rider: load never exceeds capacity
ALTER TABLE rider ADD CONSTRAINT ck_rider_capacity_range CHECK (capacity BETWEEN 1 AND 10);
ALTER TABLE rider ADD CONSTRAINT ck_rider_capacity CHECK (
    active_load >= 0 AND pending_offers >= 0 AND active_load + pending_offers <= capacity);

-- orders
ALTER TABLE orders ADD CONSTRAINT ck_order_status CHECK (
    status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED'));
ALTER TABLE orders ADD CONSTRAINT ck_payment_status CHECK (payment_status IN ('UNPAID', 'PAID', 'FAILED'));
ALTER TABLE orders ADD CONSTRAINT ck_order_total CHECK (total >= 0);
ALTER TABLE orders ADD CONSTRAINT ck_order_geo CHECK (
    pickup_lat BETWEEN -90 AND 90 AND pickup_lng BETWEEN -180 AND 180
    AND drop_lat BETWEEN -90 AND 90 AND drop_lng BETWEEN -180 AND 180);
ALTER TABLE orders ADD CONSTRAINT ck_order_prep CHECK (prep_minutes >= 0);
-- An order is accepted only after payment succeeded.
ALTER TABLE orders ADD CONSTRAINT ck_paid_before_accept CHECK (status IN ('PLACED', 'CANCELLED') OR payment_status = 'PAID');
ALTER TABLE orders ADD CONSTRAINT ck_rider_when_assigned CHECK (status NOT IN ('PICKED_UP', 'DELIVERED') OR rider_id IS NOT NULL);
ALTER TABLE orders ADD CONSTRAINT ck_rider_only_when_dispatchable CHECK (
    rider_id IS NULL OR status IN ('READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED'));

-- order_item
ALTER TABLE order_item ADD CONSTRAINT ck_item_quantity CHECK (quantity > 0);
ALTER TABLE order_item ADD CONSTRAINT ck_item_unit_price CHECK (unit_price >= 0);
ALTER TABLE order_item ADD CONSTRAINT ck_item_line_total CHECK (line_total >= 0);

-- remaining enums
ALTER TABLE payment_event ADD CONSTRAINT ck_payment_event_result CHECK (
    result IN ('APPLIED', 'IGNORED', 'AMOUNT_MISMATCH', 'ALREADY_PAID'));
ALTER TABLE dispatch_job ADD CONSTRAINT ck_job_status CHECK (status IN ('PENDING', 'DONE'));
ALTER TABLE offer ADD CONSTRAINT ck_offer_status CHECK (
    status IN ('PENDING', 'ACCEPTED', 'EXPIRED', 'WITHDRAWN', 'DECLINED'));
ALTER TABLE assignment ADD CONSTRAINT ck_assignment_status CHECK (status IN ('ACTIVE', 'COMPLETED', 'CANCELLED'));

-- dispatch invariants
ALTER TABLE assignment ADD CONSTRAINT uq_assignment_offer UNIQUE (offer_id);
CREATE UNIQUE INDEX ux_offer_pending ON offer (order_id) WHERE status = 'PENDING';
CREATE UNIQUE INDEX ux_assignment_active ON assignment (order_id) WHERE status = 'ACTIVE';

-- indexes
CREATE INDEX ix_dispatch_job_due ON dispatch_job (run_at) WHERE status = 'PENDING';
CREATE INDEX ix_offer_rider_pending ON offer (rider_id) WHERE status = 'PENDING';
CREATE INDEX ix_offer_order_created ON offer (order_id, created_at);
CREATE INDEX ix_orders_customer_placed ON orders (customer_id, placed_at DESC);
CREATE INDEX ix_orders_restaurant_status ON orders (restaurant_id, status);
CREATE INDEX ix_orders_cell_demand ON orders (cell, status) WHERE status IN ('READY', 'ACCEPTED');
CREATE INDEX ix_orders_rider_active ON orders (rider_id) WHERE status IN ('READY', 'PICKED_UP');
CREATE INDEX ix_assignment_rider_active ON assignment (rider_id) WHERE status = 'ACTIVE';
CREATE INDEX ix_idempotency_expires ON idempotency_key (expires_at);
CREATE INDEX ix_payment_event_order ON payment_event (order_id);
CREATE INDEX ix_delay_class_order ON delay_classification (order_id, classified_at DESC);
CREATE INDEX ix_order_item_order ON order_item (order_id);
CREATE INDEX ix_status_history_order ON order_status_history (order_id, at);
CREATE INDEX ix_menu_item_restaurant ON menu_item (restaurant_id);
