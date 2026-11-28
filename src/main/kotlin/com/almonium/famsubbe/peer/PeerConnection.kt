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
import java.time.Instant
import java.util.*

/** DECLINED is shown to the requester as still pending, so a refusal says nothing either. */
enum class PeerConnectionStatus { PENDING, ACCEPTED, DECLINED }

/**
 * The handshake that lets two subscribers invoice each other. [requester]
 * asked for [addresseeEmail]; the row exists even when nobody has that email,
 * so asking never reveals who is a subscriber. [addressee] is set once known.
 */
@Entity
@Table(name = "peer_connection")
class PeerConnection {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    var id: UUID? = null

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "requester_id", nullable = false, updatable = false)
    var requester: Subscriber? = null

    /** Lowercase, as typed by the requester. */
    @Column(name = "addressee_email", nullable = false, updatable = false)
    var addresseeEmail: String? = null

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "addressee_id")
    var addressee: Subscriber? = null

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: PeerConnectionStatus = PeerConnectionStatus.PENDING

    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: Instant? = null

    @Column(name = "responded_at")
    var respondedAt: Instant? = null
}
