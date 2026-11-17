-- S5: motivo de REJECTED, EXPIRED e FAILED; registro da remoção da cobrança no Asaas (a consulta não mostra link de
-- cobrança removida); resultados novos do webhook (vencimento, recusa e não aplicado).
ALTER TABLE payment ADD COLUMN failure_reason varchar(30)
    CHECK (failure_reason IN ('REFUSED', 'EXPIRED', 'PROVIDER_UNAVAILABLE', 'PROFILE_INCOMPLETE'));
ALTER TABLE payment ADD COLUMN charge_removed_at timestamptz;
ALTER TABLE payment ADD CONSTRAINT payment_failure_reason_ck
    CHECK (status NOT IN ('REJECTED', 'EXPIRED', 'FAILED') OR failure_reason IS NOT NULL);

ALTER TABLE webhook_event DROP CONSTRAINT webhook_event_result_check;
ALTER TABLE webhook_event ADD CONSTRAINT webhook_event_result_check
    CHECK (result IN ('APPROVED', 'REJECTED', 'EXPIRED', 'IGNORED', 'UNKNOWN_CHARGE', 'NO_EFFECT', 'NOT_CONFIRMED',
                      'NOT_APPLIED'));
