package com.tomato.live;


import com.tomato.live.auth.Actor;
import com.tomato.live.auth.ActorRepository;
import com.tomato.live.auth.Role;
import com.tomato.live.dispatch.DispatchOffer;
import com.tomato.live.dispatch.DispatchOfferRepository;
import com.tomato.live.dispatch.OfferController;
import com.tomato.live.dispatch.OfferStatus;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.order.PaymentStatus;
import com.tomato.live.rider.Rider;
import com.tomato.live.rider.RiderRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest
class DispatchConcurrencyTest {

    @Autowired private ActorRepository actorRepository;
    @Autowired private RiderRepository riderRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private DispatchOfferRepository offerRepository;
    @Autowired private OfferController offerController;

    @Test
    void parallelAcceptNeverDoubleAssignsSameOrder() throws InterruptedException {
        String tag = UUID.randomUUID().toString().substring(0, 8);

        Actor customer = actorRepository.save(Actor.builder()
                .role(Role.CUSTOMER).name("Cust " + tag).email("c-" + tag + "@test.local").build());
        Actor restaurant = actorRepository.save(Actor.builder()
                .role(Role.RESTAURANT).name("Rest " + tag).email("r-" + tag + "@test.local").build());

        Order order = orderRepository.save(Order.builder()
                .customerId(customer.getId())
                .restaurantId(restaurant.getId())
                .status(OrderStatus.READY)
                .paymentStatus(PaymentStatus.PAID)
                .total(BigDecimal.valueOf(250.00))
                .pickupLat(12.9716).pickupLng(77.5946)
                .deliveryLat(12.9816).deliveryLng(77.6046)
                .readyAt(Instant.now())
                .build());

        int threadCount = 10;
        List<DispatchOffer> offers = new ArrayList<>();
        for (int i = 0; i < threadCount; i++) {
            Actor riderActor = actorRepository.save(Actor.builder()
                    .role(Role.RIDER).name("Rider " + i + "-" + tag).email("ri-" + i + "-" + tag + "@test.local").build());
            riderRepository.save(Rider.builder()
                    .actorId(riderActor.getId()).capacity(2).activeOrderCount(0).isOnline(true).build());
            offers.add(offerRepository.save(DispatchOffer.builder()
                    .orderId(order.getId())
                    .riderId(riderActor.getId())
                    .status(OfferStatus.PENDING)
                    .expiresAt(Instant.now().plusSeconds(30))
                    .build()));
        }

        ExecutorService pool = Executors.newFixedThreadPool(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(threadCount);
        AtomicInteger successes = new AtomicInteger(0);

        for (DispatchOffer offer : offers) {
            pool.submit(() -> {
                try {
                    startLatch.await();
                    offerController.acceptOffer(offer.getRiderId(), offer.getId());
                    successes.incrementAndGet();
                } catch (Exception ignored) {
                    // Expected for losing threads (409 Conflict)
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        doneLatch.await(15, TimeUnit.SECONDS);
        pool.shutdown();

        assertEquals(1, successes.get(), "Exactly ONE rider must win the order under parallel dispatch!");
    }
}