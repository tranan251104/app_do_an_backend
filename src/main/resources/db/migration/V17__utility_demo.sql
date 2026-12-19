INSERT INTO ledger_accounts (id, code, owner_type)
VALUES (gen_random_uuid(), 'SYSTEM:UTILITY_DEMO', 'SYSTEM')
ON CONFLICT (code) DO NOTHING;

INSERT INTO promotions (id, code, title, description, category, active, valid_from)
VALUES
    (gen_random_uuid(), 'ANPAY_DEMO_PERCENT', 'Giảm 10% demo', 'Áp dụng cho đơn hàng mẫu trong AnPay.', 'Demo', true, now()),
    (gen_random_uuid(), 'ANPAY_DEMO_FIXED', 'Giảm 20.000 đ demo', 'Áp dụng cho đơn hàng mẫu trong AnPay.', 'Demo', true, now()),
    (gen_random_uuid(), 'ANPAY_DEMO_CASHBACK', 'Hoàn 10.000 đ demo', 'Hoàn vào ví thử nghiệm sau khi thanh toán đơn mẫu.', 'Demo', true, now())
ON CONFLICT (code) DO NOTHING;
