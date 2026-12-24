import ai.agentzero.a0lite.ProcessTree;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.concurrent.TimeUnit;

/** Host-only check that stopping a command also stops its guest child. */
public class ProcessTreeTest {
    public static void main(String[] args) throws Exception {
        Process root = new ProcessBuilder("/bin/sh", "-c", "sleep 30 & echo $!; wait").start();
        ProcessHandle child = null;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(root.getInputStream()))) {
            String line = reader.readLine();
            if (line == null) {
                throw new AssertionError("shell did not report its sleep child");
            }
            child = ProcessHandle.of(Long.parseLong(line.trim()))
                    .orElseThrow(() -> new AssertionError("sleep child is not visible"));
        }
        if (!child.isAlive()) {
            throw new AssertionError("sleep child exited before the test");
        }
        ProcessTree.destroy(root);
        if (!root.waitFor(5, TimeUnit.SECONDS)) {
            throw new AssertionError("direct process did not stop");
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (child.isAlive() && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        if (child.isAlive()) {
            child.destroyForcibly();
            throw new AssertionError("guest child survived ProcessTree.destroy");
        }
        System.out.println("ProcessTreeTest PASS: direct process and guest child stopped");
    }
}
