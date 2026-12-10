-- Baseline schema, equivalent to the current JPA mapping of Order and OrderItem.

CREATE TABLE orders (
    id           CHAR(36)      NOT NULL,
    user_id      CHAR(36)      NOT NULL,
    order_status VARCHAR(20)   NOT NULL,
    observations VARCHAR(500)  NULL,
    total        DECIMAL(14,2) NOT NULL,
    version      INT           NOT NULL,
    created_at   DATETIME(6)   NOT NULL,
    updated_at   DATETIME(6)   NOT NULL,
    deleted_at   DATETIME(6)   NULL,
    PRIMARY KEY (id),
    INDEX idx_order_user_id (user_id),
    INDEX idx_order_status (order_status),
    INDEX idx_order_created_at (created_at)
) ENGINE = InnoDB;

CREATE TABLE order_items (
    id           CHAR(36)      NOT NULL,
    order_id     CHAR(36)      NOT NULL,
    product_id   CHAR(36)      NOT NULL,
    product_name VARCHAR(150)  NOT NULL,
    product_sku  VARCHAR(50)   NOT NULL,
    unit_price   DECIMAL(14,2) NOT NULL,
    quantity     INT           NOT NULL,
    subtotal     DECIMAL(14,2) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uq_order_item UNIQUE (order_id, product_id),
    CONSTRAINT fk_items_order FOREIGN KEY (order_id) REFERENCES orders (id),
    INDEX idx_order_item_product_id (product_id)
) ENGINE = InnoDB;
