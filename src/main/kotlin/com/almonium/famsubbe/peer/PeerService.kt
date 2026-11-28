package com.almonium.famsubbe.peer

import com.almonium.famsubbe.invoice.EmailFormat
import com.almonium.famsubbe.subscriber.Subscriber
import com.almonium.famsubbe.subscriber.SubscriberRepository
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import java.math.BigDecimal
import java.time.Instant
import java.util.*

/**
 * Subscribers keeping track of what they owe each other. Two of them connect
 * by a handshake (one asks by email, the other accepts), and then either can
 * invoice the other. FamSub is only the notebook: the money moves between the
 * two of them, so nothing here touches a balance, an admin invoice or the bank
 * sync, and an invoice is paid when its creditor says so.
 *
 * Every method takes the signed-in subscriber's email and acts only on rows
 * they are part of; anything else is "not found".
 */
@Service
@Transactional
class PeerService(
    private val connectionRepository: PeerConnectionRepository,
    private val invoiceRepository: PeerInvoiceRepository,
    private val subscriberRepository: SubscriberRepository,
    private val events: ApplicationEventPublisher
) {
    companion object {
        const val MAX_WAITING_REQUESTS = 20
        const val MAX_TEXT_LENGTH = 500
        val MAX_AMOUNT: BigDecimal = BigDecimal("1000000.00")
    }

    @Transactional(readOnly = true)
    fun getOverview(email: String): PeerOverviewResponse {
        val me = me(email)
        val invoices = invoiceRepository.findInvolving(requireNotNull(me.id))
        fun openTotal(role: PeerInvoiceRole) = invoices
            .filter { it.status == PeerInvoiceStatus.OPEN && it.roleOf(me) == role }
            .fold(BigDecimal.ZERO.setScale(2)) { sum, it -> sum + requireNotNull(it.amount) }

        return PeerOverviewResponse(
            connections = connectionsOf(me).filter { it.visibleTo(me) }.map { it.toResponse(me) },
            invoices = invoices.map { it.toResponse(me) },
            totalOwedToMe = openTotal(PeerInvoiceRole.CREDITOR),
            totalIOwe = openTotal(PeerInvoiceRole.DEBTOR)
        )
    }

    /**
     * Asks whoever has [request]'s email to connect. The answer looks the same
     * whether or not that email is a subscriber: a pending request. If they had
     * already asked us, the two requests meet and the connection is made.
     */
    fun requestConnection(email: String, request: PeerConnectionRequest): PeerConnectionResponse {
        val me = me(email)
        val theirEmail = request.email?.trim()?.lowercase().orEmpty()
        require(theirEmail.length in 3..255 && '@' in theirEmail) { "Enter your friend's email" }
        require(!theirEmail.equals(me.email?.trim(), ignoreCase = true)) { "That is your own email" }

        val mine = connectionsOf(me)
        mine.firstOrNull { it.isOutgoingFor(me) && it.addresseeEmail == theirEmail }
            ?.let { return it.toResponse(me) }
        mine.firstOrNull { !it.isOutgoingFor(me) && it.requester?.email?.trim().equals(theirEmail, ignoreCase = true) }
            ?.let { return accept(me, it).toResponse(me) }

        check(mine.count { it.isOutgoingFor(me) && it.status != PeerConnectionStatus.ACCEPTED } < MAX_WAITING_REQUESTS) {
            "You already have $MAX_WAITING_REQUESTS requests waiting. Cancel one first."
        }

        val them = subscriberRepository.findByEmailIgnoreCase(theirEmail)
        val connection = connectionRepository.save(
            PeerConnection().apply {
                requester = me
                addresseeEmail = theirEmail
                addressee = them
                createdAt = Instant.now()
            }
        )
        if (them != null) {
            notify(
                to = them, from = me,
                subject = "${me.name} wants to connect on FamSub",
                preheader = "Accept and you two can keep track of what you owe each other.",
                eyebrow = "Friend request",
                headline = "${me.name} wants to connect",
                lead = "${me.name} (${me.email}) would like to keep track of money between you two on FamSub. " +
                    "Once you accept, either of you can send the other an invoice. Nothing happens until you do."
            )
        }
        return connection.toResponse(me)
    }

    fun acceptConnection(email: String, connectionId: UUID): PeerConnectionResponse {
        val me = me(email)
        val connection = visibleConnection(me, connectionId)
        check(!connection.isOutgoingFor(me)) { "Only the person you asked can accept this request" }
        return accept(me, connection).toResponse(me)
    }

    /**
     * Cancels a request, declines one, or disconnects, depending on which side
     * [email] is on. Invoices already between the two stay as they are.
     */
    fun removeConnection(email: String, connectionId: UUID) {
        val me = me(email)
        val connection = visibleConnection(me, connectionId)
        if (connection.isOutgoingFor(me) || connection.status == PeerConnectionStatus.ACCEPTED) {
            connectionRepository.delete(connection)
        } else {
            // Kept, so the requester still sees "pending" and cannot ask again and again.
            connection.addressee = me
            connection.status = PeerConnectionStatus.DECLINED
            connection.respondedAt = Instant.now()
            connectionRepository.save(connection)
        }
    }

    fun createInvoice(email: String, request: PeerInvoiceCreateRequest): PeerInvoiceResponse {
        val me = me(email)
        val debtorId = requireNotNull(request.debtorSubscriberId) { "debtorSubscriberId is required" }
        val debtor = connectionsOf(me)
            .firstOrNull { it.status == PeerConnectionStatus.ACCEPTED && it.otherThan(me)?.id == debtorId }
            ?.otherThan(me)
            ?: throw IllegalArgumentException("You can only invoice someone you are connected with")

        val amount = requireNotNull(request.amount) { "amount is required" }
        require(amount.signum() > 0) { "The amount must be more than zero" }
        require(amount.stripTrailingZeros().scale() <= 2) { "The amount can have at most two decimals" }
        require(amount <= MAX_AMOUNT) { "The amount is too large" }
        val description = request.description?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw IllegalArgumentException("Say what the invoice is for")
        val paymentDetails = request.paymentDetails?.trim()?.takeIf { it.isNotEmpty() }
        require(description.length <= MAX_TEXT_LENGTH) { "Keep the description under $MAX_TEXT_LENGTH characters" }
        require((paymentDetails?.length ?: 0) <= MAX_TEXT_LENGTH) {
            "Keep the payment details under $MAX_TEXT_LENGTH characters"
        }

        val now = Instant.now()
        val invoice = invoiceRepository.save(
            PeerInvoice().apply {
                creditor = me
                this.debtor = debtor
                this.amount = amount.setScale(2)
                this.description = description
                this.paymentDetails = paymentDetails
                createdAt = now
                statusChangedAt = now
            }
        )
        val money = EmailFormat.money(invoice.amount)
        notify(
            to = debtor, from = me,
            subject = "${me.name} sent you an invoice: $money",
            preheader = "$description. Pay ${me.name} directly, not FamSub.",
            eyebrow = "Invoice from ${me.name}",
            headline = "${me.name} says you owe them",
            lead = "Pay ${me.name} directly, not FamSub. They mark it paid once the money arrives. " +
                "Don’t agree with it? You can decline it in your cabinet.",
            amount = invoice.amount,
            notes = listOfNotNull(
                PeerEmailNote("What for", description),
                paymentDetails?.let { PeerEmailNote("How to pay ${me.name}", it) }
            )
        )
        return invoice.toResponse(me)
    }

    /** The creditor has the money. */
    fun markPaid(email: String, invoiceId: UUID): PeerInvoiceResponse =
        change(email, invoiceId, PeerInvoiceRole.CREDITOR, PeerInvoiceStatus.OPEN, PeerInvoiceStatus.PAID) { invoice, me, debtor ->
            val money = EmailFormat.money(invoice.amount)
            notify(
                to = debtor, from = me,
                subject = "${me.name} got your $money",
                preheader = "The invoice is marked paid. Nothing left to do.",
                eyebrow = "Invoice from ${me.name}",
                badge = "PAID",
                headline = "Paid, thank you",
                lead = "${me.name} marked this invoice paid. There’s nothing left to do.",
                amount = invoice.amount,
                notes = listOf(whatFor(invoice))
            )
        }

    /** Marked paid by mistake, or the money never arrived. */
    fun reopen(email: String, invoiceId: UUID): PeerInvoiceResponse =
        change(email, invoiceId, PeerInvoiceRole.CREDITOR, PeerInvoiceStatus.PAID, PeerInvoiceStatus.OPEN) { invoice, me, debtor ->
            val money = EmailFormat.money(invoice.amount)
            notify(
                to = debtor, from = me,
                subject = "${me.name} reopened a $money invoice",
                preheader = "It was marked paid, and is open again.",
                eyebrow = "Invoice from ${me.name}",
                headline = "This invoice is open again",
                lead = "${me.name} had marked it paid and has now reopened it. " +
                    "If you did pay, reply to this email and sort it out together.",
                amount = invoice.amount,
                notes = listOf(whatFor(invoice))
            )
        }

    fun cancel(email: String, invoiceId: UUID): PeerInvoiceResponse =
        change(email, invoiceId, PeerInvoiceRole.CREDITOR, PeerInvoiceStatus.OPEN, PeerInvoiceStatus.CANCELLED) { invoice, me, debtor ->
            notify(
                to = debtor, from = me,
                subject = "Cancelled: ${me.name}’s ${EmailFormat.money(invoice.amount)} invoice",
                preheader = "Please don’t pay it.",
                eyebrow = "Invoice from ${me.name}",
                badge = "CANCELLED",
                badgeMuted = true,
                headline = "This invoice is cancelled",
                lead = "${me.name} cancelled it. Please don’t pay it.",
                amount = invoice.amount,
                amountStruck = true,
                notes = listOf(whatFor(invoice))
            )
        }

    /** The debtor does not agree they owe this. */
    fun decline(email: String, invoiceId: UUID, request: PeerInvoiceDeclineRequest): PeerInvoiceResponse {
        val reason = request.reason?.trim()?.takeIf { it.isNotEmpty() }
        require((reason?.length ?: 0) <= MAX_TEXT_LENGTH) { "Keep the reason under $MAX_TEXT_LENGTH characters" }
        return change(email, invoiceId, PeerInvoiceRole.DEBTOR, PeerInvoiceStatus.OPEN, PeerInvoiceStatus.DECLINED) { invoice, me, creditor ->
            invoice.declineReason = reason
            notify(
                to = creditor, from = me,
                subject = "${me.name} declined your ${EmailFormat.money(invoice.amount)} invoice",
                preheader = reason ?: "They don’t agree with it. Talk it over, then send a new one if needed.",
                eyebrow = "Invoice to ${me.name}",
                badge = "DECLINED",
                badgeMuted = true,
                headline = "${me.name} declined your invoice",
                lead = "They don’t agree with it, so it is closed. Talk it over, and send a new one if you settle on an amount.",
                amount = invoice.amount,
                amountStruck = true,
                notes = listOfNotNull(whatFor(invoice), reason?.let { PeerEmailNote("Their reason", it) })
            )
        }
    }

    /** The debtor says the money is on its way. The invoice stays open until the creditor confirms. */
    fun reportPaid(email: String, invoiceId: UUID): PeerInvoiceResponse =
        change(email, invoiceId, PeerInvoiceRole.DEBTOR, PeerInvoiceStatus.OPEN, PeerInvoiceStatus.OPEN) { invoice, me, creditor ->
            check(invoice.debtorReportedPaidAt == null) { "You already told ${creditor.name} you paid" }
            invoice.debtorReportedPaidAt = Instant.now()
            notify(
                to = creditor, from = me,
                subject = "${me.name} says they paid ${EmailFormat.money(invoice.amount)}",
                preheader = "Check that it arrived, then mark the invoice paid.",
                eyebrow = "Invoice to ${me.name}",
                headline = "${me.name} says they paid",
                lead = "Check that the money arrived, then mark the invoice paid in your cabinet.",
                amount = invoice.amount,
                notes = listOf(whatFor(invoice))
            )
        }

    /**
     * Moves an invoice [from] → [to] on behalf of the side that may: [role].
     * [effect] gets the invoice, the acting subscriber and the other one.
     */
    private fun change(
        email: String,
        invoiceId: UUID,
        role: PeerInvoiceRole,
        from: PeerInvoiceStatus,
        to: PeerInvoiceStatus,
        effect: (PeerInvoice, Subscriber, Subscriber) -> Unit
    ): PeerInvoiceResponse {
        val me = me(email)
        val invoice = invoiceRepository.findById(invoiceId).orElse(null)
            ?.takeIf { it.creditor?.id == me.id || it.debtor?.id == me.id }
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Invoice not found")
        check(invoice.roleOf(me) == role) {
            if (role == PeerInvoiceRole.CREDITOR) "Only the person who sent this invoice can do that"
            else "Only the person this invoice was sent to can do that"
        }
        check(invoice.status == from) { "This invoice is ${invoice.status.name.lowercase()}, so that is not possible" }

        val other = requireNotNull(if (role == PeerInvoiceRole.CREDITOR) invoice.debtor else invoice.creditor)
        effect(invoice, me, other)
        if (to != from) {
            invoice.status = to
            invoice.statusChangedAt = Instant.now()
        }
        return invoiceRepository.save(invoice).toResponse(me)
    }

    private fun accept(me: Subscriber, connection: PeerConnection): PeerConnection {
        if (connection.status == PeerConnectionStatus.ACCEPTED) return connection
        connection.addressee = me
        connection.status = PeerConnectionStatus.ACCEPTED
        connection.respondedAt = Instant.now()
        val saved = connectionRepository.save(connection)
        val requester = requireNotNull(connection.requester)
        notify(
            to = requester, from = me,
            subject = "${me.name} accepted your request",
            preheader = "You two can now send each other invoices on FamSub.",
            eyebrow = "Friend request",
            badge = "CONNECTED",
            headline = "You and ${me.name} are connected",
            lead = "Either of you can now send the other an invoice from the Friends tab of your cabinet."
        )
        return saved
    }

    private fun me(email: String): Subscriber =
        subscriberRepository.findByEmailIgnoreCase(email.trim().lowercase())
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Subscriber not found")

    private fun connectionsOf(me: Subscriber): List<PeerConnection> =
        connectionRepository.findInvolving(requireNotNull(me.id), me.email.orEmpty().trim().lowercase())

    private fun visibleConnection(me: Subscriber, connectionId: UUID): PeerConnection =
        connectionsOf(me).firstOrNull { it.id == connectionId && it.visibleTo(me) }
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Connection not found")

    private fun PeerConnection.isOutgoingFor(me: Subscriber) = requester?.id == me.id

    /** A request the addressee declined is gone for them and still pending for the requester. */
    private fun PeerConnection.visibleTo(me: Subscriber) = isOutgoingFor(me) || status != PeerConnectionStatus.DECLINED

    private fun PeerConnection.otherThan(me: Subscriber): Subscriber? = if (isOutgoingFor(me)) addressee else requester

    private fun PeerConnection.toResponse(me: Subscriber): PeerConnectionResponse {
        val outgoing = isOutgoingFor(me)
        val accepted = status == PeerConnectionStatus.ACCEPTED
        // Until it is accepted, the requester learns nothing about who has that email.
        val peer = otherThan(me).takeIf { accepted || !outgoing }
        return PeerConnectionResponse(
            id = requireNotNull(id),
            direction = if (outgoing) PeerConnectionDirection.OUTGOING else PeerConnectionDirection.INCOMING,
            status = if (accepted) PeerConnectionStatus.ACCEPTED else PeerConnectionStatus.PENDING,
            peerSubscriberId = peer?.id,
            peerName = peer?.name,
            peerEmail = peer?.email ?: requireNotNull(addresseeEmail),
            createdAt = requireNotNull(createdAt)
        )
    }

    private fun PeerInvoice.roleOf(me: Subscriber) =
        if (creditor?.id == me.id) PeerInvoiceRole.CREDITOR else PeerInvoiceRole.DEBTOR

    private fun PeerInvoice.toResponse(me: Subscriber): PeerInvoiceResponse {
        val role = roleOf(me)
        val peer = requireNotNull(if (role == PeerInvoiceRole.CREDITOR) debtor else creditor)
        return PeerInvoiceResponse(
            id = requireNotNull(id),
            role = role,
            peerSubscriberId = requireNotNull(peer.id),
            peerName = peer.name.orEmpty(),
            amount = requireNotNull(amount),
            description = description.orEmpty(),
            paymentDetails = paymentDetails,
            status = status,
            createdAt = requireNotNull(createdAt),
            statusChangedAt = requireNotNull(statusChangedAt),
            debtorReportedPaidAt = debtorReportedPaidAt,
            declineReason = declineReason
        )
    }

    private fun whatFor(invoice: PeerInvoice) = PeerEmailNote("What for", invoice.description.orEmpty())

    private fun notify(
        to: Subscriber,
        from: Subscriber,
        subject: String,
        preheader: String,
        eyebrow: String,
        headline: String,
        lead: String,
        badge: String? = null,
        badgeMuted: Boolean = false,
        amount: BigDecimal? = null,
        amountStruck: Boolean = false,
        notes: List<PeerEmailNote> = emptyList()
    ) {
        val toEmail = to.email?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val replyTo = from.email?.trim()?.takeIf { it.isNotEmpty() } ?: return
        events.publishEvent(
            PeerEmailEvent(
                PeerEmail(
                    toEmail = toEmail,
                    toName = to.name.orEmpty(),
                    replyToEmail = replyTo,
                    replyToName = from.name.orEmpty(),
                    subject = subject,
                    preheader = preheader,
                    eyebrow = eyebrow,
                    headline = headline,
                    lead = lead,
                    badge = badge,
                    badgeMuted = badgeMuted,
                    amount = amount,
                    amountStruck = amountStruck,
                    notes = notes
                )
            )
        )
    }
}
