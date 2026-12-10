-- Separation of duties (T-18, CWE-266): whoever created an order cannot be the one who changes its status.
-- V8 merged the owner and transition rules into a single BEFORE UPDATE trigger so the order of the checks stays
-- explicit; this migration keeps that trigger and appends the new check to it instead of adding a second one.
--
-- Status changes are the only writes covered. Every application path that changes the status (confirm, complete,
-- cancel) sets updated_by to the acting operator; soft delete and item edits do not change the status, so they
-- are not affected.

DROP TRIGGER trg_orders_bu_validate;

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

    IF NEW.order_status <> OLD.order_status
       AND (NEW.updated_by IS NULL OR NEW.updated_by = OLD.user_id) THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'The owner of an order cannot change its status, and the acting user is required';
    END IF;
END//

DELIMITER ;
