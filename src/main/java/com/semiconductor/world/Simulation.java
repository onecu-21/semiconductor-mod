package com.semiconductor.world;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.semiconductor.SemiconductorMod;
import com.semiconductor.board.Board;

/**
 * Runs a board on worker threads, one tick's worth of cycles at a time. The
 * circuit belongs to the worker while a step is in flight and to the server
 * thread otherwise, so pin values are only exchanged at tick boundaries.
 */
final class Simulation {
	/** CPU time one board may use per tick; it slows down rather than lag the game. */
	private static final long BUDGET_NANOS = 20_000_000;
	private static final ExecutorService WORKERS = Executors.newFixedThreadPool(
			Math.max(1, Math.min(2, Runtime.getRuntime().availableProcessors() - 1)), task -> {
				Thread thread = new Thread(task, "semiconductor-sim");
				thread.setDaemon(true);
				return thread;
			});

	final Board board;
	private Future<long[]> step;

	Simulation(Board board) {
		this.board = board;
	}

	/**
	 * @return the outputs of the finished step, or null while there is none; a
	 *         new step is only started after the previous one was collected
	 */
	long[] exchange(long[] inputs) {
		long[] outputs = null;
		if (step != null) {
			if (!step.isDone()) {
				return null;
			}
			outputs = await();
		}
		step = WORKERS.submit(() -> {
			for (int i = 0; i < inputs.length; i++) {
				board.circuit().setInput(i, inputs[i]);
			}
			board.circuit().run(board.cyclesPerTick(), System.nanoTime() + BUDGET_NANOS);
			long[] result = new long[board.outputs().size()];
			for (int i = 0; i < result.length; i++) {
				result[i] = board.circuit().output(i);
			}
			return result;
		});
		return outputs;
	}

	private long[] await() {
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
		return board.circuit().saveState();
	}
}
