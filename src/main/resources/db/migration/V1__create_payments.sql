-- Card data is limited to last four digits and expiry:
-- the full card number and CVV are never stored.
-- A declined payment says why (public), and an unknown outcome says what caused it (internal only).
create table payments (
    id                 uuid         primary key,
    merchant_id        varchar(64)  not null,
    idempotency_key    varchar(255) not null,
    status             varchar(16)  not null
        check (status in ('PENDING', 'AUTHORIZED', 'DECLINED')),
    decline_reason     varchar(32)
        check (decline_reason in ('ISSUER_DECLINED', 'BANK_UNAVAILABLE', 'OUTCOME_UNKNOWN')),
    failure_detail     varchar(32)
        check (failure_detail in ('BANK_TIMEOUT', 'BANK_NO_USABLE_ANSWER')),
    authorization_code text,
    card_last_four     char(4)      not null,
    expiry_month       smallint     not null,
    expiry_year        smallint     not null,
    currency           char(3)      not null,
    amount             bigint       not null,
    created_at         timestamptz  not null,
    updated_at         timestamptz  not null,
    constraint payments_merchant_id_idempotency_key_key unique (merchant_id, idempotency_key),
    constraint payments_declined_has_reason
        check ((status = 'DECLINED') = (decline_reason is not null)),
    constraint payments_failure_detail_only_for_unknown_outcome
        check (failure_detail is null or decline_reason is not distinct from 'OUTCOME_UNKNOWN')
);
