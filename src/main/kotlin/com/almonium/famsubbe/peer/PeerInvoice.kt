package com.almonium.famsubbe.peer

import com.almonium.famsubbe.subscriber.Subscriber
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import java.math.BigDecimal
import java.time.Instant
import java.util.*

enum class PeerInvoiceStatus { OPEN, PAID, DECLINED, CANCELLED }

/**
 * A debt one subscriber records against another: [debtor] owes [creditor]
 * [amount] for [description]. FamSub only keeps track. The money moves between
 * the two of them, so this never touches [Subscriber.balance], the admin's
 * invoices or the bank sync, and the creditor marks it paid by hand.
 */
@Entity
@Table(name = "peer_invoice")
class PeerInvoice {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: UUID? = null

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "creditor_id", nullable = false, updatable = false)
    var creditor: Subscriber? = null

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "debtor_id", nullable = false, updatable = false)
    var debtor: Subscriber? = null

    @Column(nullable = false, precision = 19, scale = 2, updatable = false)
    var amount: BigDecimal? = null

    @Column(nullable = false, columnDefinition = "TEXT", updatable = false)
    var description: String? = null

    /** How the creditor wants to be paid: a card number, an IBAN, "cash on Friday". */
    @Column(name = "payment_details", columnDefinition = "TEXT", updatable = false)
    var paymentDetails: String? = null

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: PeerInvoiceStatus = PeerInvoiceStatus.OPEN

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: Instant? = null

    @Column(name = "status_changed_at", nullable = false)
    var statusChangedAt: Instant? = null

    /** The debtor said they paid. Only the creditor's own mark makes it PAID. */
    @Column(name = "debtor_reported_paid_at")
    var debtorReportedPaidAt: Instant? = null

    @Column(name = "decline_reason", columnDefinition = "TEXT")
    var declineReason: String? = null
}
