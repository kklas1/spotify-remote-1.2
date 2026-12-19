package com.example.spotifyremote;

import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;

/** Rounded, frosted-glass drawing helpers. Everything respects Glass.alpha (used for pop animation). */
public final class Glass {
	/** Global opacity multiplier, 0..1. Set by the screen while animating. */
	public static float alpha = 1f;

	private Glass() {}

	public static int a(int argb) {
		int al = (int) (((argb >>> 24) & 0xFF) * alpha);
		return (al << 24) | (argb & 0xFFFFFF);
	}

	public static void rounded(DrawContext ctx, int x, int y, int w, int h, int r, int argb) {
		argb = a(argb);
		if ((argb >>> 24) == 0) return;
		r = Math.max(0, Math.min(r, Math.min(w, h) / 2));
		for (int i = 0; i < h; i++) {
			int dy = i < r ? r - i : (i >= h - r ? i - (h - r - 1) : 0);
			int inset = 0;
			if (dy > 0) {
				double d = dy - 0.5;
				inset = r - (int) Math.round(Math.sqrt(Math.max(0, r * r - d * d)));
			}
			ctx.fill(x + inset, y + i, x + w - inset, y + i + 1, argb);
		}
	}

	public static void fill(DrawContext ctx, int x1, int y1, int x2, int y2, int argb) {
		argb = a(argb);
		if ((argb >>> 24) == 0) return;
		ctx.fill(x1, y1, x2, y2, argb);
	}

	public static void text(DrawContext ctx, TextRenderer tr, String s, int x, int y, int rgb) {
		int al = (int) (255 * alpha);
		if (al < 12) return;
		ctx.drawTextWithShadow(tr, s, x, y, (al << 24) | (rgb & 0xFFFFFF));
	}

	public static void textCentered(DrawContext ctx, TextRenderer tr, String s, int cx, int y, int rgb) {
		text(ctx, tr, s, cx - tr.getWidth(s) / 2, y, rgb);
	}

	/** Frosted glass panel: soft shadow, milky cool body, bright rim, top sheen. */
	public static void panel(DrawContext ctx, int x, int y, int w, int h, int r) {
		for (int i = 6; i >= 1; i--) {
			rounded(ctx, x - i, y - i + 3, w + i * 2, h + i * 2, r + i, 0x0A000000);
		}
		rounded(ctx, x, y, w, h, r, 0x66FFFFFF);
		rounded(ctx, x + 1, y + 1, w - 2, h - 2, r - 1, 0x559FB4C8);
		rounded(ctx, x + 1, y + 1, w - 2, h - 2, r - 1, 0x30FFFFFF);
		rounded(ctx, x + 3, y + 2, w - 6, Math.max(4, h / 5), Math.max(2, r - 3), 0x1CFFFFFF);
	}

	public static void button(DrawContext ctx, int x, int y, int size, boolean hovered) {
		int r = size / 2;
		rounded(ctx, x, y, size, size, r, hovered ? 0x99FFFFFF : 0x55FFFFFF);
		rounded(ctx, x + 1, y + 1, size - 2, size - 2, r - 1, hovered ? 0x609FB4C8 : 0x409FB4C8);
	}

	public static void pill(DrawContext ctx, int x, int y, int w, int h, boolean active, boolean hovered) {
		int r = h / 2;
		rounded(ctx, x, y, w, h, r, active ? 0x90FFFFFF : (hovered ? 0x60FFFFFF : 0x38FFFFFF));
		rounded(ctx, x + 1, y + 1, w - 2, h - 2, r - 1, active ? 0x70B9D3EA : 0x309FB4C8);
	}

	// ---- icons ----
	public static void triangleRight(DrawContext ctx, int x, int cy, int halfH, int len, int rgb) {
		for (int dy = -halfH; dy <= halfH; dy++) {
			int w = (int) Math.round(len * (1.0 - Math.abs(dy) / (double) (halfH + 1)));
			fill(ctx, x, cy + dy, x + w, cy + dy + 1, 0xFF000000 | rgb);
		}
	}

	public static void triangleLeft(DrawContext ctx, int xRight, int cy, int halfH, int len, int rgb) {
		for (int dy = -halfH; dy <= halfH; dy++) {
			int w = (int) Math.round(len * (1.0 - Math.abs(dy) / (double) (halfH + 1)));
			fill(ctx, xRight - w, cy + dy, xRight, cy + dy + 1, 0xFF000000 | rgb);
		}
	}
}
