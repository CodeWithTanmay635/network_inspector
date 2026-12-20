package dev.tanmay.networkinspector;

import jakarta.persistence.*;
import lombok.*;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

@Entity
@Table(
        indexes = {
                @Index(name = "idx_traffic_captured_at", columnList = "captured_at DESC")
        }
)
@Getter
@Setter
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class TrafficLog {
    private static final int MAX_BODY_BYTES = 65_536;
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String capturedAt;

    @Column(length = 16)
    private String method;

    private String host;

    @Column(columnDefinition = "TEXT")
    private String path;

    private Integer statusCode;

    @Enumerated(EnumType.STRING)
    private FaultType faultApplied;

    private long totalLatencyMs;

    private long injectedDelayMs;

    private Long declaredContentLength;

    private int actualBodyBytes;

    private String contentType;

    @Column(columnDefinition = "TEXT")
    private String responseBody;

    @PrePersist
    protected void onPrePersist() {
        if (this.capturedAt == null) {
            this.capturedAt = String.valueOf(Instant.now());
        }
        if (this.responseBody != null) {
            this.responseBody = truncateUtf8(this.responseBody);
        }
    }

    private static String truncateUtf8(String input) {
        byte[] bytes = input.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= TrafficLog.MAX_BODY_BYTES) {
            return input;
        }
        // Walk backwards if we cut inside a multibyte UTF-8 sequence
        int end = TrafficLog.MAX_BODY_BYTES;
        while (end > 0 && (bytes[end] & 0xC0) == 0x80) {
            end--;
        }
        return new String(bytes, 0, end, StandardCharsets.UTF_8);
    }
}
