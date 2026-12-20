package dev.tanmay.networkinspector;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Slf4j
@Component
@RequiredArgsConstructor
public class HttpExchangeHandler {

    private static final int MAX_LOGGED_BODY_BYTES = 65_536; // 64 KB cap
    private static final int SOCKET_TIMEOUT_MS = 10_000;

    private final FaultRuleEngine faultRuleEngine;
    private final TrafficLogRepository trafficLogRepository;

    public void handle(Socket clientSocket) {
        long startNanos = System.nanoTime();
        String method = "UNKNOWN";
        String host = "unknown";
        String path = "/";
        FaultType appliedFault = FaultType.NONE;
        long injectedDelayMs = 0L;

        try (clientSocket) {
            clientSocket.setSoTimeout(SOCKET_TIMEOUT_MS);
            InputStream clientIn = clientSocket.getInputStream();
            OutputStream clientOut = clientSocket.getOutputStream();

            // 1. Parse HTTP/1.1 Request Line (e.g., "GET http://httpbin.org/get HTTP/1.1")
            String requestLine = readLineCRLF(clientIn);
            if (requestLine == null || requestLine.isBlank()) {
                return;
            }

            String[] parts = requestLine.split(" ");
            if (parts.length < 3) {
                return;
            }
            method = parts[0];
            String rawTarget = parts[1];

            // HTTPS tunneling (CONNECT) is reserved for v2
            if ("CONNECT".equalsIgnoreCase(method)) {
                writeSyntheticResponse(clientOut, 501, "HTTPS CONNECT not supported in v1 MVP");
                return;
            }

            // 2. Parse Request Headers & Optional Body
            Map<String, String> requestHeaders = readHeaders(clientIn);
            int reqContentLength = parseContentLength(requestHeaders);
            byte[] requestBody = (reqContentLength > 0)
                    ? clientIn.readNBytes(reqContentLength)
                    : new byte[0];

            // 3. Resolve Target Host, Port, and Relative Path
            TargetEndpoint endpoint = resolveEndpoint(rawTarget, requestHeaders);
            host = endpoint.host();
            path = endpoint.path();

            // 4. Evaluate Chaos Rules
            FaultRule rule = faultRuleEngine.evaluate(host, path);
            appliedFault = rule.faultType();

            // 5. Execute Short-Circuit Faults (Never touch upstream)
            switch (appliedFault) {
                case SILENT_DROP -> {
                    // Close socket immediately with zero HTTP bytes -> curl exit 52
                    saveLog(method, host, path, null, appliedFault,
                            elapsedMs(startNanos), 0L, null, 0, null, null);
                    return;
                }
                case TCP_RESET -> {
                    // SO_LINGER = 0 forces kernel TCP RST packet instead of graceful FIN
                    clientSocket.setSoLinger(true, 0);
                    saveLog(method, host, path, null, appliedFault,
                            elapsedMs(startNanos), 0L, null, 0, null, null);
                    return;
                }
                case STATUS_OVERRIDE -> {
                    int status = rule.overrideStatus();
                    byte[] bodyBytes = ("{\"error\":\"Injected by NetworkInspector\",\"status\":" + status + "}")
                            .getBytes(StandardCharsets.UTF_8);
                    String response = "HTTP/1.1 " + status + " Injected Chaos\r\n"
                            + "Content-Type: application/json\r\n"
                            + "Content-Length: " + bodyBytes.length + "\r\n"
                            + "Connection: close\r\n\r\n";
                    clientOut.write(response.getBytes(StandardCharsets.ISO_8859_1));
                    clientOut.write(bodyBytes);
                    clientOut.flush();

                    saveLog(method, host, path, status, appliedFault,
                            elapsedMs(startNanos), 0L, (long) bodyBytes.length,
                            bodyBytes.length, "application/json", new String(bodyBytes, StandardCharsets.UTF_8));
                    return;
                }
                case DELAY -> {
                    injectedDelayMs = rule.delayMs();
                    Thread.sleep(injectedDelayMs); // Unmounts virtual thread cleanly
                }
                case NONE, CORRUPT_FRAMING -> {
                    // Proceed upstream
                }
            }

            // 6. Forward Request Upstream & Relay Response
            forwardToUpstream(
                    endpoint, method, requestHeaders, requestBody,
                    clientOut, appliedFault, startNanos, injectedDelayMs
            );

        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            log.warn("Proxy exchange error for {} {}{}: {}", method, host, path, ex.getMessage());
            saveLog(method, host, path, null, appliedFault,
                    elapsedMs(startNanos), injectedDelayMs, null, 0, null,
                    "PROXY_ERROR: " + ex.getMessage());
        }
    }

    private void forwardToUpstream(
            TargetEndpoint endpoint,
            String method,
            Map<String, String> requestHeaders,
            byte[] requestBody,
            OutputStream clientOut,
            FaultType appliedFault,
            long startNanos,
            long injectedDelayMs
    ) throws IOException {
        try (Socket upstream = new Socket(endpoint.host(), endpoint.port())) {
            upstream.setSoTimeout(SOCKET_TIMEOUT_MS);
            OutputStream upstreamOut = upstream.getOutputStream();
            InputStream upstreamIn = upstream.getInputStream();

            // Write rewritten relative request line
            String outboundRequestLine = method + " " + endpoint.path() + " HTTP/1.1\r\n";
            upstreamOut.write(outboundRequestLine.getBytes(StandardCharsets.ISO_8859_1));

            // Forward headers, forcing Connection: close so upstream closes cleanly after 1 response
            for (Map.Entry<String, String> entry : requestHeaders.entrySet()) {
                String key = entry.getKey();
                if (key.equalsIgnoreCase("Proxy-Connection") || key.equalsIgnoreCase("Connection")) {
                    continue;
                }
                String headerLine = key + ": " + entry.getValue() + "\r\n";
                upstreamOut.write(headerLine.getBytes(StandardCharsets.ISO_8859_1));
            }
            upstreamOut.write("Connection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));

            if (requestBody.length > 0) {
                upstreamOut.write(requestBody);
            }
            upstreamOut.flush();

            // Read Upstream Status Line (e.g., "HTTP/1.1 200 OK")
            String statusLine = readLineCRLF(upstreamIn);
            if (statusLine == null || statusLine.isBlank()) {
                throw new IOException("Upstream returned empty status line");
            }
            int statusCode = parseStatusCode(statusLine);

            // Read Upstream Headers & Full Body
            Map<String, String> responseHeaders = readHeaders(upstreamIn);
            byte[] responseBody = upstreamIn.readAllBytes();

            Long declaredContentLength = findHeaderIgnoreCase(responseHeaders, "Content-Length") != null
                    ? (long) parseContentLength(responseHeaders)
                    : null;
            String contentType = findHeaderIgnoreCase(responseHeaders, "Content-Type");

            // Apply CORRUPT_FRAMING if active: lie about Content-Length -> curl exit 18
            if (appliedFault == FaultType.CORRUPT_FRAMING) {
                removeHeaderIgnoreCase(responseHeaders, "Transfer-Encoding");
                putOrReplaceHeaderIgnoreCase(
                        responseHeaders,
                        "Content-Length",
                        String.valueOf(responseBody.length + 500)
                );
            }

            // Write Response Back to Client
            clientOut.write((statusLine + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
            for (Map.Entry<String, String> entry : responseHeaders.entrySet()) {
                if (entry.getKey().equalsIgnoreCase("Connection")) {
                    continue;
                }
                String line = entry.getKey() + ": " + entry.getValue() + "\r\n";
                clientOut.write(line.getBytes(StandardCharsets.ISO_8859_1));
            }
            clientOut.write("Connection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
            clientOut.write(responseBody);
            clientOut.flush();

            // Persist Telemetry
            String cappedBody = capBodyForLogging(responseBody);
            saveLog(
                    method, endpoint.host(), endpoint.path(), statusCode, appliedFault,
                    elapsedMs(startNanos), injectedDelayMs, declaredContentLength,
                    responseBody.length, contentType, cappedBody
            );
        }
    }

    // --- Wire Parsing & Helper Methods ---

    private String readLineCRLF(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(128);
        int prev = -1;
        int curr;
        while ((curr = in.read()) != -1) {
            if (prev == '\r' && curr == '\n') {
                byte[] bytes = buffer.toByteArray();
                // Strip trailing '\r'
                return new String(bytes, 0, bytes.length - 1, StandardCharsets.ISO_8859_1);
            }
            buffer.write(curr);
            prev = curr;
        }
        return buffer.size() == 0 ? null : buffer.toString(StandardCharsets.ISO_8859_1);
    }

    private Map<String, String> readHeaders(InputStream in) throws IOException {
        Map<String, String> headers = new LinkedHashMap<>();
        String line;
        while ((line = readLineCRLF(in)) != null && !line.isEmpty()) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                String name = line.substring(0, colon).trim();
                String value = line.substring(colon + 1).trim();
                headers.put(name, value);
            }
        }
        return headers;
    }

    private TargetEndpoint resolveEndpoint(String rawTarget, Map<String, String> headers) {
        if (rawTarget.startsWith("http://") || rawTarget.startsWith("https://")) {
            URI uri = URI.create(rawTarget);
            String host = uri.getHost();
            int port = (uri.getPort() != -1) ? uri.getPort() : 80;
            String path = (uri.getRawPath() == null || uri.getRawPath().isEmpty()) ? "/" : uri.getRawPath();
            if (uri.getRawQuery() != null) {
                path += "?" + uri.getRawQuery();
            }
            return new TargetEndpoint(host, port, path);
        }

        // Fallback if client sent a relative path with a Host header
        String hostHeader = findHeaderIgnoreCase(headers, "Host");
        if (hostHeader == null || hostHeader.isBlank()) {
            throw new IllegalArgumentException("Missing Host header for relative target: " + rawTarget);
        }
        int colon = hostHeader.indexOf(':');
        String host = (colon >= 0) ? hostHeader.substring(0, colon) : hostHeader;
        int port = (colon >= 0) ? Integer.parseInt(hostHeader.substring(colon + 1)) : 80;
        return new TargetEndpoint(host, port, rawTarget);
    }

    private int parseStatusCode(String statusLine) {
        String[] parts = statusLine.split(" ");
        return (parts.length >= 2) ? Integer.parseInt(parts[1]) : 502;
    }

    private int parseContentLength(Map<String, String> headers) {
        String val = findHeaderIgnoreCase(headers, "Content-Length");
        if (val == null) {
            return 0;
        }
        try {
            return Math.max(0, Integer.parseInt(val.trim()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private String findHeaderIgnoreCase(Map<String, String> headers, String targetName) {
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(targetName)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private void removeHeaderIgnoreCase(Map<String, String> headers, String targetName) {
        headers.keySet().removeIf(k -> k.equalsIgnoreCase(targetName));
    }

    private void putOrReplaceHeaderIgnoreCase(Map<String, String> headers, String name, String value) {
        removeHeaderIgnoreCase(headers, name);
        headers.put(name, value);
    }

    private String capBodyForLogging(byte[] body) {
        if (body == null || body.length == 0) {
            return "";
        }
        int len = Math.min(body.length, MAX_LOGGED_BODY_BYTES);
        String text = new String(body, 0, len, StandardCharsets.UTF_8);
        return (body.length > MAX_LOGGED_BODY_BYTES) ? text + "\n...[TRUNCATED]" : text;
    }

    private void writeSyntheticResponse(OutputStream out, int status, String message) throws IOException {
        byte[] body = message.getBytes(StandardCharsets.UTF_8);
        String header = "HTTP/1.1 " + status + " Error\r\n"
                + "Content-Type: text/plain\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    private long elapsedMs(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    private void saveLog(
            String method, String host, String path, Integer statusCode,
            FaultType faultApplied, long totalLatencyMs, long injectedDelayMs,
            Long declaredContentLength, int actualBodyBytes,
            String contentType, String responseBody
    ) {
        try {
            TrafficLog logEntry = TrafficLog.builder()
                    .capturedAt(String.valueOf(Instant.now()))
                    .method(method)
                    .host(host)
                    .path(path)
                    .statusCode(statusCode)
                    .faultApplied(faultApplied)
                    .totalLatencyMs(totalLatencyMs)
                    .injectedDelayMs(injectedDelayMs)
                    .declaredContentLength(declaredContentLength)
                    .actualBodyBytes(actualBodyBytes)
                    .contentType(contentType)
                    .responseBody(responseBody)
                    .build();
            trafficLogRepository.save(logEntry);
        } catch (Exception dbEx) {
            log.error("Failed to persist TrafficLog: {}", dbEx.getMessage());
        }
    }

    private record TargetEndpoint(String host, int port, String path) {}
}