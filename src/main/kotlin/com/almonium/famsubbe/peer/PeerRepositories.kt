package com.almonium.famsubbe.peer

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.stereotype.Repository
import java.util.*

@Repository
interface PeerConnectionRepository : JpaRepository<PeerConnection, UUID> {
    /**
     * Every connection [subscriberId] is part of, including requests made to
     * [email] before that email belonged to a subscriber.
     */
    @Query(
        "select c from PeerConnection c join fetch c.requester r left join fetch c.addressee a " +
            "where r.id = :subscriberId or a.id = :subscriberId or (a is null and c.addresseeEmail = :email) " +
            "order by c.createdAt desc"
    )
    fun findInvolving(subscriberId: UUID, email: String): List<PeerConnection>
}

@Repository
interface PeerInvoiceRepository : JpaRepository<PeerInvoice, UUID> {
    @Query(
        "select i from PeerInvoice i join fetch i.creditor c join fetch i.debtor d " +
            "where c.id = :subscriberId or d.id = :subscriberId order by i.createdAt desc"
    )
    fun findInvolving(subscriberId: UUID): List<PeerInvoice>
}
