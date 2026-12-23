-- Tomato Live: tables, primary keys and foreign keys. Invariant-carrying CHECKs and indexes are in V2.

CREATE TABLE app_user (
    id            uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    email         text UNIQUE,
    password_hash text,
    role          text        NOT NULL,
    display_name  text        NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE customer (
    id       uuid PRIMARY KEY REFERENCES app_user (id),
    home_lat double precision,
    home_lng double precision
);

CREATE TABLE restaurant (
    id                   uuid PRIMARY KEY REFERENCES app_user (id),
    name                 text             NOT NULL,
    lat                  double precision NOT NULL,
    lng                  double precision NOT NULL,
    cell                 text             NOT NULL,
    default_prep_minutes integer          NOT NULL DEFAULT 15
);

CREATE TABLE menu_item (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    restaurant_id uuid           NOT NULL REFERENCES restaurant (id),
    name          text           NOT NULL,
    price         numeric(10, 2) NOT NULL
);

CREATE TABLE rider (
    id             uuid PRIMARY KEY REFERENCES app_user (id),
    capacity       integer NOT NULL DEFAULT 2,
    active_load    integer NOT NULL DEFAULT 0,
    pending_offers integer NOT NULL DEFAULT 0,
    version        bigint  NOT NULL DEFAULT 0
);

CREATE TABLE orders (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    customer_id   uuid             NOT NULL REFERENCES customer (id),
    restaurant_id uuid             NOT NULL REFERENCES restaurant (id),
    rider_id      uuid REFERENCES rider (id),
    status        text             NOT NULL DEFAULT 'PLACED',
    payment_status text            NOT NULL DEFAULT 'UNPAID',
    total         numeric(10, 2)   NOT NULL,
    currency      text             NOT NULL DEFAULT 'INR',
    pickup_lat    double precision NOT NULL,
    pickup_lng    double precision NOT NULL,
    drop_lat      double precision NOT NULL,
    drop_lng      double precision NOT NULL,
    cell          text             NOT NULL,
    prep_minutes  integer          NOT NULL DEFAULT 15,
    placed_at     timestamptz      NOT NULL DEFAULT now(),
    paid_at       timestamptz,
    accepted_at   timestamptz,
    ready_at      timestamptz,
    assigned_at   timestamptz,
    picked_up_at  timestamptz,
    delivered_at  timestamptz,
    cancelled_at  timestamptz,
    cancel_reason text,
    promised_at   timestamptz,
    version       bigint           NOT NULL DEFAULT 0
);

CREATE TABLE order_item (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id     uuid           NOT NULL REFERENCES orders (id),
    menu_item_id uuid,
    name         text           NOT NULL,
    quantity     integer        NOT NULL,
    unit_price   numeric(10, 2) NOT NULL,
    line_total   numeric(10, 2) NOT NULL
);

CREATE TABLE order_status_history (
    id          bigserial PRIMARY KEY,
    order_id    uuid        NOT NULL REFERENCES orders (id),
    from_status text,
    to_status   text        NOT NULL,
    actor_id    uuid,
    actor_role  text        NOT NULL,
    note        text,
    at          timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE idempotency_key (
    customer_id     uuid        NOT NULL REFERENCES customer (id),
    idem_key        text        NOT NULL,
    request_hash    text        NOT NULL,
    order_id        uuid REFERENCES orders (id),
    response_status integer,
    response_body   jsonb,
    created_at      timestamptz NOT NULL DEFAULT now(),
    expires_at      timestamptz NOT NULL DEFAULT now() + interval '24 hours',
    PRIMARY KEY (customer_id, idem_key)
);

-- order_id has no FK on purpose: a signed event for an unknown order must still be recorded.
CREATE TABLE payment_event (
    id          text PRIMARY KEY,
    type        text        NOT NULL,
    order_id    uuid,
    amount      numeric(10, 2),
    signed_at   bigint,
    result      text        NOT NULL,
    raw         jsonb,
    received_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE dispatch_job (
    order_id    uuid PRIMARY KEY REFERENCES orders (id),
    status      text        NOT NULL DEFAULT 'PENDING',
    run_at      timestamptz NOT NULL DEFAULT now(),
    attempts    integer     NOT NULL DEFAULT 0,
    last_result text,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE offer (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id     uuid        NOT NULL REFERENCES orders (id),
    rider_id     uuid        NOT NULL REFERENCES rider (id),
    status       text        NOT NULL DEFAULT 'PENDING',
    attempt_no   integer     NOT NULL DEFAULT 1,
    distance_m   integer,
    batched      boolean     NOT NULL DEFAULT false,
    surge_level  text,
    created_at   timestamptz NOT NULL DEFAULT now(),
    expires_at   timestamptz NOT NULL,
    responded_at timestamptz
);

CREATE TABLE assignment (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id    uuid        NOT NULL REFERENCES orders (id),
    rider_id    uuid        NOT NULL REFERENCES rider (id),
    offer_id    uuid        NOT NULL REFERENCES offer (id),
    status      text        NOT NULL DEFAULT 'ACTIVE',
    assigned_at timestamptz NOT NULL DEFAULT now(),
    ended_at    timestamptz
);

CREATE TABLE delay_classification (
    id               bigserial PRIMARY KEY,
    order_id         uuid        NOT NULL REFERENCES orders (id),
    primary_reason   text        NOT NULL,
    secondary_reason text,
    evidence         jsonb,
    classified_at    timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE rider_location_sample (
    rider_id uuid             NOT NULL REFERENCES rider (id),
    at       timestamptz      NOT NULL,
    lat      double precision NOT NULL,
    lng      double precision NOT NULL,
    PRIMARY KEY (rider_id, at)
);

-- Spring Modulith 2.2 JDBC/JPA event registry (schemas/v2/schema-postgresql*.sql from spring-modulith-events-jdbc).
CREATE TABLE event_publication (
    id                     uuid                     NOT NULL,
    listener_id            text                     NOT NULL,
    event_type             text                     NOT NULL,
    serialized_event       text                     NOT NULL,
    publication_date       timestamp with time zone NOT NULL,
    completion_date        timestamp with time zone,
    status                 text,
    completion_attempts    integer,
    last_resubmission_date timestamp with time zone,
    PRIMARY KEY (id)
);
CREATE INDEX event_publication_serialized_event_hash_idx ON event_publication USING hash (serialized_event);
CREATE INDEX event_publication_by_completion_date_idx ON event_publication (completion_date);

CREATE TABLE event_publication_archive (
    id                     uuid                     NOT NULL,
    listener_id            text                     NOT NULL,
    event_type             text                     NOT NULL,
    serialized_event       text                     NOT NULL,
    publication_date       timestamp with time zone NOT NULL,
    completion_date        timestamp with time zone,
    status                 text,
    completion_attempts    integer,
    last_resubmission_date timestamp with time zone,
    PRIMARY KEY (id)
);
CREATE INDEX event_publication_archive_serialized_event_hash_idx ON event_publication_archive USING hash (serialized_event);
CREATE INDEX event_publication_archive_by_completion_date_idx ON event_publication_archive (completion_date);
