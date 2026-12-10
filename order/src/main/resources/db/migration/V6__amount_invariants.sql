-- Amount invariants enforced by the database (CHECK constraints are enforced since MySQL 8.0.16).

ALTER TABLE order_items
    ADD CONSTRAINT chk_item_quantity CHECK (quantity BETWEEN 1 AND 100),
    ADD CONSTRAINT chk_item_unit_price CHECK (unit_price >= 0),
    ADD CONSTRAINT chk_item_subtotal CHECK (subtotal = unit_price * quantity);

ALTER TABLE orders
    ADD CONSTRAINT chk_order_total CHECK (total >= 0);
