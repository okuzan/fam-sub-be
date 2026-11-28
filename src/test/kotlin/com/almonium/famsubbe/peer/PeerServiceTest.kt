package com.almonium.famsubbe.peer

import com.almonium.famsubbe.subscriber.Subscriber
import com.almonium.famsubbe.subscriber.SubscriberRepository
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.web.server.ResponseStatusException
import java.math.BigDecimal
import java.util.Optional
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PeerServiceTest {
    private val connectionRepository = mock(PeerConnectionRepository::class.java)
    private val invoiceRepository = mock(PeerInvoiceRepository::class.java)
    private val subscriberRepository = mock(SubscriberRepository::class.java)
    private val published = mutableListOf<Any>()
    private val service = PeerService(connectionRepository, invoiceRepository, subscriberRepository) { published += it }

    private val connections = mutableListOf<PeerConnection>()
    private val invoices = mutableListOf<PeerInvoice>()

    private val olena = subscriber("Olena", "olena@example.com")
    private val taras = subscriber("Taras", "taras@example.com")
    private val ira = subscriber("Ira", "ira@example.com")

    init {
        `when`(connectionRepository.save(any(PeerConnection::class.java))).thenAnswer {
            it.getArgument<PeerConnection>(0).also { c ->
                if (c.id == null) {
                    c.id = UUID.randomUUID()
                    connections += c
                }
            }
        }
        `when`(connectionRepository.delete(any(PeerConnection::class.java))).thenAnswer {
            connections.remove(it.getArgument<PeerConnection>(0))
            null
        }
        `when`(invoiceRepository.save(any(PeerInvoice::class.java))).thenAnswer {
            it.getArgument<PeerInvoice>(0).also { i ->
                if (i.id == null) {
                    i.id = UUID.randomUUID()
                    invoices += i
                    `when`(invoiceRepository.findById(i.id!!)).thenReturn(Optional.of(i))
                }
            }
        }
        for (s in listOf(olena, taras, ira)) {
            `when`(subscriberRepository.findByEmailIgnoreCase(s.email!!)).thenReturn(s)
            `when`(connectionRepository.findInvolving(s.id!!, s.email!!)).thenAnswer {
                connections.filter { c ->
                    c.requester?.id == s.id || c.addressee?.id == s.id ||
                        (c.addressee == null && c.addresseeEmail == s.email)
                }
            }
            `when`(invoiceRepository.findInvolving(s.id!!)).thenAnswer {
                invoices.filter { i -> i.creditor?.id == s.id || i.debtor?.id == s.id }
            }
        }
    }

    @Test
    fun `a request looks the same whether or not the email is a subscriber`() {
        val known = service.requestConnection(olena.email!!, PeerConnectionRequest(" Taras@Example.com "))
        val unknown = service.requestConnection(olena.email!!, PeerConnectionRequest("nobody@example.com"))

        for (response in listOf(known, unknown)) {
            assertEquals(PeerConnectionStatus.PENDING, response.status)
            assertEquals(PeerConnectionDirection.OUTGOING, response.direction)
            assertNull(response.peerSubscriberId)
            assertNull(response.peerName)
        }
        assertEquals("taras@example.com", known.peerEmail)
        // Only the real subscriber is emailed, with replies going to the requester.
        assertEquals(listOf("taras@example.com"), emails().map { it.toEmail })
        assertEquals("olena@example.com", emails().single().replyToEmail)
    }

    @Test
    fun `asking twice keeps one request and sends one email`() {
        val first = service.requestConnection(olena.email!!, PeerConnectionRequest(taras.email))
        val second = service.requestConnection(olena.email!!, PeerConnectionRequest(taras.email))

        assertEquals(first.id, second.id)
        assertEquals(1, connections.size)
        assertEquals(1, emails().size)
    }

    @Test
    fun `nobody can connect with themselves`() {
        assertThrows<IllegalArgumentException> {
            service.requestConnection(olena.email!!, PeerConnectionRequest("OLENA@example.com"))
        }
    }

    @Test
    fun `accepting connects both sides and shows each the other`() {
        val request = service.requestConnection(olena.email!!, PeerConnectionRequest(taras.email))

        val accepted = service.acceptConnection(taras.email!!, request.id)

        assertEquals(PeerConnectionStatus.ACCEPTED, accepted.status)
        assertEquals("Olena", accepted.peerName)
        val olenaSide = service.getOverview(olena.email!!).connections.single()
        assertEquals(PeerConnectionStatus.ACCEPTED, olenaSide.status)
        assertEquals(taras.id, olenaSide.peerSubscriberId)
        assertEquals("Taras", olenaSide.peerName)
    }

    @Test
    fun `the requester cannot accept their own request`() {
        val request = service.requestConnection(olena.email!!, PeerConnectionRequest(taras.email))

        assertThrows<IllegalStateException> { service.acceptConnection(olena.email!!, request.id) }
    }

    @Test
    fun `a stranger cannot see or accept a request`() {
        val request = service.requestConnection(olena.email!!, PeerConnectionRequest(taras.email))

        assertThrows<ResponseStatusException> { service.acceptConnection(ira.email!!, request.id) }
        assertTrue(service.getOverview(ira.email!!).connections.isEmpty())
    }

    @Test
    fun `two requests that cross connect at once`() {
        service.requestConnection(olena.email!!, PeerConnectionRequest(taras.email))

        val response = service.requestConnection(taras.email!!, PeerConnectionRequest(olena.email))

        assertEquals(PeerConnectionStatus.ACCEPTED, response.status)
        assertEquals(1, connections.size)
    }

    @Test
    fun `a declined request still reads as pending to the requester and is gone for the other`() {
        val request = service.requestConnection(olena.email!!, PeerConnectionRequest(taras.email))

        service.removeConnection(taras.email!!, request.id)

        assertTrue(service.getOverview(taras.email!!).connections.isEmpty())
        assertEquals(PeerConnectionStatus.PENDING, service.getOverview(olena.email!!).connections.single().status)
        assertNull(service.getOverview(olena.email!!).connections.single().peerName)
        // Asking again changes nothing and sends nothing more.
        service.requestConnection(olena.email!!, PeerConnectionRequest(taras.email))
        assertEquals(1, emails().size)
    }

    @Test
    fun `an invoice needs an accepted connection`() {
        service.requestConnection(olena.email!!, PeerConnectionRequest(taras.email))

        assertThrows<IllegalArgumentException> {
            service.createInvoice(olena.email!!, invoiceRequest(taras, "250.00"))
        }
    }

    @Test
    fun `an invoice shows up on both sides and only in the open totals`() {
        connect(olena, taras)

        val created = service.createInvoice(olena.email!!, invoiceRequest(taras, "250.5"))

        assertEquals(PeerInvoiceRole.CREDITOR, created.role)
        assertEquals(BigDecimal("250.50"), created.amount)
        assertEquals(BigDecimal("250.50"), service.getOverview(olena.email!!).totalOwedToMe)
        val tarasSide = service.getOverview(taras.email!!)
        assertEquals(BigDecimal("250.50"), tarasSide.totalIOwe)
        assertEquals(PeerInvoiceRole.DEBTOR, tarasSide.invoices.single().role)
        assertEquals("Olena", tarasSide.invoices.single().peerName)
        // Balances are FamSub's own money and stay out of it.
        assertEquals(BigDecimal.ZERO, olena.balance)
        assertEquals(BigDecimal.ZERO, taras.balance)

        service.markPaid(olena.email!!, created.id)
        assertEquals(BigDecimal("0.00"), service.getOverview(taras.email!!).totalIOwe)
    }

    @Test
    fun `amounts must be positive with at most two decimals`() {
        connect(olena, taras)

        for (bad in listOf("0", "-5", "10.001")) {
            assertThrows<IllegalArgumentException> { service.createInvoice(olena.email!!, invoiceRequest(taras, bad)) }
        }
    }

    @Test
    fun `only the creditor marks an invoice paid`() {
        connect(olena, taras)
        val invoice = service.createInvoice(olena.email!!, invoiceRequest(taras, "100"))

        assertThrows<IllegalStateException> { service.markPaid(taras.email!!, invoice.id) }
        assertThrows<ResponseStatusException> { service.markPaid(ira.email!!, invoice.id) }

        assertEquals(PeerInvoiceStatus.PAID, service.markPaid(olena.email!!, invoice.id).status)
        assertEquals("taras@example.com", emails().last().toEmail)
        assertEquals("PAID", emails().last().badge)
    }

    @Test
    fun `the debtor saying they paid leaves it open until the creditor confirms`() {
        connect(olena, taras)
        val invoice = service.createInvoice(olena.email!!, invoiceRequest(taras, "100"))

        val reported = service.reportPaid(taras.email!!, invoice.id)

        assertEquals(PeerInvoiceStatus.OPEN, reported.status)
        assertNotNull(reported.debtorReportedPaidAt)
        assertEquals("olena@example.com", emails().last().toEmail)
        assertThrows<IllegalStateException> { service.reportPaid(taras.email!!, invoice.id) }
    }

    @Test
    fun `the debtor can decline with a reason and a closed invoice stays closed`() {
        connect(olena, taras)
        val invoice = service.createInvoice(olena.email!!, invoiceRequest(taras, "100"))

        val declined = service.decline(taras.email!!, invoice.id, PeerInvoiceDeclineRequest("I paid in cash"))

        assertEquals(PeerInvoiceStatus.DECLINED, declined.status)
        assertEquals("I paid in cash", declined.declineReason)
        assertThrows<IllegalStateException> { service.markPaid(olena.email!!, invoice.id) }
        assertThrows<IllegalStateException> { service.cancel(olena.email!!, invoice.id) }
    }

    @Test
    fun `a paid invoice can be reopened by the creditor`() {
        connect(olena, taras)
        val invoice = service.createInvoice(olena.email!!, invoiceRequest(taras, "100"))
        service.markPaid(olena.email!!, invoice.id)

        assertEquals(PeerInvoiceStatus.OPEN, service.reopen(olena.email!!, invoice.id).status)
    }

    @Test
    fun `disconnecting keeps the invoices and stops new ones`() {
        val connection = connect(olena, taras)
        service.createInvoice(olena.email!!, invoiceRequest(taras, "100"))

        service.removeConnection(taras.email!!, connection)

        assertEquals(1, service.getOverview(olena.email!!).invoices.size)
        assertThrows<IllegalArgumentException> { service.createInvoice(olena.email!!, invoiceRequest(taras, "50")) }
    }

    private fun connect(a: Subscriber, b: Subscriber): UUID {
        val request = service.requestConnection(a.email!!, PeerConnectionRequest(b.email))
        service.acceptConnection(b.email!!, request.id)
        return request.id
    }

    private fun invoiceRequest(debtor: Subscriber, amount: String) =
        PeerInvoiceCreateRequest(debtor.id, BigDecimal(amount), "Concert tickets", "Mono 4441 0000 0000 0000")

    private fun emails() = published.map { (it as PeerEmailEvent).email }

    private fun subscriber(name: String, email: String) = Subscriber().apply {
        id = UUID.randomUUID()
        this.name = name
        this.email = email
        balance = BigDecimal.ZERO
    }
}
