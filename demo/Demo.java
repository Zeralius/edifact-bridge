import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Sends the samples to a running bridge and shows what arrives at the warehouse and the carrier:
 *
 * <pre>
 *   docker compose up -d --build --wait
 *   java demo/Demo.java            the tour
 *   java demo/Demo.java --outage   the same, and the warehouse goes down in the middle
 * </pre>
 *
 * <p>Every run uses its own reference numbers, so it can be repeated. The exit code is 1 if an
 * answer isn't the expected one; CI relies on that. Only the JDK is needed.
 */
public class Demo {

  private static final String BRIDGE = "http://localhost:8095";
  private static final String WAREHOUSE = "http://localhost:8096";
  private static final Path SAMPLES = Path.of("samples");
  private static final Duration LONG_ENOUGH = Duration.ofSeconds(90);

  private final HttpClient http =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

  /** Six digits that are new in every run. They go into every number the partner makes up. */
  private final String run = "%06d".formatted(System.currentTimeMillis() / 1000 % 1_000_000);

  private final String delivery = "DES-" + run;

  public static void main(String[] args) throws Exception {
    try {
      new Demo().tour(List.of(args).contains("--outage"));
    } catch (ConnectException e) {
      fail("Nothing answers on ports 8095 and 8096. Start it: docker compose up -d --build --wait");
    }
  }

  private void tour(boolean outage) throws Exception {
    title("1. A supplier announces a delivery (DESADV)");
    String advice = advice(run, delivery);
    show(advice.lines().skip(2).limit(3).toList(), "...");
    HttpResponse<String> accepted = send(advice, 202);
    say("The bridge answers with a CONTRL. Action code 7 is \"accepted\":");
    show(segments(text(accepted.body(), "contrl")).filter(s -> s.startsWith("UCI")).toList());
    awaitDelivery(accepted, "DELIVERED", 1);
    say("Goods receipt scans the label on the first pallet:");
    String pallet = get(WAREHOUSE + "/api/v1/handling-units/395200000000000012");
    expect(pallet.contains(delivery), "the pallet belongs to " + delivery, pallet);
    show(
        matches(pallet, "\"description\":\"([^\"]*)\",\"quantity\":([0-9.]+),\"unit\":\"([A-Z]+)\"")
            .map(line -> "%5s %s  %s".formatted(line.group(2), line.group(3), line.group(1)))
            .toList());

    title("2. The same file comes again");
    HttpResponse<String> again = send(advice, 202);
    expect(again.body().equals(accepted.body()), "the answer is the same", again.body());
    String deliveries = get(WAREHOUSE + "/api/v1/expected-deliveries");
    expect(
        matches(deliveries, "\"number\":\"" + delivery + "\"").count() == 1,
        "one delivery " + delivery,
        deliveries);
    say("The supplier gets the same answer (Idempotent-Replayed: %s). The warehouse has one delivery."
        .formatted(again.headers().firstValue("Idempotent-Replayed").orElse("missing")));

    title("3. The supplier sends the invoice (INVOIC)");
    HttpResponse<String> invoice = send(invoice(run, delivery), 202);
    awaitDelivery(invoice, "DELIVERED", 1);
    showInvoice(run);

    title("4. An invoice that doesn't add up");
    String wrong = sample("invoic/broken-amounts.edi");
    HttpResponse<String> refused = send(wrong, 422);
    say("The answer is 422 and lists nine problems. The first five:");
    long problems = matches(refused.body(), "\"code\":").count();
    expect(problems == 9, "nine problems", refused.body());
    show(
        matches(refused.body(), "\"code\":\"([^\"]*)\",\"detail\":\"([^\"]*)\"")
            .map(problem -> "%-27s %s".formatted(problem.group(1), problem.group(2)))
            .limit(5)
            .toList());

    if (outage) {
      outage();
    }

    title((outage ? "6" : "5") + ". A shipment is ready: the carrier gets an IFTMIN");
    String number = "SHP-" + run;
    String shipment = sample("wms/shipment-ready.json").replace("SHP-2026-0042", number);
    post(WAREHOUSE + "/api/v1/shipments", "application/json", shipment, 202);
    String mailbox = BRIDGE + "/api/v1/carriers/9520000000042/messages";
    Pattern entry =
        Pattern.compile("\"controlReference\":\"(\\w+)\",\"shipmentNumber\":\"" + number + "\"");
    String waiting = await(mailbox, body -> entry.matcher(body).find());
    Matcher found = entry.matcher(waiting);
    found.find();
    String message = mailbox + "/" + found.group(1);
    show(segments(get(message)).filter(s -> s.matches("(BGM|DTM|CNT|NAD|GID|GIN).*")).toList());
    HttpResponse<String> confirmation = call("PUT", message + "/confirmation", "text/plain", "");
    expect(confirmation.statusCode() == 204, "the carrier can confirm it", confirmation.body());
    String rest = get(mailbox);
    expect(!rest.contains(found.group(1)), "a mailbox without " + found.group(1), rest);
    say("The carrier confirms %s, and it leaves the mailbox.".formatted(found.group(1)));

    title((outage ? "7" : "6") + ". What the operator sees");
    show(
        get(BRIDGE + "/actuator/prometheus")
            .lines()
            .filter(line -> line.startsWith("edibridge_"))
            .toList());
    System.out.println("\nEverything as expected.");
  }

  private void outage() throws Exception {
    title("5. The warehouse goes down");
    String later = "DES-" + run + "-2";
    compose("stop", "wms-stub");
    HttpResponse<String> advice = send(advice(run + "2", later), 202);
    HttpResponse<String> invoice = send(invoice(run + "2", later), 202);
    say("The supplier sends a delivery and its invoice, and gets 202 for both.");
    awaitDelivery(advice, "PENDING", 1);
    awaitDelivery(invoice, "PENDING", 0);
    say("Both wait in the outbox. The warehouse comes back:");
    compose("start", "wms-stub");
    awaitDelivery(advice, "DELIVERED", 1);
    awaitDelivery(invoice, "DELIVERED", 1);
    showInvoice(run + "2");
  }

  // The samples, with this run's own numbers

  private String advice(String reference, String number) throws IOException {
    return sample("desadv/two-pallets.edi")
        .replace("DSP0000123", "DSP" + reference)
        .replace("DES-2026-0815", number);
  }

  private String invoice(String reference, String about) throws IOException {
    return sample("invoic/two-rates.edi")
        .replace("INV0000456", "INV" + reference)
        .replace("INV-2026-0456", "INV-" + reference)
        .replace("DES-2026-0815", about);
  }

  private static String sample(String name) throws IOException {
    return Files.readString(SAMPLES.resolve(name));
  }

  // Talking to the services

  private HttpResponse<String> send(String edifact, int expected) throws Exception {
    return post(BRIDGE + "/api/v1/interchanges", "application/EDIFACT", edifact, expected);
  }

  private HttpResponse<String> post(String url, String type, String body, int expected)
      throws Exception {
    HttpResponse<String> response = call("POST", url, type, body);
    expect(response.statusCode() == expected, "HTTP " + expected, response.body());
    return response;
  }

  private String get(String url) throws Exception {
    HttpResponse<String> response = call("GET", url, "text/plain", "");
    expect(response.statusCode() == 200, "HTTP 200 from " + url, response.body());
    return response.body();
  }

  private HttpResponse<String> call(String method, String url, String type, String body)
      throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(15))
            .header("Content-Type", type)
            .method(
                method,
                body.isEmpty()
                    ? BodyPublishers.noBody()
                    : BodyPublishers.ofString(body, StandardCharsets.UTF_8))
            .build();
    return http.send(request, BodyHandlers.ofString()); // decodes the charset the answer names
  }

  /** Waits until the delivery has this status, after at least this many attempts. */
  private void awaitDelivery(HttpResponse<String> answer, String status, int attempts)
      throws Exception {
    Pattern delivery =
        Pattern.compile("\"status\":\"%s\",\"attempts\":[%d-9]".formatted(status, attempts));
    String location = answer.headers().firstValue("Location").orElseThrow();
    await(BRIDGE + location, view -> delivery.matcher(view).find());
  }

  private String await(String url, Predicate<String> condition) throws Exception {
    long end = System.nanoTime() + LONG_ENOUGH.toNanos();
    String body = get(url);
    while (!condition.test(body)) {
      expect(System.nanoTime() < end, "an answer in time from " + url, body);
      Thread.sleep(100);
      body = get(url);
    }
    return body;
  }

  private static void compose(String... arguments) throws Exception {
    List<String> command =
        Stream.concat(Stream.of("docker", "compose"), Stream.of(arguments)).toList();
    Process process =
        new ProcessBuilder(command)
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .start();
    expect(process.waitFor() == 0, "success", String.join(" ", command));
  }

  // Reading the answers. The JDK has no JSON parser, and a few patterns are enough here

  private static Stream<MatchResult> matches(String text, String pattern) {
    return Pattern.compile(pattern).matcher(text).results();
  }

  private static String text(String json, String field) {
    return matches(json, "\"" + field + "\":\"([^\"]*)\"").findFirst().orElseThrow().group(1);
  }

  /** The segments of an interchange. "?'" is an apostrophe in a text, not the end of a segment. */
  private static Stream<String> segments(String edifact) {
    return Stream.of(edifact.split("(?<=(?<!\\?)')"));
  }

  private void showInvoice(String reference) throws Exception {
    String invoices = get(WAREHOUSE + "/api/v1/invoices");
    String mine =
        matches(invoices, "\\{\"number\":\"INV-" + reference + "\"[^}]*}")
            .map(MatchResult::group)
            .findFirst()
            .orElse("");
    expect(mine.contains("1694.72"), "the warehouse has invoice INV-" + reference, invoices);
    say("The warehouse knows the delivery and takes the invoice:");
    show(List.of(mine.replaceAll("[{}\"]", "").replace(",", ", ").replace(":", ": ")));
  }

  // Output

  private static final boolean COLOUR = System.getenv("NO_COLOR") == null;

  private static void title(String text) {
    System.out.println("\n" + colour("1;36", text));
  }

  private static void say(String text) {
    System.out.println(text);
  }

  private static void show(List<String> lines, String... more) {
    Stream.concat(lines.stream(), Stream.of(more))
        .forEach(line -> System.out.println("  " + colour("33", line)));
  }

  private static String colour(String code, String text) {
    return COLOUR ? "\033[" + code + "m" + text + "\033[0m" : text;
  }

  private static void expect(boolean asExpected, String what, String got) {
    if (!asExpected) {
      fail("Expected " + what + ", but got: " + got);
    }
  }

  private static void fail(String reason) {
    System.out.println("\n" + colour("1;31", reason));
    System.exit(1);
  }
}
