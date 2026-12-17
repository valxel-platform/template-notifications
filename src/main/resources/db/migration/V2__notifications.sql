-- Each person's contact details and choices, from valxel.notification.preferences.saved.v1.
-- source_* is the Kafka position of the last applied change; an older one never overwrites it.
create table notification_preferences (
    recipient        text        primary key,
    email            text,
    email_opt_in     boolean     not null,
    quiet_start      time,
    quiet_end        time,
    zone             text        not null,
    source_partition integer     not null,
    source_offset    bigint      not null,
    updated_at       timestamptz not null default now()
);

-- Requested notifications: pending until Sender sends, skips, defers (send_after) or fails them.
-- Finished rows are deleted after app.notify.retention.
create table notifications (
    id          text        primary key,
    recipient   text        not null,
    template    text        not null,
    "values"    jsonb       not null,
    product     text        not null,
    status      text        not null default 'pending' check (status in ('pending', 'sent', 'skipped', 'failed')),
    reason      text,
    attempts    integer     not null default 0,
    send_after  timestamptz,
    message_id  text,
    created_at  timestamptz not null default now(),
    finished_at timestamptz
);
create index notifications_due on notifications (created_at) where status = 'pending';
create index notifications_finished on notifications (finished_at) where status <> 'pending';
