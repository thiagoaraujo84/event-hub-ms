-- Lista de espera (S3): posição na fila, atribuída sob o bloqueio da atividade; nula fora de WAITLISTED.
CREATE SEQUENCE registration_waitlist_seq;
ALTER TABLE registration ADD COLUMN waitlist_seq bigint;
ALTER TABLE registration ADD CONSTRAINT registration_waitlist_seq_ck
    CHECK ((status = 'WAITLISTED') = (waitlist_seq IS NOT NULL));
CREATE UNIQUE INDEX registration_waitlist_fifo_uk ON registration (activity_id, waitlist_seq)
    WHERE status = 'WAITLISTED';
