package dev.changetreestats;

import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.util.diff.FilesTooBigForDiffException;
import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LineStatsBenchmark {
    private static final int SAMPLES = 15;
    private static volatile LineStats result;

    @ParameterizedTest(name = "{0}")
    @CsvSource({
        "одна замена в десяти строках, 10, false",
        "одна замена в ста строках, 100, false",
        "одна замена в небольшом файле, 1000, false",
        "замена каждой второй строки в небольшом файле, 1000, true",
        "одна замена в среднем файле, 10000, false",
        "одна замена в большом файле, 100000, false",
        "замена каждой второй строки, 10000, true"
    })
    void measuresDiff(String scenario, int lines, boolean scattered) throws FilesTooBigForDiffException {
        var original = new StringBuilder();
        var edited = new StringBuilder();
        for (int i = 0; i < lines; i++) {
            String line = "    request.addItem(itemNumber" + i + ", quantity);\n";
            original.append(line);
            boolean changed = scattered ? i % 2 == 0 : i == lines / 2;
            edited.append(changed ? "    request.updateItem(itemNumber" + i + ", quantity);\n" : line);
        }
        String left = original.toString();
        String right = edited.toString();
        var progress = new EmptyProgressIndicator(ModalityState.nonModal());
        var memory = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        int repetitions = lines >= 100_000 ? 1 : 10;
        long[] times = new long[SAMPLES];
        long[] bytes = new long[SAMPLES];
        // Warm up the same input before recording per-comparison medians.
        for (int sample = -7; sample < SAMPLES; sample++) {
            long allocated = memory.getCurrentThreadAllocatedBytes();
            long start = System.nanoTime();
            for (int i = 0; i < repetitions; i++) {
                result = LineStats.compare(left, right, progress);
            }
            long elapsed = System.nanoTime() - start;
            if (sample >= 0) {
                times[sample] = elapsed / repetitions;
                bytes[sample] = (memory.getCurrentThreadAllocatedBytes() - allocated) / repetitions;
            }
        }
        long expected = scattered ? lines / 2 : 1;
        assertEquals(new LineStats(expected, expected), result);
        Arrays.sort(times);
        Arrays.sort(bytes);
        System.out.printf("BENCH lines=%d scattered=%b median_us=%d allocated_bytes=%d%n",
                lines, scattered, times[SAMPLES / 2] / 1000, bytes[SAMPLES / 2]);
    }
}
