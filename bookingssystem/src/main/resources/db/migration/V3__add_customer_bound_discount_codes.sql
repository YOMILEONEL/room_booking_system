-- Task 007: Kundengebundene Rabattcodes mit Einloese-Status.

-- Kunde, an den der Code gebunden ist (NULL = allgemeiner Code). Der Code gehoert dem Kunden:
-- wird der Kunde geloescht, wird der Code mitgeloescht (SET NULL wuerde ihn allgemein machen).
ALTER TABLE discount_codes ADD COLUMN customer_id uuid NULL;
-- Zeitpunkt der Einloesung und die einloesende Buchung (beide NULL = nicht eingeloest).
ALTER TABLE discount_codes ADD COLUMN consumed_at timestamp(6) with time zone NULL;
ALTER TABLE discount_codes ADD COLUMN consumed_by_booking_id uuid NULL;

ALTER TABLE discount_codes ADD CONSTRAINT fk_discount_codes_customer
    FOREIGN KEY (customer_id) REFERENCES users (id) ON DELETE CASCADE;
ALTER TABLE discount_codes ADD CONSTRAINT fk_discount_codes_consumed_by_booking
    FOREIGN KEY (consumed_by_booking_id) REFERENCES booking (booking_id) ON DELETE SET NULL;

CREATE INDEX idx_discount_codes_customer ON discount_codes (customer_id);
CREATE INDEX idx_discount_codes_consumed_by_booking ON discount_codes (consumed_by_booking_id);
