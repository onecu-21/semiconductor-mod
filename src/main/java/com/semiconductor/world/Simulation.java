package com.semiconductor.world;

import java.util.Arrays;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.semiconductor.SemiconductorMod;
import com.semiconductor.board.Board;
import com.semiconductor.board.BoardDesign;

/**
 * Runs a board on worker threads, one tick's worth of cycles at a time. The
 * circuit belongs to the worker while a step is in flight and to the server
 * thread otherwise, so pin values are only exchanged at tick boundaries.
 */
final class Simulation {
	/** CPU time one board may use per tick; it slows down rather than lag the game. */
	private static final long BUDGET_NANOS = 40_000_000;
	private static final ExecutorService WORKERS = Executors.newFixedThreadPool(
			Math.clamp(Runtime.getRuntime().availableProcessors() - 2, 1, 4), task -> {
				Thread thread = new Thread(task, "semiconductor-sim");
				thread.setDaemon(true);
				return thread;
			});

	/**
	 * What one step produced, per board output: the value at its end and, for
	 * display connectors, the pixels written ({@link #UNTOUCHED} elsewhere) and
	 * the characters if a console chip drives it.
	 */
	record Step(long[] outputs, int[][] frames, int[][] texts) {
	}

	static final int UNTOUCHED = -1;

	final Board board;
	private Future<Step> step;

	Simulation(Board board) {
		this.board = board;
	}

	/**
	 * @return the finished step, or null while there is none; a new step is only
	 *         started after the previous one was collected
	 */
	Step exchange(long[] inputs, long[] typed) {
		Step finished = null;
		if (step != null) {
			if (!step.isDone()) {
				return null;
			}
			finished = await();
		}
		step = WORKERS.submit(() -> run(inputs, typed));
		return finished;
	}

	private Step run(long[] inputs, long[] typed) {
		var circuit = board.circuit();
		for (int i = 0; i < inputs.length; i++) {
			circuit.setInput(i, inputs[i]);
		}
		int count = board.outputs().size();
		int[][] frames = new int[count][];
		int displays = 0;
		int display = -1;
		for (int i = 0; i < count; i++) {
			int width = board.outputs().get(i).width();
			if (BoardDesign.isDisplay(width)) {
				int side = width == BoardDesign.DISPLAY_WIDTH ? DisplayBlockEntity.SIZE : DisplayBlockEntity.MAX_PIXELS;
				frames[i] = new int[side * side];
				Arrays.fill(frames[i], UNTOUCHED);
				displays++;
				display = i;
			}
		}
		// A display sees every clock cycle, not just the last one of the tick.
		Runnable sample = displays < 2 ? null : () -> {
			for (int i = 0; i < count; i++) {
				if (frames[i] != null) {
					long value = circuit.output(i);
					// {we, y, x, rgb}, with 5 or 8 bit coordinates.
					int bits = frames[i].length == DisplayBlockEntity.PIXELS ? 5 : 8;
					if ((value >>> 24 + 2 * bits & 1) != 0) {
						int mask = (1 << bits) - 1;
						int x = (int) (value >>> 24) & mask;
						int y = (int) (value >>> 24 + bits) & mask;
						frames[i][y << bits | x] = (int) value & 0xFFFFFF;
					}
				}
			}
		};
		long deadline = System.nanoTime() + BUDGET_NANOS;
		board.runProcessors(frames, typed, deadline);
		if (displays == 1) {
			circuit.runFrame(board.cyclesPerTick(), deadline, display, frames[display]);
		} else {
			circuit.run(board.cyclesPerTick(), deadline, sample);
		}
		long[] outputs = new long[count];
		int[][] texts = new int[count][];
		for (int i = 0; i < count; i++) {
			outputs[i] = circuit.output(i);
			texts[i] = board.text(i);
		}
		return new Step(outputs, frames, texts);
	}

	private Step await() {
		try {
			return step.get(1, TimeUnit.SECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (ExecutionException | TimeoutException e) {
			SemiconductorMod.LOGGER.error("Simulation step failed", e);
		}
		return null;
	}

	/** Register and memory contents, after waiting for the running step. */
	long[] state() {
		if (step != null) {
			await();
		}
		return board.saveState();
	}
}
