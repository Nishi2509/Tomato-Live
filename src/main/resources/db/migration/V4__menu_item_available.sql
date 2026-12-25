-- REQ-016: a restaurant can hide a menu item without deleting it (orders reference items).
ALTER TABLE menu_item ADD COLUMN available boolean NOT NULL DEFAULT true;
ALTER TABLE menu_item ADD CONSTRAINT ck_menu_item_price_max CHECK (price <= 100000);
