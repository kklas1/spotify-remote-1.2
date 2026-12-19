package com.example.spotifyremote;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class SpotifyRemoteClient implements ClientModInitializer {
	public static final Logger LOGGER = LoggerFactory.getLogger("spotifyremote");
	private static final String CATEGORY = "key.categories.spotifyremote";

	private static KeyBinding playPause, next, prev;
	public static KeyBinding openPanel;

	private static volatile String toastText = "";
	private static volatile long toastUntil = 0;

	@Override
	public void onInitializeClient() {
		System.setProperty("java.awt.headless", "true"); // for cover image decoding (ImageIO)
		SpotifyApi.init();

		playPause = reg("key.spotifyremote.playpause", GLFW.GLFW_KEY_BACKSLASH);
		next = reg("key.spotifyremote.next", GLFW.GLFW_KEY_RIGHT_BRACKET);
		prev = reg("key.spotifyremote.prev", GLFW.GLFW_KEY_LEFT_BRACKET);
		openPanel = reg("key.spotifyremote.panel", GLFW.GLFW_KEY_U);

		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			while (playPause.wasPressed()) act(MediaControl.Action.PLAY_PAUSE, "Play / Pause");
			while (next.wasPressed()) act(MediaControl.Action.NEXT, "Next track");
			while (prev.wasPressed()) act(MediaControl.Action.PREVIOUS, "Previous track");
			while (openPanel.wasPressed()) {
				if (client.currentScreen == null) client.setScreen(new SpotifyScreen());
			}
		});

		HudRenderCallback.EVENT.register(SpotifyRemoteClient::renderToast);
	}

	private static KeyBinding reg(String id, int key) {
		return KeyBindingHelper.registerKeyBinding(new KeyBinding(id, InputUtil.Type.KEYSYM, key, CATEGORY));
	}

	public static void toast(String message) {
		toastText = message;
		toastUntil = System.currentTimeMillis() + 1800;
	}

	/** Uses the Spotify Web API when logged in, otherwise falls back to OS media keys. */
	public static void act(MediaControl.Action action, String message) {
		toast(message);
		if (SpotifyApi.connected()) {
			SpotifyApi.IO.execute(() -> {
				try {
					String err = SpotifyApi.control(action);
					if (err != null) toast(err);
				} catch (Exception e) {
					toast("Can't reach Spotify");
				}
			});
		} else {
			MediaControl.send(action);
		}
	}

	private static void renderToast(DrawContext ctx, net.minecraft.client.render.RenderTickCounter tick) {
		long left = toastUntil - System.currentTimeMillis();
		if (left <= 0) return;
		MinecraftClient mc = MinecraftClient.getInstance();
		if (mc.currentScreen instanceof SpotifyScreen) return; // panel is open, no need for toast
		String text = toastText;
		int tw = mc.textRenderer.getWidth(text);
		int w = tw + 34, h = 22;
		int x = (ctx.getScaledWindowWidth() - w) / 2;
		int y = 10;
		Glass.alpha = left < 300 ? left / 300f : 1f;
		Glass.panel(ctx, x, y, w, h, 11);
		Glass.rounded(ctx, x + 9, y + 8, 6, 6, 3, 0xFF1DB954);
		Glass.text(ctx, mc.textRenderer, text, x + 22, y + 7, 0xFFFFFF);
		Glass.alpha = 1f;
	}
}
