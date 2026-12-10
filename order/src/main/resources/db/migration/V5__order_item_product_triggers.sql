-- Order items may only reference active products, on both insert and update.
-- An unknown product leaves the variable NULL: the foreign key rejects that case (error 1452).

DELIMITER //

CREATE TRIGGER trg_order_items_bi_validate_product
BEFORE INSERT ON order_items
FOR EACH ROW
BEGIN
    DECLARE v_active BOOLEAN;

    SELECT active INTO v_active FROM ref_products WHERE product_id = NEW.product_id;

    IF v_active = FALSE THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'The item product must be active';
    END IF;
END//

CREATE TRIGGER trg_order_items_bu_validate_product
BEFORE UPDATE ON order_items
FOR EACH ROW
BEGIN
    DECLARE v_active BOOLEAN;

    SELECT active INTO v_active FROM ref_products WHERE product_id = NEW.product_id;

    IF v_active = FALSE THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'The item product must be active';
    END IF;
END//

DELIMITER ;
