package com.almonium.famsubbe.peer

import java.math.BigDecimal
import java.time.Instant
import java.util.*

enum class PeerConnectionDirection { OUTGOING, INCOMING }

/** Which side of a peer invoice the signed-in subscriber is on. */
enum class PeerInvoiceRole { CREDITOR, DEBTOR }

/** GET /subscriber/peers: everything between the signed-in subscriber and their friends. */
data class PeerOverviewResponse(
    val connections: List<PeerConnectionResponse>,
    val invoices: List<PeerInvoiceResponse>,
    /** Open invoices the subscriber issued. */
    val totalOwedToMe: BigDecimal,
    /** Open invoices issued to the subscriber. */
    val totalIOwe: BigDecimal
)

/**
 * A connection from the signed-in subscriber's side. An outgoing request that
 * is not accepted carries only the email they typed: no id and no name, whoever
 * that email does or does not belong to.
 */
data class PeerConnectionResponse(
    val id: UUID,
    val direction: PeerConnectionDirection,
    /** PENDING or ACCEPTED. */
    val status: PeerConnectionStatus,
    val peerSubscriberId: UUID?,
    val peerName: String?,
    val peerEmail: String,
    val createdAt: Instant
)

data class PeerConnectionRequest(val email: String? = null)

data class PeerInvoiceResponse(
    val id: UUID,
    val role: PeerInvoiceRole,
    val peerSubscriberId: UUID,
    val peerName: String,
    val amount: BigDecimal,
    val description: String,
    val paymentDetails: String?,
    val status: PeerInvoiceStatus,
    val createdAt: Instant,
    val statusChangedAt: Instant,
    val debtorReportedPaidAt: Instant?,
    val declineReason: String?
)

data class PeerInvoiceCreateRequest(
    val debtorSubscriberId: UUID? = null,
    val amount: BigDecimal? = null,
    val description: String? = null,
    val paymentDetails: String? = null
)

data class PeerInvoiceDeclineRequest(val reason: String? = null)
