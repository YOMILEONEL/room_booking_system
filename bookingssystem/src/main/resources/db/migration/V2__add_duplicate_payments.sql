-- Task 009: Doppelzahlungen (zweite, bezahlte Stripe-Checkout-Session fuer eine bereits bezahlte Zahlung).

-- Session, die die Zahlung per Webhook tatsaechlich bezahlt hat (bei manueller Bestaetigung NULL).
ALTER TABLE payments ADD COLUMN paid_stripe_session_id VARCHAR(255) NULL;

CREATE TABLE duplicate_payments (
    id uuid NOT NULL,
    payment_id uuid NOT NULL,
    stripe_session_id varchar(255) NOT NULL,
    stripe_payment_intent_id varchar(255),
    stripe_event_id varchar(255),
    amount numeric(10,2) NOT NULL,
    detected_at timestamp(6) with time zone NOT NULL,
    resolved_at timestamp(6) with time zone,
    PRIMARY KEY (id),
    CONSTRAINT uk_duplicate_payments_session UNIQUE (stripe_session_id),
    CONSTRAINT fk_duplicate_payments_payment FOREIGN KEY (payment_id) REFERENCES payments (id)
);

CREATE INDEX idx_duplicate_payments_payment ON duplicate_payments (payment_id);
