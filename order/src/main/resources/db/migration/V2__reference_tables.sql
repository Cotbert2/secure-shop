-- Local copies of the identities this service depends on, so the database can enforce referential rules.

CREATE TABLE ref_users (
    user_id       CHAR(36)    NOT NULL,
    active        BOOLEAN     NOT NULL,
    is_client     BOOLEAN     NOT NULL,
    registered_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (user_id)
) ENGINE = InnoDB;

CREATE TABLE ref_products (
    product_id    CHAR(36)    NOT NULL,
    sku           VARCHAR(50) NOT NULL,
    active        BOOLEAN     NOT NULL,
    registered_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (product_id)
) ENGINE = InnoDB;

ALTER TABLE orders
    ADD CONSTRAINT fk_orders_user FOREIGN KEY (user_id) REFERENCES ref_users (user_id);

ALTER TABLE order_items
    ADD CONSTRAINT fk_items_product FOREIGN KEY (product_id) REFERENCES ref_products (product_id);
