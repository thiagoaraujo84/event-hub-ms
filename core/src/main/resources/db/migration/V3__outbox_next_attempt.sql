-- Linha devolvida como não roteável fica pendente, mas só é tentada de novo depois deste instante (ADR-006).
ALTER TABLE outbox ADD COLUMN next_attempt_at timestamptz;
