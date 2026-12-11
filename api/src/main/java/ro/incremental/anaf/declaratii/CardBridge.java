/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Carries a card shared by "p11-kit server" between a Unix socket and a TCP port, both ways, byte for byte. Docker
 * Desktop cannot pass a socket of the Mac into a container, but a container reaches the Mac's ports through
 * host.docker.internal; so the Mac runs
 *   easyforme.ro card-bridge tcp:127.0.0.1:7011 unix:/path/of/p11-kit.sock
 * and the container, with ANAF_CARD_BRIDGE=unix:/tmp/anaf-card.sock=tcp:host.docker.internal:7011 and
 * P11_KIT_SERVER_ADDRESS=unix:path=/tmp/anaf-card.sock, gets the socket p11-kit's client expects. Only 127.0.0.1 may
 * be listened on: the card must not be offered to the network.
 */
final class CardBridge {

    private CardBridge() {
    }

    /** "api card-bridge <listen> <target>", in the foreground. */
    static void main(String[] args) throws IOException {
        if (args.length != 2) {
            System.err.println("Folosire: card-bridge <asculta> <tinta>, de exemplu card-bridge tcp:127.0.0.1:7011 unix:/cale/p11-kit.sock");
            System.exit(2);
        }
        run(args[0], args[1]);
    }

    /** ANAF_CARD_BRIDGE=<listen>=<target> starts the bridge in the background before anything touches the card. */
    static void fromEnvironment() {
        String spec = System.getenv("ANAF_CARD_BRIDGE");
        if (spec == null || spec.isBlank()) return;
        int eq = spec.indexOf('=');
        if (eq < 0) throw new IllegalArgumentException("ANAF_CARD_BRIDGE: <asculta>=<tinta>, de exemplu unix:/tmp/anaf-card.sock=tcp:host.docker.internal:7011");
        String listen = spec.substring(0, eq).trim(), target = spec.substring(eq + 1).trim();
        Thread t = Thread.ofPlatform().daemon().name("card-bridge").unstarted(() -> {
            try {
                run(listen, target);
            } catch (IOException e) {
                System.err.println("card-bridge: " + e.getMessage());
            }
        });
        t.start();
    }

    static void run(String listen, String target) throws IOException {
        SocketAddress from = address(listen), to = address(target);
        if (from instanceof InetSocketAddress in && !in.getAddress().isLoopbackAddress()) {
            throw new IOException("card-bridge asculta doar pe 127.0.0.1: cardul nu se ofera in retea");
        }
        if (from instanceof UnixDomainSocketAddress u) Files.deleteIfExists(u.getPath());
        try (ServerSocketChannel server = from instanceof UnixDomainSocketAddress
                ? ServerSocketChannel.open(StandardProtocolFamily.UNIX) : ServerSocketChannel.open()) {
            server.bind(from);
            if (from instanceof UnixDomainSocketAddress u) u.getPath().toFile().setReadable(true, true);
            System.err.println("card-bridge: " + listen + " -> " + target);
            while (true) {
                SocketChannel client = server.accept();
                Thread.ofVirtual().start(() -> {
                    try (client; SocketChannel upstream = to instanceof UnixDomainSocketAddress
                            ? SocketChannel.open(StandardProtocolFamily.UNIX) : SocketChannel.open()) {
                        upstream.connect(to);
                        Thread back = Thread.ofVirtual().start(() -> pump(Channels.newInputStream(upstream), Channels.newOutputStream(client)));
                        pump(Channels.newInputStream(client), Channels.newOutputStream(upstream));
                        back.join();
                    } catch (Exception e) {
                        System.err.println("card-bridge: " + e.getMessage());
                    }
                });
            }
        }
    }

    private static void pump(InputStream in, OutputStream out) {
        byte[] buf = new byte[16384];
        try {
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                out.flush();
            }
        } catch (IOException ignored) {
            // the other side closed
        } finally {
            try {
                out.close();
            } catch (IOException ignored) {
            }
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static SocketAddress address(String spec) {
        if (spec.startsWith("unix:")) return UnixDomainSocketAddress.of(Path.of(spec.substring(5).replaceFirst("^path=", "")));
        if (spec.startsWith("tcp:")) {
            String hp = spec.substring(4);
            int c = hp.lastIndexOf(':');
            if (c < 0) throw new IllegalArgumentException("tcp:<gazda>:<port>, de exemplu tcp:127.0.0.1:7011");
            String host = hp.substring(0, c);
            int port = Integer.parseInt(hp.substring(c + 1));
            return new InetSocketAddress(host, port);
        }
        throw new IllegalArgumentException("Adresa trebuie sa inceapa cu unix: sau tcp: (" + spec + ")");
    }
}
