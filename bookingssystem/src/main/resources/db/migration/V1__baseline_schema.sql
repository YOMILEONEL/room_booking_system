-- Baseline (PostgreSQL): Schema der JPA-Entities VOR Task 009, erzeugt per Hibernate-Schema-Export
-- (PostgreSQLDialect, jakarta.persistence.schema-generation.scripts.action=create), danach nur
-- umformatiert/kommentiert. Spaltentypen sind exakt die, die Hibernate 6 fuer "validate" erwartet
-- (uuid, timestamp(6) with time zone fuer Instant, numeric(10,2), float(53) = double precision).
--
-- Eine bestehende Datenbank, die frueher per ddl-auto=update entstanden ist, wird NICHT damit
-- veraendert: Flyway markiert V1 dort nur als Baseline (baseline-on-migrate, baseline-version=1).
-- Ausgefuehrt wird V1 nur auf einer leeren Datenbank.
--
-- Bekannte Abweichungen der bestehenden (per ddl-auto=update entstandenen) Datenbank, V1 bleibt
-- bewusst entity-treu: users.email hat dort KEINEN Unique-Constraint, users.role keinen CHECK, und
-- FK-/UK-Namen sind Hibernate-Hashes. Nachziehen waere ein eigener Task (vorher auf doppelte
-- E-Mails pruefen), nicht Teil von V2.

CREATE TABLE users (
    id uuid NOT NULL,
    customer_type varchar(255) CHECK (customer_type IN ('ORGANISATION','KUNDE')),
    email varchar(255) NOT NULL UNIQUE,
    first_name varchar(255),
    last_name varchar(255),
    organisation_name varchar(255),
    password varchar(255) NOT NULL,
    phone_number varchar(255),
    profile_image_url TEXT,
    role varchar(255) CHECK (role IN ('ADMIN','MEMBER')),
    PRIMARY KEY (id)
);

CREATE TABLE room (
    id uuid NOT NULL,
    active boolean NOT NULL DEFAULT true,
    capacity integer NOT NULL,
    price_per_day numeric(10,2) NOT NULL,
    size_square_meters float(53),
    description varchar(2000),
    city varchar(255),
    image_url varchar(255),
    location varchar(255) NOT NULL,
    name varchar(255) NOT NULL,
    room_status varchar(255) CHECK (room_status IN ('GEBUCHT','VERFUGBAR')),
    PRIMARY KEY (id)
);

CREATE TABLE room_images (
    id uuid NOT NULL,
    position integer NOT NULL,
    room_id uuid NOT NULL,
    image_url varchar(255),
    PRIMARY KEY (id)
);

CREATE TABLE booking (
    booking_id uuid NOT NULL,
    end_time date,
    start_time date,
    created_at timestamp(6) with time zone,
    room_id uuid NOT NULL,
    user_id uuid NOT NULL,
    PRIMARY KEY (booking_id)
);

CREATE TABLE payments (
    id uuid NOT NULL,
    amount numeric(10,2) NOT NULL,
    created_at timestamp(6) with time zone,
    paid_at timestamp(6) with time zone,
    booking_id uuid NOT NULL UNIQUE,
    status varchar(20) NOT NULL CHECK (status IN ('PENDING','PAID')),
    applied_discount_code varchar(80),
    stripe_checkout_session_id varchar(255),
    PRIMARY KEY (id)
);

CREATE TABLE invoices (
    id uuid NOT NULL,
    amount numeric(10,2) NOT NULL,
    invoice_date date NOT NULL,
    created_at timestamp(6) with time zone,
    payment_id uuid NOT NULL UNIQUE,
    invoice_number varchar(40) NOT NULL UNIQUE,
    customer_email_snapshot varchar(255) NOT NULL,
    room_name_snapshot varchar(255) NOT NULL,
    PRIMARY KEY (id)
);

CREATE TABLE discount_codes (
    id uuid NOT NULL,
    active boolean NOT NULL,
    discount_value numeric(10,2) NOT NULL,
    valid_from date NOT NULL,
    valid_until date NOT NULL,
    type varchar(20) NOT NULL CHECK (type IN ('PERCENT','ABSOLUTE')),
    code varchar(255) NOT NULL UNIQUE,
    PRIMARY KEY (id)
);

CREATE TABLE refresh_tokens (
    id uuid NOT NULL,
    revoked boolean NOT NULL,
    created_at timestamp(6) with time zone,
    expires_at timestamp(6) with time zone,
    user_id uuid NOT NULL,
    token varchar(255) NOT NULL UNIQUE,
    PRIMARY KEY (id)
);

CREATE TABLE password_reset_tokens (
    id uuid NOT NULL,
    used boolean NOT NULL,
    created_at timestamp(6) with time zone,
    expires_at timestamp(6) with time zone,
    user_id uuid NOT NULL,
    token varchar(255) NOT NULL UNIQUE,
    PRIMARY KEY (id)
);

CREATE TABLE assistant_sessions (
    id uuid NOT NULL,
    created_at timestamp(6) with time zone NOT NULL,
    user_id uuid NOT NULL,
    PRIMARY KEY (id)
);

CREATE TABLE assistant_messages (
    id uuid NOT NULL,
    created_at timestamp(6) with time zone NOT NULL,
    session_id uuid,
    user_id uuid NOT NULL,
    role varchar(20) NOT NULL CHECK (role IN ('USER','ASSISTANT')),
    content TEXT NOT NULL,
    PRIMARY KEY (id)
);

ALTER TABLE assistant_messages ADD CONSTRAINT fk_assistant_messages_session FOREIGN KEY (session_id) REFERENCES assistant_sessions (id);
ALTER TABLE assistant_messages ADD CONSTRAINT fk_assistant_messages_user FOREIGN KEY (user_id) REFERENCES users (id);
ALTER TABLE assistant_sessions ADD CONSTRAINT fk_assistant_sessions_user FOREIGN KEY (user_id) REFERENCES users (id);
ALTER TABLE booking ADD CONSTRAINT fk_booking_room FOREIGN KEY (room_id) REFERENCES room (id);
ALTER TABLE booking ADD CONSTRAINT fk_booking_user FOREIGN KEY (user_id) REFERENCES users (id);
ALTER TABLE invoices ADD CONSTRAINT fk_invoices_payment FOREIGN KEY (payment_id) REFERENCES payments (id);
ALTER TABLE password_reset_tokens ADD CONSTRAINT fk_password_reset_tokens_user FOREIGN KEY (user_id) REFERENCES users (id);
ALTER TABLE payments ADD CONSTRAINT fk_payments_booking FOREIGN KEY (booking_id) REFERENCES booking (booking_id);
ALTER TABLE refresh_tokens ADD CONSTRAINT fk_refresh_tokens_user FOREIGN KEY (user_id) REFERENCES users (id);
ALTER TABLE room_images ADD CONSTRAINT fk_room_images_room FOREIGN KEY (room_id) REFERENCES room (id);
