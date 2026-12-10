package vn.anpay.backend.outbox.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "app.mail.transport", havingValue = "resend")
class ResendEmailSender {
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final ObjectMapper mapper;
    private final String apiKey;
    private final String from;

    ResendEmailSender(
            ObjectMapper mapper,
            @Value("${app.mail.resend.api-key}") String apiKey,
            @Value("${app.mail.resend.from}") String from
    ) {
        if (apiKey.isBlank() || from.isBlank()) {
            throw new IllegalStateException("Resend requires RESEND_API_KEY and RESEND_FROM");
        }
        this.mapper = mapper;
        this.apiKey = apiKey.trim();
        this.from = from.trim();
    }

    void send(UUID eventId, String to, String subject, String text) throws IOException, InterruptedException {
        String body = mapper.writeValueAsString(Map.of(
                "from", from,
                "to", List.of(to),
                "subject", subject,
                "text", text
        ));
        HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.resend.com/emails"))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", "anpay-otp/" + eventId)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();

        HttpResponse<Void> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.discarding());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw exception;
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("Resend email request failed with HTTP " + response.statusCode());
        }
    }
}
