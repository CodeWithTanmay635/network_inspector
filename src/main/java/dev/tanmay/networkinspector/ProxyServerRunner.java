package dev.tanmay.networkinspector;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;

@Slf4j
@Component
public class ProxyServerRunner implements CommandLineRunner {

    private final HttpExchangeHandler exchangeHandler;
    private final int proxyPort;

    private volatile ServerSocket serverSocket;
    private volatile boolean running = true;

    public ProxyServerRunner(
            HttpExchangeHandler exchangeHandler,
            @Value("${proxy.port:8888}") int proxyPort) {
        this.exchangeHandler = exchangeHandler;
        this.proxyPort = proxyPort;
    }

    @Override
    public void run(String @NonNull ... args) {
        Thread.ofVirtual()
                .name("proxy-acceptor")
                .start(this::acceptLoop);
    }

    private void acceptLoop() {
        try {
            ServerSocket socket = new ServerSocket();
            // Prevents "Address already in use" on rapid restarts while old sockets sit in TIME_WAIT
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(proxyPort));
            this.serverSocket = socket;

            log.info("HTTP Chaos Proxy listening on port {}", proxyPort);

            while (running) {
                try {
                    Socket clientSocket = socket.accept();
                    Thread.ofVirtual()
                            .name("proxy-worker-", 0)
                            .start(() -> exchangeHandler.handle(clientSocket));
                } catch (SocketException e) {
                    if (!running) {
                        // Expected when @PreDestroy closes serverSocket to unblock accept()
                        log.info("Proxy acceptor socket closed cleanly.");
                    } else {
                        log.error("Socket error in proxy accept loop", e);
                    }
                }
            }
        } catch (IOException e) {
            if (running) {
                log.error("Failed to start proxy server on port {}", proxyPort, e);
            }
        }
    }

    @PreDestroy
    public void shutdown() {
        running = false;
        ServerSocket socket = this.serverSocket;
        if (socket != null && !socket.isClosed()) {
            try {
                log.info("Shutting down proxy server on port {}...", proxyPort);
                socket.close();
            } catch (IOException e) {
                log.warn("Error closing proxy ServerSocket", e);
            }
        }
    }
}
