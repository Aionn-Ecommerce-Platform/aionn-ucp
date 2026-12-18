ALTER TABLE ucp_checkout_sessions ADD COLUMN voucher_codes JSONB;

UPDATE ucp_checkout_sessions
   SET voucher_codes = jsonb_build_array(voucher_code)
 WHERE voucher_code IS NOT NULL
   AND length(btrim(voucher_code)) > 0;

ALTER TABLE ucp_checkout_sessions DROP COLUMN voucher_code;
