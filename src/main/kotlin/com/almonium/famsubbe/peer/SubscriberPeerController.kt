package com.almonium.famsubbe.peer

import com.almonium.famsubbe.account.AccountService
import com.almonium.famsubbe.util.AuthenticationUtil
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.*

/**
 * The Friends tab of the cabinet. Everything acts as the signed-in subscriber;
 * SecurityConfig already limits every path under /subscriber to that role.
 */
@RestController
@RequestMapping("/subscriber/peers")
class SubscriberPeerController(
    private val peerService: PeerService,
    private val accountService: AccountService
) {

    @GetMapping
    fun getOverview(authentication: Authentication): ResponseEntity<PeerOverviewResponse> =
        ResponseEntity.ok(peerService.getOverview(resolveEmail(authentication)))

    @PostMapping("/connections")
    fun requestConnection(
        @RequestBody request: PeerConnectionRequest,
        authentication: Authentication
    ): ResponseEntity<PeerConnectionResponse> =
        ResponseEntity.ok(peerService.requestConnection(resolveEmail(authentication), request))

    @PostMapping("/connections/{connectionId}/accept")
    fun acceptConnection(
        @PathVariable connectionId: UUID,
        authentication: Authentication
    ): ResponseEntity<PeerConnectionResponse> =
        ResponseEntity.ok(peerService.acceptConnection(resolveEmail(authentication), connectionId))

    /** Cancels, declines or disconnects, whichever applies to the caller. */
    @DeleteMapping("/connections/{connectionId}")
    fun removeConnection(@PathVariable connectionId: UUID, authentication: Authentication): ResponseEntity<Void> {
        peerService.removeConnection(resolveEmail(authentication), connectionId)
        return ResponseEntity.noContent().build()
    }

    @PostMapping("/invoices")
    fun createInvoice(
        @RequestBody request: PeerInvoiceCreateRequest,
        authentication: Authentication
    ): ResponseEntity<PeerInvoiceResponse> =
        ResponseEntity.ok(peerService.createInvoice(resolveEmail(authentication), request))

    @PostMapping("/invoices/{invoiceId}/mark-paid")
    fun markPaid(@PathVariable invoiceId: UUID, authentication: Authentication): ResponseEntity<PeerInvoiceResponse> =
        ResponseEntity.ok(peerService.markPaid(resolveEmail(authentication), invoiceId))

    @PostMapping("/invoices/{invoiceId}/reopen")
    fun reopen(@PathVariable invoiceId: UUID, authentication: Authentication): ResponseEntity<PeerInvoiceResponse> =
        ResponseEntity.ok(peerService.reopen(resolveEmail(authentication), invoiceId))

    @PostMapping("/invoices/{invoiceId}/cancel")
    fun cancel(@PathVariable invoiceId: UUID, authentication: Authentication): ResponseEntity<PeerInvoiceResponse> =
        ResponseEntity.ok(peerService.cancel(resolveEmail(authentication), invoiceId))

    @PostMapping("/invoices/{invoiceId}/decline")
    fun decline(
        @PathVariable invoiceId: UUID,
        @RequestBody(required = false) request: PeerInvoiceDeclineRequest?,
        authentication: Authentication
    ): ResponseEntity<PeerInvoiceResponse> =
        ResponseEntity.ok(
            peerService.decline(resolveEmail(authentication), invoiceId, request ?: PeerInvoiceDeclineRequest())
        )

    @PostMapping("/invoices/{invoiceId}/report-paid")
    fun reportPaid(@PathVariable invoiceId: UUID, authentication: Authentication): ResponseEntity<PeerInvoiceResponse> =
        ResponseEntity.ok(peerService.reportPaid(resolveEmail(authentication), invoiceId))

    private fun resolveEmail(authentication: Authentication): String =
        AuthenticationUtil.resolveAccount(authentication, accountService)?.email
            ?: throw IllegalStateException("Authenticated account not found")
}
