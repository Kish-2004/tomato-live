package com.tomato.live.eval;

import com.tomato.live.auth.Actor;
import com.tomato.live.auth.ActorRepository;
import com.tomato.live.auth.JwtService;
import com.tomato.live.auth.Role;
import com.tomato.live.common.ApiException;
import com.tomato.live.rider.Rider;
import com.tomato.live.rider.RiderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/eval")
@RequiredArgsConstructor
public class EvalController {

    private final ActorRepository actorRepository;
    private final RiderRepository riderRepository;
    private final JwtService jwtService;

    @Value("${tomato.eval.enabled:false}")
    private boolean evalEnabled;

    public record Near(double lat, double lng) {}

    public record CreateActorsRequest(
            int riders,
            int restaurants,
            int customers,
            Near near,
            Integer rider_capacity
    ) {}

    @PostMapping("/actors")
    @Transactional
    public Map<String, Object> createActors(@RequestBody CreateActorsRequest req) {
        if (!evalEnabled) {
            throw new ApiException(HttpStatus.NOT_FOUND, "EVAL_DISABLED", "Eval hooks are disabled");
        }

        double baseLat = req.near() != null ? req.near().lat() : 12.9716;
        double baseLng = req.near() != null ? req.near().lng() : 77.5946;
        int capacity = (req.rider_capacity() != null && req.rider_capacity() > 0) ? req.rider_capacity() : 2;
        String batch = UUID.randomUUID().toString().substring(0, 8);

        List<Map<String, Object>> ridersOut = new ArrayList<>();
        for (int i = 0; i < req.riders(); i++) {
            double lat = baseLat + (i * 0.0005);
            double lng = baseLng + (i * 0.0005);
            Actor actor = actorRepository.save(Actor.builder()
                    .role(Role.RIDER)
                    .name("Eval Rider " + batch + "-" + i)
                    .email("rider-" + batch + "-" + i + "@tomato.local")
                    .lat(lat)
                    .lng(lng)
                    .build());
            riderRepository.save(Rider.builder()
                    .actorId(actor.getId())
                    .capacity(capacity)
                    .activeOrderCount(0)
                    .isOnline(false)
                    .lastLat(lat)
                    .lastLng(lng)
                    .build());
            ridersOut.add(Map.of(
                    "id", actor.getId().toString(),
                    "token", jwtService.generateToken(actor.getId(), Role.RIDER),
                    "capacity", capacity
            ));
        }

        List<Map<String, Object>> restaurantsOut = new ArrayList<>();
        for (int i = 0; i < req.restaurants(); i++) {
            Actor actor = actorRepository.save(Actor.builder()
                    .role(Role.RESTAURANT)
                    .name("Eval Restaurant " + batch + "-" + i)
                    .email("rest-" + batch + "-" + i + "@tomato.local")
                    .lat(baseLat)
                    .lng(baseLng)
                    .build());
            restaurantsOut.add(Map.of(
                    "id", actor.getId().toString(),
                    "token", jwtService.generateToken(actor.getId(), Role.RESTAURANT)
            ));
        }

        List<Map<String, Object>> customersOut = new ArrayList<>();
        for (int i = 0; i < req.customers(); i++) {
            Actor actor = actorRepository.save(Actor.builder()
                    .role(Role.CUSTOMER)
                    .name("Eval Customer " + batch + "-" + i)
                    .email("cust-" + batch + "-" + i + "@tomato.local")
                    .lat(baseLat + 0.01)
                    .lng(baseLng + 0.01)
                    .build());
            customersOut.add(Map.of(
                    "id", actor.getId().toString(),
                    "token", jwtService.generateToken(actor.getId(), Role.CUSTOMER)
            ));
        }

        return Map.of(
                "riders", ridersOut,
                "restaurants", restaurantsOut,
                "customers", customersOut
        );
    }
}