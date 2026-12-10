-- Orders may only be created for active client users, and an order never changes owner.

DELIMITER //

CREATE TRIGGER trg_orders_bi_validate_user
BEFORE INSERT ON orders
FOR EACH ROW
BEGIN
    DECLARE v_active BOOLEAN;
    DECLARE v_is_client BOOLEAN;

    -- An unknown user leaves both variables NULL: the foreign key rejects that case (error 1452).
    SELECT active, is_client INTO v_active, v_is_client
    FROM ref_users
    WHERE user_id = NEW.user_id;

    IF v_active = FALSE THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'The order user must be active';
    END IF;
    IF v_is_client = FALSE THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'The order user must be a client';
    END IF;
END//

CREATE TRIGGER trg_orders_bu_keep_owner
BEFORE UPDATE ON orders
FOR EACH ROW
BEGIN
    IF NEW.user_id <> OLD.user_id THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'The owner of an order cannot be changed';
    END IF;
END//

DELIMITER ;
