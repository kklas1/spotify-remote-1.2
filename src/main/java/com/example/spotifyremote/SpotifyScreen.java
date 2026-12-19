package com.example.spotifyremote;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Glass Spotify panel: sits at the top, pops in/out, no background blur. */
public class SpotifyScreen extends Screen {
	private static final int W = 288, H = 204, TOP = 8;
	private static final long ANIM_NS = 230_000_000L;
	private static final int ROWS = 4, ROW_H = 18;

	// cover texture is static so it survives closing/reopening the panel
	private static Identifier coverId;
	private static String coverUrl;
	private static volatile String loadingUrl;
	private static final AtomicInteger COVER_COUNTER = new AtomicInteger();
	private static int tab = 0; // 0 = queue, 1 = search

	private volatile SpotifyApi.Playback pb = SpotifyApi.Playback.NONE;
	private volatile List<SpotifyApi.Track> queue = List.of();
	private volatile List<SpotifyApi.Track> results = List.of();
	private volatile String note = "";
	private ScheduledExecutorService poller;
	private TextFieldWidget field;
	private long openAt = 0, closeAt = 0;
	private boolean closing = false, animDone = false;
	private int scroll = 0;

	public SpotifyScreen() {
		super(Text.literal("Spotify"));
	}

	@Override
	public boolean shouldPause() { return false; }

	/** No blur, no darkening: the game stays fully visible behind the glass. */
	@Override
	public void renderBackground(DrawContext ctx, int mouseX, int mouseY, float delta) {}

	// ------------------------------------------------------------------ lifecycle
	@Override
	protected void init() {
		String old = field != null ? field.getText() : "";
		field = new TextFieldWidget(this.textRenderer, px() + 18, TOP + 104, W - 36, 10, Text.empty());
		field.setDrawsBackground(false);
		field.setMaxLength(64);
		field.setPlaceholder(Text.literal("Search songs, press Enter"));
		field.setText(old);
		field.setVisible(tab == 1);
		this.addSelectableChild(field);
		if (tab == 1) { this.setFocused(field); field.setFocused(true); }

		if (openAt == 0) openAt = System.nanoTime();
		if (poller == null) {
			poller = Executors.newSingleThreadScheduledExecutor(r -> {
				Thread t = new Thread(r, "SpotifyRemote-Poll");
				t.setDaemon(true);
				return t;
			});
			poller.scheduleWithFixedDelay(this::refresh, 0, 2, TimeUnit.SECONDS);
		}
	}

	@Override
	public void removed() {
		if (poller != null) poller.shutdownNow();
		super.removed();
	}

	/** Starts the pop-out animation; the screen really closes when it ends. */
	@Override
	public void close() {
		if (closing) return;
		closing = true;
		closeAt = System.nanoTime();
	}

	private void refresh() {
		if (!SpotifyApi.connected()) return;
		try {
			SpotifyApi.Playback p = SpotifyApi.playback();
			pb = p;
			if (p.track() != null) loadCover(p.track().imageUrl());
			if (tab == 0) queue = SpotifyApi.queue();
			note = "";
		} catch (Exception e) {
			note = "Can't reach Spotify";
		}
	}

	private void refreshSoon() {
		if (poller != null && !poller.isShutdown()) poller.schedule(this::refresh, 600, TimeUnit.MILLISECONDS);
	}

	// ------------------------------------------------------------------ cover art
	private static void loadCover(String url) {
		if (url == null || url.isEmpty() || url.equals(coverUrl) || url.equals(loadingUrl)) return;
		loadingUrl = url;
		SpotifyApi.IO.execute(() -> {
			try {
				HttpURLConnection c = (HttpURLConnection) URI.create(url).toURL().openConnection();
				c.setRequestProperty("User-Agent", "SpotifyRemote/1.0");
				c.setConnectTimeout(8000);
				c.setReadTimeout(10000);
				byte[] bytes;
				try (InputStream in = c.getInputStream()) { bytes = in.readAllBytes(); }
				BufferedImage src = ImageIO.read(new ByteArrayInputStream(bytes));
				BufferedImage dst = new BufferedImage(128, 128, BufferedImage.TYPE_INT_ARGB);
				Graphics2D g = dst.createGraphics();
				g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
				g.drawImage(src, 0, 0, 128, 128, null);
				g.dispose();
				ByteArrayOutputStream bo = new ByteArrayOutputStream();
				ImageIO.write(dst, "png", bo);
				NativeImage ni = NativeImage.read(new ByteArrayInputStream(bo.toByteArray()));
				MinecraftClient mc = MinecraftClient.getInstance();
				mc.execute(() -> {
					Identifier id = Identifier.of("spotifyremote", "cover/" + COVER_COUNTER.incrementAndGet());
					mc.getTextureManager().registerTexture(id, new NativeImageBackedTexture(ni));
					Identifier old = coverId;
					coverId = id;
					coverUrl = url;
					if (old != null) mc.getTextureManager().destroyTexture(old);
				});
			} catch (Throwable e) {
				SpotifyRemoteClient.LOGGER.warn("Cover load failed: {}", e.toString());
			} finally {
				loadingUrl = null;
			}
		});
	}

	// ------------------------------------------------------------------ geometry
	private int px() { return (this.width - W) / 2; }
	private int tx() { return px() + 80; }
	private int btnX(int i) { return tx() + 58 + i * 32; }
	private int btnY() { return TOP + 52; }
	private int listY() { return TOP + 122; }

	private boolean inCircle(double mx, double my, int x, int y, int size) {
		return Math.hypot(mx - (x + size / 2.0), my - (y + size / 2.0)) <= size / 2.0;
	}

	private boolean inRect(double mx, double my, int x, int y, int w, int h) {
		return mx >= x && mx < x + w && my >= y && my < y + h;
	}

	// ------------------------------------------------------------------ rendering
	private static float easeOutBack(float t) {
		float c1 = 1.70158f, c3 = c1 + 1f;
		float u = t - 1f;
		return 1f + c3 * u * u * u + c1 * u * u;
	}

	@Override
	public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
		long now = System.nanoTime();
		float scale, alpha;
		if (!closing) {
			float p = Math.min(1f, (now - openAt) / (float) ANIM_NS);
			scale = 0.6f + 0.4f * easeOutBack(p);
			alpha = Math.min(1f, p * 1.6f);
			animDone = p >= 1f;
		} else {
			float q = Math.min(1f, (now - closeAt) / (float) ANIM_NS);
			if (q >= 1f) { this.client.setScreen(null); return; }
			scale = 1f - 0.18f * q * q;
			alpha = 1f - q;
			animDone = false;
		}

		Glass.alpha = alpha;
		var m = ctx.getMatrices();
		m.push();
		m.translate(this.width / 2f, TOP, 0f);
		m.scale(scale, scale, 1f);
		m.translate(-this.width / 2f, -TOP, 0f);
		try {
			drawPanel(ctx, mouseX, mouseY, delta);
		} finally {
			m.pop();
			Glass.alpha = 1f;
		}
	}

	private static String fmt(long ms) {
		long s = Math.max(0, ms / 1000);
		return (s / 60) + ":" + String.format("%02d", s % 60);
	}

	private void drawPanel(DrawContext ctx, int mx, int my, float delta) {
		int px = px(), py = TOP, tx = tx();
		boolean ready = animDone && !closing;
		boolean connected = SpotifyApi.connected();
		SpotifyApi.Playback b = pb;
		SpotifyApi.Track t = connected ? b.track() : null;

		Glass.panel(ctx, px, py, W, H, 14);

		// --- cover
		Glass.rounded(ctx, px + 10, py + 10, 60, 60, 4, 0x66FFFFFF);
		if (coverId != null && t != null) {
			RenderSystem.enableBlend();
			RenderSystem.setShaderColor(1f, 1f, 1f, Glass.alpha);
			ctx.drawTexture(coverId, px + 13, py + 13, 54, 54, 0f, 0f, 128, 128, 128, 128);
			RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
		} else {
			Glass.rounded(ctx, px + 28, py + 28, 24, 24, 12, 0xCC1DB954);
		}

		// --- title / artist
		String title = t != null ? t.name() : (connected ? "Nothing playing" : "Spotify Remote");
		String artist = t != null ? t.artists() : (connected ? "Open Spotify and press play" : "Connect to see cover, queue & search");
		Glass.text(ctx, textRenderer, textRenderer.trimToWidth(title, 198), tx, py + 13, 0xFFFFFF);
		Glass.text(ctx, textRenderer, textRenderer.trimToWidth(artist, 198), tx, py + 26, 0xD3DCE6);

		// --- progress
		long elapsed = 0, total = 0;
		if (t != null) {
			total = t.durationMs();
			elapsed = b.progressMs() + (b.playing() ? System.currentTimeMillis() - b.fetchedAt() : 0);
			elapsed = Math.min(elapsed, total);
		}
		Glass.rounded(ctx, tx, py + 42, 198, 4, 2, 0x44FFFFFF);
		if (total > 0) {
			int fw = Math.max(4, (int) (198L * elapsed / total));
			Glass.rounded(ctx, tx, py + 42, fw, 4, 2, 0xFFFFFFFF);
		}
		if (t != null) {
			Glass.text(ctx, textRenderer, fmt(elapsed), tx, py + 57, 0xD3DCE6);
			String tot = fmt(total);
			Glass.text(ctx, textRenderer, tot, tx + 198 - textRenderer.getWidth(tot), py + 57, 0xD3DCE6);
		}

		// --- transport buttons
		int by = btnY();
		for (int i = 0; i < 3; i++) {
			Glass.button(ctx, btnX(i), by, 18, ready && inCircle(mx, my, btnX(i), by, 18));
		}
		int cy = by + 9, c0 = btnX(0) + 9, c1 = btnX(1) + 9, c2 = btnX(2) + 9, wh = 0xFFFFFF;
		Glass.fill(ctx, c0 - 5, cy - 3, c0 - 3, cy + 4, 0xFFFFFFFF);
		Glass.triangleLeft(ctx, c0 + 5, cy, 3, 8, wh);
		if (connected && b.playing()) {
			Glass.fill(ctx, c1 - 4, cy - 4, c1 - 2, cy + 5, 0xFFFFFFFF);
			Glass.fill(ctx, c1 + 2, cy - 4, c1 + 4, cy + 5, 0xFFFFFFFF);
		} else {
			Glass.triangleRight(ctx, c1 - 3, cy, 4, 8, wh);
		}
		Glass.triangleRight(ctx, c2 - 5, cy, 3, 8, wh);
		Glass.fill(ctx, c2 + 3, cy - 3, c2 + 5, cy + 4, 0xFFFFFFFF);

		// --- tabs + connect
		int ty = py + 80;
		Glass.pill(ctx, px + 10, ty, 52, 16, tab == 0, ready && inRect(mx, my, px + 10, ty, 52, 16));
		Glass.pill(ctx, px + 66, ty, 52, 16, tab == 1, ready && inRect(mx, my, px + 66, ty, 52, 16));
		Glass.textCentered(ctx, textRenderer, "Queue", px + 36, ty + 4, 0xFFFFFF);
		Glass.textCentered(ctx, textRenderer, "Search", px + 92, ty + 4, 0xFFFFFF);
		if (connected) {
			Glass.rounded(ctx, px + W - 74, ty + 5, 6, 6, 3, 0xFF1DB954);
			Glass.text(ctx, textRenderer, "Connected", px + W - 64, ty + 4, 0xD3DCE6);
		} else {
			boolean hv = ready && inRect(mx, my, px + W - 82, ty, 72, 16);
			Glass.pill(ctx, px + W - 82, ty, 72, 16, false, hv);
			Glass.textCentered(ctx, textRenderer, "Connect", px + W - 46, ty + 4, 0xFFFFFF);
		}

		// --- content
		if (!connected) {
			drawSetupHelp(ctx, px, py);
		} else if (tab == 0) {
			Glass.text(ctx, textRenderer, "Up next", px + 12, py + 105, 0xD3DCE6);
			drawList(ctx, queue, false, "Queue is empty", mx, my, ready);
		} else {
			Glass.rounded(ctx, px + 10, py + 100, W - 20, 17, 8, 0x50FFFFFF);
			Glass.rounded(ctx, px + 11, py + 101, W - 22, 15, 7, 0x3A1C2A3A);
			if (Glass.alpha > 0.95f) field.render(ctx, mx, my, delta);
			drawList(ctx, results, true, "Type a song and press Enter", mx, my, ready);
		}

		String n = note;
		if (connected && !n.isEmpty()) {
			Glass.text(ctx, textRenderer, textRenderer.trimToWidth(n, W - 24), px + 12, py + H - 11, 0xFFD0D0);
		}
	}

	private void drawSetupHelp(DrawContext ctx, int px, int py) {
		int y = py + 104;
		int c = 0xE8EEF5;
		if (!SpotifyApi.hasClientId()) {
			Glass.text(ctx, textRenderer, "1. Create an app at developer.spotify.com", px + 12, y, c);
			Glass.text(ctx, textRenderer, "2. Redirect URI: " + SpotifyApi.REDIRECT, px + 12, y + 12, c);
			Glass.text(ctx, textRenderer, "3. Put Client ID in config/spotifyremote.json", px + 12, y + 24, c);
			Glass.text(ctx, textRenderer, "4. Restart the game, press Connect", px + 12, y + 36, c);
		} else {
			Glass.text(ctx, textRenderer, "Press Connect and log in with your browser", px + 12, y, c);
			Glass.text(ctx, textRenderer, "(Spotify Premium is needed for control)", px + 12, y + 12, 0xD3DCE6);
		}
		String st = SpotifyApi.status;
		if (!st.isEmpty()) {
			Glass.text(ctx, textRenderer, textRenderer.trimToWidth(st, W - 24), px + 12, y + 52, 0xFFE9A8);
		}
		Glass.text(ctx, textRenderer, "Buttons above still work via media keys", px + 12, py + H - 12, 0xB8C4D2);
	}

	private void drawList(DrawContext ctx, List<SpotifyApi.Track> list, boolean withAdd, String empty, int mx, int my, boolean ready) {
		int px = px(), ly = listY();
		if (list.isEmpty()) {
			Glass.text(ctx, textRenderer, empty, px + 12, ly + 4, 0xB8C4D2);
			return;
		}
		scroll = Math.max(0, Math.min(scroll, Math.max(0, list.size() - ROWS)));
		for (int i = 0; i < ROWS; i++) {
			int idx = scroll + i;
			if (idx >= list.size()) break;
			SpotifyApi.Track t = list.get(idx);
			int y = ly + i * ROW_H;
			boolean hov = ready && inRect(mx, my, px + 10, y, W - 20, 17);
			if (hov) Glass.rounded(ctx, px + 10, y, W - 20, 17, 6, 0x30FFFFFF);
			int right = withAdd ? W - 20 - 22 : W - 20 - 6;
			String name = textRenderer.trimToWidth(t.name(), Math.min(right - 10, 140));
			int nw = textRenderer.getWidth(name);
			Glass.text(ctx, textRenderer, name, px + 15, y + 5, 0xFFFFFF);
			int avail = right - nw - 12;
			if (avail > 24) {
				Glass.text(ctx, textRenderer, textRenderer.trimToWidth(t.artists(), avail), px + 15 + nw + 6, y + 5, 0xB8C4D2);
			}
			if (withAdd) {
				int bx = px + W - 10 - 18;
				boolean hb = ready && inRect(mx, my, bx, y, 16, 17);
				Glass.button(ctx, bx, y, 16, hb);
				Glass.fill(ctx, bx + 4, y + 7, bx + 12, y + 9, 0xFFFFFFFF);
				Glass.fill(ctx, bx + 7, y + 4, bx + 9, y + 12, 0xFFFFFFFF);
			}
		}
	}

	// ------------------------------------------------------------------ input
	private void runSearch() {
		String q = field.getText().trim();
		if (q.isEmpty() || !SpotifyApi.connected()) return;
		note = "Searching...";
		SpotifyApi.IO.execute(() -> {
			try {
				results = SpotifyApi.search(q);
				scroll = 0;
				note = results.isEmpty() ? "No results" : "";
			} catch (Exception e) {
				note = "Search failed";
			}
		});
	}

	private void setTab(int t) {
		tab = t;
		scroll = 0;
		field.setVisible(t == 1);
		if (t == 1) { this.setFocused(field); field.setFocused(true); }
		else { field.setFocused(false); this.setFocused(null); refreshSoon(); }
	}

	@Override
	public boolean mouseClicked(double mx, double my, int button) {
		if (closing || !animDone) return true;
		super.mouseClicked(mx, my, button);
		if (button != 0) return true;

		int px = px(), py = TOP;
		if (!inRect(mx, my, px, py, W, H)) { close(); return true; }

		// transport
		MediaControl.Action[] acts = { MediaControl.Action.PREVIOUS, MediaControl.Action.PLAY_PAUSE, MediaControl.Action.NEXT };
		String[] msgs = { "Previous track", "Play / Pause", "Next track" };
		for (int i = 0; i < 3; i++) {
			if (inCircle(mx, my, btnX(i), btnY(), 18)) {
				SpotifyRemoteClient.act(acts[i], msgs[i]);
				refreshSoon();
				return true;
			}
		}

		int ty = py + 80;
		if (inRect(mx, my, px + 10, ty, 52, 16)) { setTab(0); return true; }
		if (inRect(mx, my, px + 66, ty, 52, 16)) { setTab(1); return true; }
		if (!SpotifyApi.connected()) {
			if (inRect(mx, my, px + W - 82, ty, 72, 16)) SpotifyApi.login();
			return true;
		}

		// list rows
		List<SpotifyApi.Track> list = tab == 0 ? queue : results;
		if (tab == 1) {
			for (int i = 0; i < ROWS; i++) {
				int idx = scroll + i;
				if (idx >= list.size()) break;
				SpotifyApi.Track t = list.get(idx);
				int y = listY() + i * ROW_H;
				if (inRect(mx, my, px + W - 28, y, 16, 17)) {
					SpotifyRemoteClient.toast("Added to queue: " + t.name());
					SpotifyApi.IO.execute(() -> {
						try {
							String err = SpotifyApi.addToQueue(t.uri());
							if (err != null) SpotifyRemoteClient.toast(err);
						} catch (Exception e) { SpotifyRemoteClient.toast("Can't reach Spotify"); }
					});
					refreshSoon();
					return true;
				}
				if (inRect(mx, my, px + 10, y, W - 20, 17)) {
					SpotifyRemoteClient.toast("Playing: " + t.name());
					SpotifyApi.IO.execute(() -> {
						try {
							String err = SpotifyApi.play(t.uri());
							if (err != null) SpotifyRemoteClient.toast(err);
						} catch (Exception e) { SpotifyRemoteClient.toast("Can't reach Spotify"); }
					});
					refreshSoon();
					return true;
				}
			}
		}
		return true;
	}

	@Override
	public boolean mouseScrolled(double mx, double my, double hAmount, double vAmount) {
		List<SpotifyApi.Track> list = tab == 0 ? queue : results;
		scroll = Math.max(0, Math.min(scroll - (int) Math.signum(vAmount), Math.max(0, list.size() - ROWS)));
		return true;
	}

	@Override
	public boolean keyPressed(int key, int scan, int mods) {
		if (closing) return true;
		if (key == GLFW.GLFW_KEY_ESCAPE) { close(); return true; }
		boolean typing = tab == 1 && field.isFocused();
		if (typing && (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER)) {
			runSearch();
			return true;
		}
		if (!typing && SpotifyRemoteClient.openPanel.matchesKey(key, scan)) { close(); return true; }
		return super.keyPressed(key, scan, mods);
	}
}
