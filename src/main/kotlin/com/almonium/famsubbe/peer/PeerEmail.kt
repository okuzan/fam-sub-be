package com.almonium.famsubbe.peer

import java.math.BigDecimal

/**
 * One notification between two subscribers: a connection request, a new peer
 * invoice, or a change to one. Replies go to the other person, not the family
 * inbox, because the matter is between the two of them.
 */
data class PeerEmail(
    val toEmail: String,
    val toName: String,
    val replyToEmail: String,
    val replyToName: String,
    val subject: String,
    val preheader: String,
    val eyebrow: String,
    val headline: String,
    val lead: String,
    val badge: String? = null,
    val badgeMuted: Boolean = false,
    val amount: BigDecimal? = null,
    val amountStruck: Boolean = false,
    val notes: List<PeerEmailNote> = emptyList()
)

data class PeerEmailNote(val label: String, val text: String)
