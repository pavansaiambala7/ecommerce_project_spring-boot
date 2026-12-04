-- Seed accounts, as in the monolith's data. ON CONFLICT leaves an existing
-- database alone, so this is safe on every start.
INSERT INTO customer (id, address, email, password, role, username) VALUES (1, '123, Albany Street', 'admin@nyan.cat', '$2b$10$aqmPdKKyM0IzUcRqvDjh6O24Uqz7tGhTzAOpklwHfWyMm/SQkRdpu', 'ROLE_ADMIN', 'admin') ON CONFLICT DO NOTHING;
INSERT INTO customer (id, address, email, password, role, username) VALUES (2, '765, 5th Avenue', 'lisa@gmail.com', '$2b$10$pFwHGuBODZ9Ve3nvwHLMveYA/GUXzTzxKzkNk0fxhkNFFUlErMxCi', 'ROLE_NORMAL', 'lisa') ON CONFLICT DO NOTHING;

-- Explicit ids above leave the sequence behind; move it past them so the next
-- registration does not collide. setval never moves it backwards past live data.
SELECT setval('customer_id_seq', GREATEST((SELECT max(id) FROM customer), 1));
