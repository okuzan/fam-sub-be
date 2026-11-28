package com.almonium.famsubbe.peer

import com.almonium.famsubbe.invoice.InvoiceEmailService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener

/** Something between two subscribers changed and the other one should hear about it. */
data class PeerEmailEvent(val email: PeerEmail)

/** Sends peer notifications after the change commits, so a failed send never rolls it back. */
@Component
class PeerEmailListener(private val invoiceEmailService: InvoiceEmailService) {
    private val log = LoggerFactory.getLogger(PeerEmailListener::class.java)

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onPeerEmail(event: PeerEmailEvent) {
        try {
            if (!invoiceEmailService.sendPeerEmail(event.email)) {
                log.warn("Peer email '{}' was not sent", event.email.eyebrow)
            }
        } catch (e: Exception) {
            log.error("Failed to send peer email '{}'", event.email.eyebrow, e)
        }
    }
}
