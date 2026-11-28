-- Subscribers keeping track of what they owe each other. None of this money
-- goes through FamSub: nothing here touches invoice, subscriber.balance or the
-- bank sync. The creditor marks a peer invoice paid by hand.

-- The handshake. A request is made by email and stored whether or not that
-- email is a subscriber, so asking never reveals who is one; addressee_id is
-- filled when it is known. DECLINED still reads as pending to the requester.
CREATE TABLE peer_connection (
    id UUID PRIMARY KEY,
    requester_id UUID NOT NULL REFERENCES subscriber (id) ON DELETE CASCADE,
    addressee_email VARCHAR(255) NOT NULL,
    addressee_id UUID REFERENCES subscriber (id) ON DELETE CASCADE,
    status VARCHAR(16) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    responded_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT ck_peer_connection_status CHECK (status IN ('PENDING', 'ACCEPTED', 'DECLINED')),
    CONSTRAINT ck_peer_connection_not_self CHECK (addressee_id IS NULL OR addressee_id <> requester_id),
    CONSTRAINT uq_peer_connection_request UNIQUE (requester_id, addressee_email)
);

CREATE INDEX idx_peer_connection_addressee ON peer_connection (addressee_id);
CREATE INDEX idx_peer_connection_addressee_email ON peer_connection (addressee_email);

CREATE TABLE peer_invoice (
    id UUID PRIMARY KEY,
    creditor_id UUID NOT NULL REFERENCES subscriber (id),
    debtor_id UUID NOT NULL REFERENCES subscriber (id),
    amount NUMERIC(19, 2) NOT NULL,
    description TEXT NOT NULL,
    payment_details TEXT,
    status VARCHAR(16) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    status_changed_at TIMESTAMP WITH TIME ZONE NOT NULL,
    debtor_reported_paid_at TIMESTAMP WITH TIME ZONE,
    decline_reason TEXT,
    CONSTRAINT ck_peer_invoice_amount CHECK (amount > 0),
    CONSTRAINT ck_peer_invoice_description CHECK (BTRIM(description) <> ''),
    CONSTRAINT ck_peer_invoice_status CHECK (status IN ('OPEN', 'PAID', 'DECLINED', 'CANCELLED')),
    CONSTRAINT ck_peer_invoice_not_self CHECK (creditor_id <> debtor_id)
);

CREATE INDEX idx_peer_invoice_creditor ON peer_invoice (creditor_id);
CREATE INDEX idx_peer_invoice_debtor ON peer_invoice (debtor_id);
