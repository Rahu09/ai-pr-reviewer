package io.github.rahu09.prreviewer.github;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import tools.jackson.databind.json.JsonMapper;

/**
 * A small GitHub on localhost, for tests that need it to REMEMBER something: a posted review is listed afterwards, so the
 * marker check is tested for real. The JDK's own HTTP server, so no extra dependency (WireMock would be one).
 */
public class FakeGitHub implements AutoCloseable {

	private static final String DIFF = """
			diff --git a/A.java b/A.java
			--- a/A.java
			+++ b/A.java
			@@ -1,2 +1,3 @@
			 class A {
			+  int x = 1;
			 }
			""";

	private record Posted(int pr, long id, String body) {
	}

	private final JsonMapper json = JsonMapper.builder().build();
	private final Map<Integer, String> heads = new ConcurrentHashMap<>();
	private final List<Posted> posted = new CopyOnWriteArrayList<>();
	private final Deque<Integer> postFailures = new ConcurrentLinkedDeque<>();
	private volatile boolean loseNextPostResponse;
	private final HttpServer server;

	public FakeGitHub() {
		try {
			server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
		server.createContext("/", this::handle);
		server.start();
	}

	public String url() {
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	/** Opens the PR, or pushes a new commit to it. */
	public void push(int pr, String headSha) {
		heads.put(pr, headSha);
	}

	/** The next attempt to post a review gets this status and nothing is stored. */
	public void failNextPostWith(int status) {
		postFailures.add(status);
	}

	/** The next review IS stored, but the caller gets a 502: the classic lost response. */
	public void loseNextPostResponse() {
		loseNextPostResponse = true;
	}

	/** Bodies of the reviews stored on a PR. */
	public List<String> reviewsOn(int pr) {
		return posted.stream().filter(p -> p.pr() == pr).map(Posted::body).toList();
	}

	public void reset() {
		heads.clear();
		posted.clear();
		postFailures.clear();
		loseNextPostResponse = false;
	}

	private void handle(HttpExchange exchange) throws IOException {
		try (exchange) {
			byte[] request = exchange.getRequestBody().readAllBytes();
			String[] path = exchange.getRequestURI().getPath().split("/"); // "", repos, owner, name, kind, ...
			switch (path[4]) {
				case "compare" -> answer(exchange, 200, DIFF);
				case "pulls" -> pulls(exchange, path, request);
				default -> answer(exchange, 404, "{}"); // no guideline files, no file contents
			}
		}
	}

	private void pulls(HttpExchange exchange, String[] path, byte[] request) throws IOException {
		int pr = Integer.parseInt(path[5]);
		if (path.length == 6) {
			answer(exchange, 200, json.writeValueAsString(Map.of("number", pr, "state", "open", "draft", false,
					"head", Map.of("sha", heads.get(pr)), "base", Map.of("sha", "base-sha"))));
		}
		else if (exchange.getRequestMethod().equals("GET")) {
			answer(exchange, 200, json.writeValueAsString(new ArrayList<>(posted.stream().filter(p -> p.pr() == pr)
					.map(p -> Map.of("id", p.id(), "body", p.body())).toList())));
		}
		else {
			post(exchange, pr, request);
		}
	}

	private void post(HttpExchange exchange, int pr, byte[] request) throws IOException {
		Integer failure = postFailures.poll();
		if (failure != null) {
			answer(exchange, failure, "{}");
			return;
		}
		var review = new Posted(pr, 1000 + posted.size(), json.readTree(request).get("body").asString());
		posted.add(review);
		if (loseNextPostResponse) {
			loseNextPostResponse = false;
			answer(exchange, 502, "{}");
			return;
		}
		answer(exchange, 200, json.writeValueAsString(Map.of("id", review.id(), "body", review.body())));
	}

	private static void answer(HttpExchange exchange, int status, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().add("Content-Type", body.startsWith("diff") ? "application/vnd.github.diff" : "application/json");
		exchange.sendResponseHeaders(status, bytes.length);
		exchange.getResponseBody().write(bytes);
	}

	@Override
	public void close() {
		server.stop(0);
	}
}
