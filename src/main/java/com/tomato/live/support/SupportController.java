package com.tomato.live.support;


import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Slf4j
@RestController
@RequestMapping("/api/support")
@RequiredArgsConstructor
public class SupportController {

    private final OrderDataTools orderDataTools;
    private final ObjectMapper objectMapper;

    @Value("${tomato.ai.gemini-api-key:}")
    private String geminiApiKey;

    public record AskRequest(UUID order_id, String question) {}

    @PostMapping("/ask")
    public Map<String, Object> ask(@RequestBody AskRequest req) {
        if (req.order_id() == null) {
            return Map.of(
                    "answer", "Please provide an order_id so I can look up live order data.",
                    "grounded", false,
                    "delay_reason", "UNKNOWN"
            );
        }

        Map<String, Object> facts = orderDataTools.getOrderFacts(req.order_id());
        if (Boolean.FALSE.equals(facts.get("found"))) {
            return Map.of(
                    "answer", "I could not find order " + req.order_id() + " in our system.",
                    "grounded", true,
                    "order_found", false,
                    "delay_reason", "NOT_FOUND"
            );
        }

        String status = String.valueOf(facts.get("status"));
        String delayReason = String.valueOf(facts.get("delay_reason"));
        String question = req.question() != null ? req.question() : "Where is my order?";

        String answer = generateWithGeminiOrFallback(question, facts, status, delayReason);

        return Map.of(
                "order_id", req.order_id().toString(),
                "status", status,
                "delay_reason", delayReason,
                "answer", answer,
                "grounded", true,
                "facts_used", facts
        );
    }

    private String generateWithGeminiOrFallback(
            String question, Map<String, Object> facts, String status, String delayReason) {
        if (geminiApiKey != null && !geminiApiKey.isBlank() && !geminiApiKey.startsWith("your-")) {
            try {
                String factsJson = objectMapper.writeValueAsString(facts);
                String prompt = "You are Tomato Live support. Answer the user's question ONLY using the JSON facts below. "
                        + "Never invent a status, rider, or ETA not present in the facts.\n"
                        + "Facts: " + factsJson + "\n"
                        + "Question: " + question;

                RestTemplate rt = new RestTemplate();
                String url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent?key=" + geminiApiKey;
                Map<String, Object> body = Map.of(
                        "contents", List.of(Map.of("parts", List.of(Map.of("text", prompt))))
                );
                HttpHeaders headers = new HttpHeaders();
                headers.setContentType(MediaType.APPLICATION_JSON);
                ResponseEntity<String> res = rt.postForEntity(url, new HttpEntity<>(body, headers), String.class);

                JsonNode root = objectMapper.readTree(res.getBody());
                String text = root.path("candidates").path(0).path("content").path("parts").path(0).path("text").asText("");
                if (!text.isBlank()) return text.trim();
            } catch (Exception e) {
                log.warn("Gemini API call failed, using deterministic grounded response: {}", e.getMessage());
            }
        }

        // Deterministic grounded fallback (zero hallucinations)
        String riderNote = facts.get("assigned_rider_id") != null
                ? "Rider " + facts.get("assigned_rider_id") + " is assigned."
                : "No rider is assigned yet.";
        return String.format("Order %s is currently in status %s (payment: %s). %s Delay classification: %s.",
                facts.get("order_id"), status, facts.get("payment_status"), riderNote, delayReason);
    }
}