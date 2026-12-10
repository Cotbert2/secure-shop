-- MySQL would allow a second BEFORE UPDATE trigger (FOLLOWS/PRECEDES), but a single trigger keeps the
-- order of the checks explicit. The owner rule from V4 is merged here with the status transition rule.

DROP TRIGGER trg_orders_bu_keep_owner;

DELIMITER //

CREATE TRIGGER trg_orders_bu_validate
BEFORE UPDATE ON orders
FOR EACH ROW
BEGIN
    DECLARE v_message VARCHAR(128);

    IF NEW.user_id <> OLD.user_id THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'The owner of an order cannot be changed';
    END IF;

    IF NEW.order_status <> OLD.order_status
       AND NOT (
            (OLD.order_status = 'PENDING'   AND NEW.order_status IN ('CONFIRMED', 'CANCELLED'))
         OR (OLD.order_status = 'CONFIRMED' AND NEW.order_status IN ('COMPLETED', 'CANCELLED'))
       ) THEN
        -- MESSAGE_TEXT accepts only a literal or a variable, not an expression.
        SET v_message = CONCAT('Invalid status transition from ', OLD.order_status, ' to ', NEW.order_status);
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = v_message;
    END IF;
END//

DELIMITER ;
