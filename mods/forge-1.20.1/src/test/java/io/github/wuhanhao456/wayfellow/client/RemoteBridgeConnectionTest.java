package io.github.wuhanhao456.wayfellow.client;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Connects the bridge client to a stub WebSocket server on this machine's LAN
 * address, the way a game PC reaches a control program on another machine.
 */
final class RemoteBridgeConnectionTest {
    @Test
    void connectsToANonLoopbackEndpointAndAnswersPings() throws Exception {
        Optional<InetAddress> lan = lanAddress();
        assumeTrue(lan.isPresent(), "no non-loopback IPv4 address on this machine");
        String host = lan.get().getHostAddress();

        try (ServerSocket server = new ServerSocket()) {
            server.bind(new InetSocketAddress(lan.get(), 0));
            CompletableFuture<String> serverSaw = CompletableFuture.supplyAsync(() -> serveOnce(server));

            CompletableFuture<String> clientGot = new CompletableFuture<>();
            URI uri = URI.create("ws://" + host + ":" + server.getLocalPort() + "/bridge");
            BridgeChannel channel = LoopbackWebSocketClient.connect(uri, Duration.ofSeconds(5), new LoopbackWebSocketClient.Listener() {
                @Override
                public void onOpen(BridgeChannel opened) {
                    opened.sendText("hello");
                }

                @Override
                public void onText(BridgeChannel source, String message) {
                    clientGot.complete(message);
                }

                @Override
                public void onClose(BridgeChannel source, int statusCode, String reason) {
                }

                @Override
                public void onError(BridgeChannel source, Throwable error) {
                    clientGot.completeExceptionally(error);
                }
            }).get(5, TimeUnit.SECONDS);

            assertEquals("welcome", clientGot.get(5, TimeUnit.SECONDS));
            String seen = serverSaw.get(5, TimeUnit.SECONDS);
            assertTrue(seen.startsWith("GET /bridge HTTP/1.1\r\nHost: " + host + ":"), seen);
            assertTrue(seen.endsWith("|text:hello|pong:keep"), seen);
            channel.sendClose(1000, "done");
        }
    }

    private static Optional<InetAddress> lanAddress() throws SocketException {
        for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!network.isUp() || network.isLoopback()) continue;
            for (InetAddress address : Collections.list(network.getInetAddresses())) {
                if (address instanceof Inet4Address && !address.isLoopbackAddress() && !address.isLinkLocalAddress()) {
                    return Optional.of(address);
                }
            }
        }
        return Optional.empty();
    }

    /** Accepts one client, completes the handshake, pings it and records what it sent. */
    private static String serveOnce(ServerSocket server) {
        try (Socket socket = server.accept()) {
            socket.setSoTimeout(5_000);
            InputStream input = socket.getInputStream();
            OutputStream output = socket.getOutputStream();
            String request = readHeaders(input);
            String key = request.lines()
                .filter(line -> line.toLowerCase().startsWith("sec-websocket-key:"))
                .map(line -> line.substring(line.indexOf(':') + 1).trim())
                .findFirst()
                .orElseThrow();
            output.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + LoopbackWebSocketClient.expectedAccept(key) + "\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
            String text = readClientFrame(input);
            output.write(serverFrame(9, "keep"));
            output.flush();
            String pong = readClientFrame(input);
            output.write(serverFrame(1, "welcome"));
            output.flush();
            return request.split("\r\n\r\n")[0] + "|" + text + "|" + pong;
        } catch (IOException error) {
            throw new RuntimeException(error);
        }
    }

    private static String readHeaders(InputStream input) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        while (!bytes.toString(StandardCharsets.US_ASCII).endsWith("\r\n\r\n")) {
            int value = input.read();
            if (value < 0) throw new IOException("closed");
            bytes.write(value);
        }
        return bytes.toString(StandardCharsets.US_ASCII);
    }

    private static String readClientFrame(InputStream input) throws IOException {
        int opcode = input.read() & 0x0f;
        int length = input.read() & 0x7f;
        byte[] mask = input.readNBytes(4);
        byte[] payload = input.readNBytes(length);
        for (int index = 0; index < payload.length; index++) payload[index] ^= mask[index % 4];
        String kind = opcode == 1 ? "text" : opcode == 10 ? "pong" : "op" + opcode;
        return kind + ":" + new String(payload, StandardCharsets.UTF_8);
    }

    private static byte[] serverFrame(int opcode, String text) {
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        byte[] frame = new byte[2 + payload.length];
        frame[0] = (byte) (0x80 | opcode);
        frame[1] = (byte) payload.length;
        System.arraycopy(payload, 0, frame, 2, payload.length);
        return frame;
    }
}
