-- Idempotent upserts for the reference tables. Arguments are validated inside the database.

DELIMITER //

CREATE PROCEDURE sp_register_user_ref(
    IN p_user_id   CHAR(36),
    IN p_active    BOOLEAN,
    IN p_is_client BOOLEAN
)
BEGIN
    IF p_user_id IS NULL
       OR p_user_id NOT REGEXP '^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$' THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'p_user_id must be a non-null UUID';
    END IF;
    IF p_active IS NULL THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'p_active must not be null';
    END IF;
    IF p_is_client IS NULL THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'p_is_client must not be null';
    END IF;

    INSERT INTO ref_users (user_id, active, is_client)
    VALUES (p_user_id, p_active, p_is_client)
    ON DUPLICATE KEY UPDATE active = VALUES(active), is_client = VALUES(is_client);
END//

CREATE PROCEDURE sp_register_product_ref(
    IN p_product_id CHAR(36),
    IN p_sku        VARCHAR(50),
    IN p_active     BOOLEAN
)
BEGIN
    IF p_product_id IS NULL
       OR p_product_id NOT REGEXP '^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$' THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'p_product_id must be a non-null UUID';
    END IF;
    IF p_sku IS NULL OR TRIM(p_sku) = '' THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'p_sku must not be null or blank';
    END IF;
    IF p_active IS NULL THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'p_active must not be null';
    END IF;

    INSERT INTO ref_products (product_id, sku, active)
    VALUES (p_product_id, p_sku, p_active)
    ON DUPLICATE KEY UPDATE sku = VALUES(sku), active = VALUES(active);
END//

DELIMITER ;
