-- Runtime settings changed by the admin. No rows are seeded: a missing key falls back to config.
CREATE TABLE app_setting (
    key        text        PRIMARY KEY,
    value      text        NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now()
);
