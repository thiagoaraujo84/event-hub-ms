-- S4: prazo da reserva paga (RN08), obrigatório em PENDING_PAYMENT e mantido depois como histórico.
ALTER TABLE registration ADD COLUMN expires_at timestamptz;
ALTER TABLE registration ADD CONSTRAINT registration_pending_expires_ck
    CHECK (status <> 'PENDING_PAYMENT' OR expires_at IS NOT NULL);
