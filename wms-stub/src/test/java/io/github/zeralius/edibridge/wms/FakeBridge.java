package io.github.zeralius.edibridge.wms;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A bridge that misbehaves on request. It answers 201 unless a test planned something else for a
 * shipment, and remembers every request. The real bridge has its own tests, against the same {@code
 * shipment-ready.json}.
 */
class FakeBridge implements AutoCloseable {

  /** Takes the shipment, then drops the connection: the sender can't know whether it arrived. */
  static final int LOSE_THE_ANSWER = -1;

  private final HttpServer server;
  private final List<String> requests = new CopyOnWriteArrayList<>();
  private final Map<String, Queue<Integer>> planned = new ConcurrentHashMap<>();

  FakeBridge() {
    try {
      server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    server.createContext("/api/v1/shipments", this::handle);
    server.start();
  }

  String url() {
    return "http://localhost:" + server.getAddress().getPort();
  }

  /** The next answers for the shipment with this number, before it is back to 201. */
  void plan(String number, Integer... answers) {
    planned.put(number, new ConcurrentLinkedQueue<>(Arrays.asList(answers)));
  }

  /** The body of every request about the shipment with this number, in order. */
  List<String> requestsFor(String number) {
    return requests.stream().filter(body -> isAbout(body, number)).toList();
  }

  private void handle(HttpExchange exchange) throws IOException {
    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    requests.add(body);
    int answer =
        planned.entrySet().stream()
            .filter(entry -> isAbout(body, entry.getKey()))
            .map(entry -> entry.getValue().poll())
            .filter(status -> status != null)
            .findFirst()
            .orElse(201);
    if (answer != LOSE_THE_ANSWER) {
      byte[] text = "{\"detail\": \"planned\"}".getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(answer, text.length);
      exchange.getResponseBody().write(text);
    }
    exchange.close();
  }

  private static boolean isAbout(String body, String number) {
    return body.contains("\"number\":\"" + number + "\"");
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
