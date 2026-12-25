import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import com.semiconductor.sim.Circuit;
import com.semiconductor.sim.Rv32;
import com.semiconductor.sim.Netlist;

public class RiscvBenchmark {
    static int advance(int x, long n) {
        while (n-- > 0) {
            x ^= x << 13;
            x ^= x >>> 17;
            x ^= x << 5;
        }
        return x;
    }

    static void bench(Path file, boolean nativeMode) throws Exception {
        Netlist net = Netlist.parse(Files.readString(file), "bench");
        int[] clk = net.port("clk").bits();
        int reset = net.ports().stream().filter(Netlist.Port::input).map(Netlist.Port::name).toList().indexOf("reset");
        var outputs = net.ports().stream().filter(p -> !p.input()).map(Netlist.Port::name).toList();
        int count = outputs.indexOf("count"), result = outputs.indexOf("result");
        Circuit c = nativeMode ? Circuit.hybrid(net, clk) : Circuit.compile(net, clk).jit();
        if (!c.compiled() || (nativeMode && !c.awaitNative())) throw new AssertionError("backend unavailable");
        c.setInput(reset, 1);
        c.run(16, System.nanoTime() + 1_000_000_000L);
        c.setInput(reset, 0);
        long deadline = System.nanoTime() + 10_000_000_000L;
        if (c.run(20000, deadline) != 20000) throw new AssertionError("startup deadline");
        long first = c.output(count);
        if (first == 0 || first > 20000 || (int)c.output(result) != advance(1, first))
            throw new AssertionError("bad startup: " + first + " writes, result " + c.output(result));
        int[] cycles = new int[11];
        long[] writes = new long[11];
        for (int i = -10; i < cycles.length; i++) {
            long before = c.output(count);
            int x = (int)c.output(result);
            int n = c.run(Integer.MAX_VALUE, System.nanoTime() + 40_000_000L);
            long k = c.output(count) - before;
            if (k <= 0 || k > n || (int)c.output(result) != advance(x, k))
                throw new AssertionError("bad result after " + n + " cycles, writes=" + k);
            if (i >= 0) {
                cycles[i] = n;
                writes[i] = k;
            }
        }
        Arrays.sort(cycles);
        Arrays.sort(writes);
        System.out.printf("%s %s cells=%d depth=%d initial=%d cycles=%d writes=%d%n",
            file.getFileName(), nativeMode ? "AOT" : "JVM", net.cells().size(), c.depth(), first, cycles[5], writes[5]);
    }

    static void emulate(Path file) throws Exception {
        Rv32 cpu = new Rv32(Files.readAllBytes(file), 1 << 20);
        // Align samples at the first instruction of the eight-instruction loop.
        if (cpu.run(1, System.nanoTime() + 1_000_000_000L) != 1 || cpu.register(1) != 1)
            throw new AssertionError("bad initial state");
        int[] instructions = new int[11];
        for (int i = -10; i < instructions.length; i++) {
            int before = cpu.register(1);
            int n = cpu.run(Integer.MAX_VALUE, System.nanoTime() + 40_000_000L);
            if (n <= 0 || n % 8 != 0 || cpu.pc() != 4 || cpu.stop() != Rv32.Stop.RUNNING
                    || cpu.word(256) != advance(before, n / 8) || cpu.word(256) != cpu.register(1))
                throw new AssertionError("incorrect RV32IM result at pc=" + cpu.pc());
            if (i >= 0) instructions[i] = n;
        }
        Arrays.sort(instructions);
        System.out.printf("RV32IM interpreter instructions=%d writes=%d%n", instructions[5], instructions[5] / 8);
    }

    public static void main(String[] args) throws Exception {
        emulate(Path.of(args[0]));
        int failures = 0;
        for (String name : Arrays.copyOfRange(args, 1, args.length)) for (boolean nativeMode : new boolean[]{false, true}) {
            try {
                bench(Path.of(name), nativeMode);
            } catch (RuntimeException | AssertionError e) {
                System.err.println(name + " " + (nativeMode ? "AOT" : "JVM") + " " + e);
                failures++;
            }
        }
        if (failures > 0) throw new AssertionError(failures + " failed benchmarks");
    }
}
