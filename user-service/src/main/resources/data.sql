-- The demo shopper, as in the monolith's data. ON CONFLICT leaves an existing
-- database alone, so this is safe on every start. There is no admin row: the
-- admin is created by AdminSeeder from SEED_ADMIN_PASSWORD, or not at all.
INSERT INTO customer (id, address, email, password, role, username) VALUES (2, '765, 5th Avenue', 'lisa@gmail.com', '$2b$10$pFwHGuBODZ9Ve3nvwHLMveYA/GUXzTzxKzkNk0fxhkNFFUlErMxCi', 'ROLE_NORMAL', 'lisa') ON CONFLICT DO NOTHING;

-- Explicit ids above leave the sequence behind; move it past them so the next
-- registration does not collide. setval never moves it backwards past live data.
SELECT setval('customer_id_seq', GREATEST((SELECT max(id) FROM customer), 1));
