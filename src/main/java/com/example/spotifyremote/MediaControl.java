package com.example.spotifyremote;

import com.sun.jna.Library;
import com.sun.jna.Native;

import java.util.Locale;

/** Sends play/pause/next/previous to Spotify using OS-level controls. No Spotify login or API key needed. */
public final class MediaControl {
	public enum Action { PLAY_PAUSE, NEXT, PREVIOUS }

	private static final String OS = System.getProperty("os.name").toLowerCase(Locale.ROOT);

	// Windows media virtual-key codes
	private static final int VK_MEDIA_NEXT_TRACK = 0xB0;
	private static final int VK_MEDIA_PREV_TRACK = 0xB1;
	private static final int VK_MEDIA_PLAY_PAUSE = 0xB3;
	private static final int KEYEVENTF_KEYUP = 0x0002;

	private interface User32 extends Library {
		void keybd_event(byte bVk, byte bScan, int dwFlags, long dwExtraInfo);
	}

	private static User32 user32;

	private MediaControl() {}

	public static void send(Action action) {
		// Run off the game thread so Minecraft never stutters.
		Thread t = new Thread(() -> {
			try {
				if (OS.contains("win")) {
					windows(action);
				} else if (OS.contains("mac")) {
					mac(action);
				} else {
					linux(action);
				}
			} catch (Throwable e) {
				SpotifyRemoteClient.LOGGER.error("Could not control Spotify", e);
			}
		}, "SpotifyRemote-Worker");
		t.setDaemon(true);
		t.start();
	}

	private static synchronized void windows(Action action) {
		if (user32 == null) user32 = Native.load("user32", User32.class);
		int vk = switch (action) {
			case PLAY_PAUSE -> VK_MEDIA_PLAY_PAUSE;
			case NEXT -> VK_MEDIA_NEXT_TRACK;
			case PREVIOUS -> VK_MEDIA_PREV_TRACK;
		};
		user32.keybd_event((byte) vk, (byte) 0, 0, 0);
		user32.keybd_event((byte) vk, (byte) 0, KEYEVENTF_KEYUP, 0);
	}

	private static void mac(Action action) throws Exception {
		String cmd = switch (action) {
			case PLAY_PAUSE -> "playpause";
			case NEXT -> "next track";
			case PREVIOUS -> "previous track";
		};
		new ProcessBuilder("osascript", "-e", "tell application \"Spotify\" to " + cmd).start();
	}

	private static void linux(Action action) throws Exception {
		String cmd = switch (action) {
			case PLAY_PAUSE -> "play-pause";
			case NEXT -> "next";
			case PREVIOUS -> "previous";
		};
		// requires: sudo apt install playerctl
		new ProcessBuilder("playerctl", "-p", "spotify", cmd).start();
	}
}
