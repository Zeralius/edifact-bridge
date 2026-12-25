package io.github.zeralius.edibridge.service;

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
import java.util.concurrent.CountDownLatch;

/**
 * A warehouse system that misbehaves on request. It answers 201 unless a test planned something
 * else for a document, and remembers every request. The real stub has its own tests, against the
 * same files in {@code samples/wms}.
 */
class FakeWms implements AutoCloseable {

  /** Takes the document, then drops the connection: the sender can't know whether it arrived. */
  static final int LOSE_THE_ANSWER = -1;

  record Request(String path, String messageId, String contentType, String body) {}

  private final HttpServer server;
  private final List<Request> requests = new CopyOnWriteArrayList<>();
  private final Map<String, Queue<Integer>> planned = new ConcurrentHashMap<>();

  private volatile CountDownLatch hold = new CountDownLatch(0);

  FakeWms() {
    try {
      server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    server.createContext("/api/v1/expected-deliveries", this::handle);
    server.createContext("/api/v1/invoices", this::handle);
    server.start();
  }

  String url() {
    return "http://localhost:" + server.getAddress().getPort();
  }

  /** The next answers for the document with this number, before it is back to 201. */
  void plan(String documentNumber, Integer... answers) {
    planned.put(documentNumber, new ConcurrentLinkedQueue<>(Arrays.asList(answers)));
  }

  /** Answers nobody until the latch that comes back is counted down. */
  CountDownLatch holdAnswers() {
    hold = new CountDownLatch(1);
    return hold;
  }

  /** Every request, in the order they came. */
  List<Request> all() {
    return List.copyOf(requests);
  }

  /** Every request about the document with this number, in order. */
  List<Request> requestsFor(String documentNumber) {
    return requests.stream().filter(request -> isAbout(request.body(), documentNumber)).toList();
  }

  private void handle(HttpExchange exchange) throws IOException {
    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    requests.add(
        new Request(
            exchange.getRequestURI().getPath(),
            exchange.getRequestHeaders().getFirst("Idempotency-Key"),
            exchange.getRequestHeaders().getFirst("Content-Type"),
            body));
    try {
      hold.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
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

  private static boolean isAbout(String body, String documentNumber) {
    return body.contains("\"number\":\"" + documentNumber + "\"");
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
