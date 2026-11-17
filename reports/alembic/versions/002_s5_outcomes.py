"""EXPIRED registrations and payment rejections (S5). Roll-forward only."""

from alembic import op

revision = "002_s5_outcomes"
down_revision = "001_reports"
branch_labels = None
depends_on = None


def upgrade():
    op.execute("ALTER TABLE registration_projection DROP CONSTRAINT registration_projection_status_check")
    op.execute("""
        ALTER TABLE registration_projection ADD CONSTRAINT registration_projection_status_check
        CHECK (status IN ('WAITLISTED','PENDING_PAYMENT','CONFIRMED','CANCELLED','EXPIRED'))
    """)
    op.execute("""
        CREATE TABLE payment_rejection_projection (
            registration_id uuid PRIMARY KEY, payment_id uuid NOT NULL,
            source_version bigint NOT NULL CHECK (source_version > 0),
            occurred_at timestamptz NOT NULL, updated_at timestamptz NOT NULL
        )
    """)


def downgrade():
    raise RuntimeError("ROLL_FORWARD_ONLY")
