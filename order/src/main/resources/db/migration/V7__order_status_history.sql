-- Audit trail of status changes, written by the database itself.

ALTER TABLE orders
    ADD COLUMN updated_by CHAR(36) NULL;

CREATE TABLE order_status_history (
    id          BIGINT      NOT NULL AUTO_INCREMENT,
    order_id    CHAR(36)    NOT NULL,
    from_status VARCHAR(20) NOT NULL,
    to_status   VARCHAR(20) NOT NULL,
    changed_by  CHAR(36)    NULL,
    changed_at  DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    CONSTRAINT fk_history_order FOREIGN KEY (order_id) REFERENCES orders (id),
    INDEX idx_history_order (order_id, changed_at)
) ENGINE = InnoDB;

DELIMITER //

CREATE TRIGGER trg_orders_au_log_status
AFTER UPDATE ON orders
FOR EACH ROW
BEGIN
    IF NEW.order_status <> OLD.order_status THEN
        INSERT INTO order_status_history (order_id, from_status, to_status, changed_by)
        VALUES (NEW.id, OLD.order_status, NEW.order_status, NEW.updated_by);
    END IF;
END//

DELIMITER ;
