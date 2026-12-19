package com.example.spotifyremote;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.util.Util;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Minimal Spotify Web API client (PKCE login, playback, queue, search). Needs Spotify Premium for control. */
public final class SpotifyApi {
	public record Track(String uri, String name, String artists, String imageUrl, long durationMs) {}

	public record Playback(boolean active, boolean playing, Track track, long progressMs, long fetchedAt) {
		public static final Playback NONE = new Playback(false, false, null, 0, 0);
	}

	private record Res(int code, String body) {}

	private static final String API = "https://api.spotify.com/v1";
	private static final int PORT = 8888;
	public static final String REDIRECT = "http://127.0.0.1:" + PORT + "/callback";
	private static final String SCOPES = "user-read-playback-state user-modify-playback-state user-read-currently-playing";

	public static final ExecutorService IO = Executors.newCachedThreadPool(r -> {
		Thread t = new Thread(r, "SpotifyRemote-IO");
		t.setDaemon(true);
		return t;
	});

	private static final Path CONFIG = FabricLoader.getInstance().getConfigDir().resolve("spotifyremote.json");
	private static final Path TOKEN = FabricLoader.getInstance().getConfigDir().resolve("spotifyremote-token.json");

	private static volatile String clientId = "";
	private static volatile String accessToken;
	private static volatile long expiresAt;
	private static volatile String refreshToken;
	private static volatile boolean loggingIn;
	public static volatile String status = "";

	private SpotifyApi() {}

	// ------------------------------------------------------------------ setup
	public static void init() {
		try {
			if (!Files.exists(CONFIG)) {
				Files.writeString(CONFIG, "{\n  \"clientId\": \"\"\n}\n");
			} else {
				JsonObject j = JsonParser.parseString(Files.readString(CONFIG)).getAsJsonObject();
				clientId = str(j, "clientId").trim();
			}
			if (Files.exists(TOKEN)) {
				JsonObject j = JsonParser.parseString(Files.readString(TOKEN)).getAsJsonObject();
				String rt = str(j, "refreshToken");
				if (!rt.isBlank()) refreshToken = rt;
			}
		} catch (Exception e) {
			SpotifyRemoteClient.LOGGER.error("Config error", e);
		}
	}

	public static boolean hasClientId() { return !clientId.isBlank(); }
	public static boolean connected() { return refreshToken != null; }

	private static void saveToken() {
		try {
			JsonObject j = new JsonObject();
			j.addProperty("refreshToken", refreshToken == null ? "" : refreshToken);
			Files.writeString(TOKEN, j.toString());
		} catch (IOException ignored) {}
	}

	// ------------------------------------------------------------------ auth
	public static void login() {
		if (!hasClientId()) { status = "Put your Client ID in config/spotifyremote.json, then restart"; return; }
		if (loggingIn) return;
		loggingIn = true;
		status = "Opening browser...";
		IO.execute(() -> {
			try (ServerSocket ss = new ServerSocket(PORT, 1, InetAddress.getByName("127.0.0.1"))) {
				ss.setSoTimeout(180_000);
				String verifier = randomString(64);
				String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
					MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
				String state = randomString(16);
				String url = "https://accounts.spotify.com/authorize?response_type=code"
					+ "&client_id=" + enc(clientId) + "&scope=" + enc(SCOPES)
					+ "&redirect_uri=" + enc(REDIRECT) + "&state=" + state
					+ "&code_challenge_method=S256&code_challenge=" + challenge;
				Util.getOperatingSystem().open(URI.create(url));
				status = "Waiting for Spotify login in your browser...";
				try (Socket s = ss.accept()) {
					s.setSoTimeout(10_000);
					BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
					String line = br.readLine();
					Map<String, String> q = parseQuery(line);
					boolean ok = state.equals(q.get("state")) && q.get("code") != null;
					String html = "<html><body style='font-family:sans-serif;text-align:center;margin-top:20vh'><h2>"
						+ (ok ? "Connected! You can close this tab and go back to Minecraft." : "Login cancelled.")
						+ "</h2></body></html>";
					byte[] body = html.getBytes(StandardCharsets.UTF_8);
					OutputStream out = s.getOutputStream();
					out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: "
						+ body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
					out.write(body);
					out.flush();
					if (!ok) throw new IOException("Login cancelled");
					tokenRequest("grant_type=authorization_code&code=" + enc(q.get("code"))
						+ "&redirect_uri=" + enc(REDIRECT) + "&client_id=" + enc(clientId)
						+ "&code_verifier=" + verifier);
				}
				status = "Connected";
			} catch (Exception e) {
				status = "Login failed: " + e.getMessage();
				SpotifyRemoteClient.LOGGER.warn("Spotify login failed", e);
			} finally {
				loggingIn = false;
			}
		});
	}

	public static void logout() {
		refreshToken = null;
		accessToken = null;
		saveToken();
		status = "";
	}

	private static void tokenRequest(String form) throws IOException {
		Res r = http("POST", "https://accounts.spotify.com/api/token", form, "application/x-www-form-urlencoded", null);
		if (r.code != 200) {
			if (r.body.contains("invalid_grant")) logout();
			throw new IOException("Token error " + r.code);
		}
		JsonObject j = JsonParser.parseString(r.body).getAsJsonObject();
		accessToken = j.get("access_token").getAsString();
		expiresAt = System.currentTimeMillis() + j.get("expires_in").getAsLong() * 1000L;
		if (j.has("refresh_token")) {
			refreshToken = j.get("refresh_token").getAsString();
			saveToken();
		}
	}

	private static synchronized String token() throws IOException {
		if (refreshToken == null) throw new IOException("Not connected");
		if (accessToken == null || System.currentTimeMillis() > expiresAt - 30_000) {
			tokenRequest("grant_type=refresh_token&refresh_token=" + enc(refreshToken) + "&client_id=" + enc(clientId));
		}
		return accessToken;
	}

	// ------------------------------------------------------------------ reads
	public static Playback playback() throws IOException {
		Res r = http("GET", API + "/me/player?additional_types=track", null, null, token());
		if (r.code != 200 || r.body.isBlank()) return Playback.NONE;
		JsonObject j = JsonParser.parseString(r.body).getAsJsonObject();
		boolean playing = j.has("is_playing") && j.get("is_playing").getAsBoolean();
		long prog = j.has("progress_ms") && !j.get("progress_ms").isJsonNull() ? j.get("progress_ms").getAsLong() : 0;
		Track t = j.has("item") && j.get("item").isJsonObject() ? track(j.getAsJsonObject("item")) : null;
		return new Playback(true, playing, t, prog, System.currentTimeMillis());
	}

	public static List<Track> queue() throws IOException {
		Res r = http("GET", API + "/me/player/queue", null, null, token());
		List<Track> out = new ArrayList<>();
		if (r.code != 200) return out;
		JsonObject j = JsonParser.parseString(r.body).getAsJsonObject();
		if (j.has("queue") && j.get("queue").isJsonArray()) {
			for (JsonElement e : j.getAsJsonArray("queue")) {
				if (!e.isJsonObject()) continue;
				Track t = track(e.getAsJsonObject());
				if (!t.uri().isEmpty() && out.size() < 30) out.add(t);
			}
		}
		return out;
	}

	public static List<Track> search(String q) throws IOException {
		Res r = http("GET", API + "/search?type=track&limit=10&q=" + enc(q), null, null, token());
		List<Track> out = new ArrayList<>();
		if (r.code != 200) throw new IOException("Search " + r.code);
		JsonObject j = JsonParser.parseString(r.body).getAsJsonObject();
		if (j.has("tracks")) {
			JsonArray items = j.getAsJsonObject("tracks").getAsJsonArray("items");
			for (JsonElement e : items) {
				if (e.isJsonObject()) out.add(track(e.getAsJsonObject()));
			}
		}
		return out;
	}

	// ------------------------------------------------------------------ controls (return an error text or null)
	public static String control(MediaControl.Action a) throws IOException {
		Res r = switch (a) {
			case PLAY_PAUSE -> playback().playing()
				? http("PUT", API + "/me/player/pause", null, null, token())
				: http("PUT", API + "/me/player/play", null, null, token());
			case NEXT -> http("POST", API + "/me/player/next", null, null, token());
			case PREVIOUS -> http("POST", API + "/me/player/previous", null, null, token());
		};
		return err(r);
	}

	public static String play(String uri) throws IOException {
		JsonObject b = new JsonObject();
		JsonArray arr = new JsonArray();
		arr.add(uri);
		b.add("uris", arr);
		return err(http("PUT", API + "/me/player/play", b.toString(), "application/json", token()));
	}

	public static String addToQueue(String uri) throws IOException {
		return err(http("POST", API + "/me/player/queue?uri=" + enc(uri), null, null, token()));
	}

	private static String err(Res r) {
		if (r.code >= 200 && r.code < 300) return null;
		return switch (r.code) {
			case 404 -> "No active Spotify device - open Spotify and play something";
			case 403 -> "Spotify Premium is required for this";
			case 401 -> "Spotify login expired - press Connect";
			case 429 -> "Too many requests, wait a moment";
			default -> "Spotify error " + r.code;
		};
	}

	// ------------------------------------------------------------------ helpers
	private static Track track(JsonObject o) {
		StringBuilder a = new StringBuilder();
		if (o.has("artists") && o.get("artists").isJsonArray()) {
			for (JsonElement e : o.getAsJsonArray("artists")) {
				if (!e.isJsonObject()) continue;
				if (a.length() > 0) a.append(", ");
				a.append(str(e.getAsJsonObject(), "name"));
			}
		}
		String img = null;
		if (o.has("album") && o.get("album").isJsonObject()) {
			JsonObject album = o.getAsJsonObject("album");
			if (album.has("images") && album.get("images").isJsonArray()) {
				JsonArray imgs = album.getAsJsonArray("images");
				if (imgs.size() > 0) {
					img = str(imgs.get(Math.min(1, imgs.size() - 1)).getAsJsonObject(), "url");
				}
			}
		}
		long dur = o.has("duration_ms") && !o.get("duration_ms").isJsonNull() ? o.get("duration_ms").getAsLong() : 0;
		return new Track(str(o, "uri"), str(o, "name"), a.toString(), img, dur);
	}

	private static String str(JsonObject o, String k) {
		return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : "";
	}

	private static String enc(String s) {
		return URLEncoder.encode(s, StandardCharsets.UTF_8);
	}

	private static String randomString(int n) {
		String chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~";
		SecureRandom rnd = new SecureRandom();
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < n; i++) sb.append(chars.charAt(rnd.nextInt(chars.length())));
		return sb.toString();
	}

	private static Map<String, String> parseQuery(String requestLine) {
		Map<String, String> m = new HashMap<>();
		if (requestLine == null) return m;
		String[] parts = requestLine.split(" ");
		if (parts.length < 2) return m;
		int i = parts[1].indexOf('?');
		if (i < 0) return m;
		for (String kv : parts[1].substring(i + 1).split("&")) {
			int e = kv.indexOf('=');
			if (e > 0) m.put(kv.substring(0, e), URLDecoder.decode(kv.substring(e + 1), StandardCharsets.UTF_8));
		}
		return m;
	}

	private static Res http(String method, String url, String body, String contentType, String bearer) throws IOException {
		HttpURLConnection c = (HttpURLConnection) URI.create(url).toURL().openConnection();
		c.setRequestMethod(method);
		c.setConnectTimeout(8000);
		c.setReadTimeout(10000);
		if (bearer != null) c.setRequestProperty("Authorization", "Bearer " + bearer);
		if (body != null || method.equals("POST") || method.equals("PUT")) {
			byte[] b = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
			c.setDoOutput(true);
			if (contentType != null) c.setRequestProperty("Content-Type", contentType);
			c.setFixedLengthStreamingMode(b.length);
			try (OutputStream o = c.getOutputStream()) { o.write(b); }
		}
		int code = c.getResponseCode();
		InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
		String text = in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
		return new Res(code, text);
	}
}
