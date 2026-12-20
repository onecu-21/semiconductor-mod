package com.semiconductor.world;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;

import com.semiconductor.net.Payloads;

/**
 * A picture in 24-bit color, 32 by 32 on a single block. Displays in a flat rectangle can be joined
 * into a panel, which shows the picture of its top left block across all of them.
 */
public class DisplayBlockEntity extends SyncedBlockEntity {
	public static final int SIZE = 32;
	public static final int PIXELS = SIZE * SIZE;

	public static final int MAX_PANEL = 16;
	/** Panels gain 32 pixels per block up to this; larger ones are stretched. */
	public static final int MAX_PIXELS = 256;

	/** Only the top left block of a panel holds more than 32 by 32. */
	private int[] pixels = new int[PIXELS];
	/** Bumped on every change, so that the client knows when to upload again. */
	private int version;
	private int cols = 1;
	private int rows = 1;
	private int col;
	private int row;

	public DisplayBlockEntity(BlockPos pos, BlockState state) {
		super(Content.DISPLAY_ENTITY, pos, state);
	}

	/** Size of the picture this block holds. */
	public int width() {
		return col == 0 && row == 0 ? Math.min(MAX_PIXELS, SIZE * cols) : SIZE;
	}

	public int height() {
		return col == 0 && row == 0 ? Math.min(MAX_PIXELS, SIZE * rows) : SIZE;
	}

	/** 0xRRGGBB, row by row from the top left. */
	public int pixel(int x, int y) {
		return pixels[y * width() + x];
	}

	public int version() {
		return version;
	}

	/** Applies a rectangle of pixels sent by the server. */
	public void patch(int x, int y, int width, int height, int[] colors) {
		if (x < 0 || y < 0 || width < 0 || height < 0 || x + width > width() || y + height > height() || colors.length != width * height) {
			return;
		}
		for (int i = 0; i < height; i++) {
			System.arraycopy(colors, i * width, pixels, (y + i) * width() + x, width);
		}
		version++;
	}

	public int cols() {
		return cols;
	}

	public int rows() {
		return rows;
	}

	public int col() {
		return col;
	}

	public int row() {
		return row;
	}

	/** To the right as the screen's viewer sees it. */
	private static Direction right(BlockState state) {
		return state.getValue(DisplayBlock.FACING).getCounterClockWise();
	}

	private BlockPos anchor() {
		return worldPosition.relative(right(getBlockState()), -col).above(row);
	}

	/** The display holding the picture: the panel's top left block, or this one. */
	public DisplayBlockEntity screen() {
		if ((col != 0 || row != 0) && level != null && level.getBlockEntity(anchor()) instanceof DisplayBlockEntity anchor) {
			return anchor;
		}
		return this;
	}

	/**
	 * Joins the rectangle spanned by two opposite corners into one panel. Returns
	 * false if it is not a flat rectangle of displays facing the same way.
	 */
	public static boolean join(Level level, BlockPos first, BlockPos second) {
		if (!(level.getBlockEntity(first) instanceof DisplayBlockEntity display)) {
			return false;
		}
		Direction facing = display.getBlockState().getValue(DisplayBlock.FACING);
		Direction right = facing.getCounterClockWise();
		BlockPos span = second.subtract(first);
		int across = span.getX() * right.getStepX() + span.getZ() * right.getStepZ();
		int depth = span.getX() * facing.getStepX() + span.getZ() * facing.getStepZ();
		int width = Math.abs(across) + 1;
		int height = Math.abs(span.getY()) + 1;
		if (depth != 0 || width > MAX_PANEL || height > MAX_PANEL) {
			return false;
		}
		BlockPos anchor = first.relative(right, Math.min(across, 0)).above(Math.max(span.getY(), 0));
		List<DisplayBlockEntity> members = new ArrayList<>();
		for (int y = 0; y < height; y++) {
			for (int x = 0; x < width; x++) {
				if (!(level.getBlockEntity(anchor.relative(right, x).below(y)) instanceof DisplayBlockEntity member)
						|| member.getBlockState().getValue(DisplayBlock.FACING) != facing) {
					return false;
				}
				members.add(member);
			}
		}
		members.forEach(DisplayBlockEntity::split);
		for (int i = 0; i < members.size(); i++) {
			members.get(i).place(width, height, i % width, i / width);
		}
		return true;
	}

	/** Breaks up the panel this display belongs to. */
	public void split() {
		if (level == null || cols == 1 && rows == 1) {
			return;
		}
		BlockPos anchor = anchor();
		Direction right = right(getBlockState());
		int width = cols;
		int height = rows;
		for (int y = 0; y < height; y++) {
			for (int x = 0; x < width; x++) {
				if (level.getBlockEntity(anchor.relative(right, x).below(y)) instanceof DisplayBlockEntity member
						&& member.cols == width && member.rows == height && member.col == x && member.row == y) {
					member.place(1, 1, 0, 0);
				}
			}
		}
	}

	private void place(int cols, int rows, int col, int row) {
		this.cols = cols;
		this.rows = rows;
		this.col = col;
		this.row = row;
		if (pixels.length != width() * height()) {
			pixels = new int[width() * height()];
		}
		version++;
		sync();
	}

	@Override
	public void preRemoveSideEffects(BlockPos pos, BlockState state) {
		split();
	}

	/**
	 * Takes over every pixel of the frame that is not negative and sends the
	 * changed rectangle to players. A 32 by 32 frame is scaled to the picture.
	 */
	void draw(int[] frame) {
		int w = width();
		int h = height();
		boolean legacy = frame.length == PIXELS;
		int left = w, top = h, right = 0, bottom = 0;
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				int value = frame[legacy ? y * SIZE / h * SIZE + x * SIZE / w : y * MAX_PIXELS + x];
				if (value >= 0 && pixels[y * w + x] != value) {
					pixels[y * w + x] = value;
					left = Math.min(left, x);
					top = Math.min(top, y);
					right = Math.max(right, x + 1);
					bottom = Math.max(bottom, y + 1);
				}
			}
		}
		if (right == 0) {
			return;
		}
		version++;
		setChanged();
		if (level instanceof ServerLevel server) {
			int[] colors = new int[(right - left) * (bottom - top)];
			for (int y = top; y < bottom; y++) {
				System.arraycopy(pixels, y * w + left, colors, (y - top) * (right - left), right - left);
			}
			var patch = new Payloads.DisplayPatch(worldPosition, left, top, right - left, bottom - top, colors);
			for (ServerPlayer player : PlayerLookup.tracking(this)) {
				ServerPlayNetworking.send(player, patch);
			}
		}
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.putIntArray("pixels", pixels);
		output.putIntArray("panel", new int[] {cols, rows, col, row});
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		int[] panel = input.getIntArray("panel").orElse(null);
		if (panel != null && panel.length == 4) {
			cols = panel[0];
			rows = panel[1];
			col = panel[2];
			row = panel[3];
		}
		int[] saved = input.getIntArray("pixels").orElse(null);
		if (saved != null && saved.length == width() * height()) {
			pixels = saved.clone();
			version++;
		}
	}
}
