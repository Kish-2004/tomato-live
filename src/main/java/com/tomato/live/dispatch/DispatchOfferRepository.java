package com.tomato.live.dispatch;


import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DispatchOfferRepository extends JpaRepository<DispatchOffer, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM DispatchOffer o WHERE o.id = :id")
    Optional<DispatchOffer> findByIdForUpdate(@Param("id") UUID id);

    List<DispatchOffer> findByRiderIdAndStatusAndExpiresAtAfter(UUID riderId, OfferStatus status, Instant now);

    List<DispatchOffer> findByStatusAndExpiresAtBefore(OfferStatus status, Instant now);

    boolean existsByOrderIdAndStatusIn(UUID orderId, List<OfferStatus> statuses);

    List<DispatchOffer> findByOrderId(UUID orderId);
}