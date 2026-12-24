package ai.agentzero.a0lite;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Best-effort termination of a proot command and the guest processes below it. */
public final class ProcessTree {
    private ProcessTree() {
    }

    public static void destroy(Process process) {
        if (process == null) {
            return;
        }
        long pid = pidOf(process);
        List<Object> descendants = new ArrayList<>();
        try (java.util.stream.Stream<?> stream = (java.util.stream.Stream<?>)
                Process.class.getMethod("descendants").invoke(process)) {
            stream.forEach(descendants::add);
        } catch (Throwable ignored) {
            // Some Android runtimes expose no ProcessHandle implementation.
        }
        // Android's compile/runtime stubs do not always expose ProcessHandle. ps supplies
        // the same parent links for the app's own proot processes in that case.
        List<Long> fallback = descendants.isEmpty() && pid > 0 ? descendantPids(pid) : new ArrayList<>();
        for (Object descendant : descendants) {
            destroyHandle(descendant);
        }
        for (Long child : fallback) {
            killPid(child);
        }
        try {
            process.destroyForcibly();
        } catch (Throwable ignored) {
        }
        // destroyForcibly() is a no-op for proot on some Android builds. An explicit
        // app-UID kill is reliable and is limited to the PID we just inspected.
        if (pid > 0) {
            killPid(pid);
        }
    }

    private static long pidOf(Process process) {
        try {
            Object value = Process.class.getMethod("pid").invoke(process);
            if (value instanceof Number) {
                return ((Number) value).longValue();
            }
        } catch (Throwable ignored) {
        }
        try {
            java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("pid=([0-9]+)")
                    .matcher(process.toString());
            if (matcher.find()) {
                return Long.parseLong(matcher.group(1));
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static void destroyHandle(Object handle) {
        try {
            // Keep this reflective: Android's compile stub can omit ProcessHandle even
            // when a runtime provides it. Host JDKs take this same path in ProcessTreeTest.
            Class.forName("java.lang.ProcessHandle").getMethod("destroyForcibly").invoke(handle);
        } catch (Throwable first) {
            try {
                handle.getClass().getMethod("destroyForcibly").invoke(handle);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void killPid(long pid) {
        try {
            Class.forName("android.os.Process").getMethod("killProcess", Integer.TYPE)
                    .invoke(null, (int) pid);
            return;
        } catch (Throwable ignored) {
            // Host test / a runtime without android.os.Process: use the standard kill tool.
        }
        try {
            Process kill = new ProcessBuilder("kill", "-9", Long.toString(pid)).start();
            kill.waitFor(1, TimeUnit.SECONDS);
        } catch (Throwable ignored) {
        }
    }

    /** Return descendants from ps, newest parent links included; never return the root itself. */
    private static List<Long> descendantPids(long root) {
        Map<Long, Long> parents = new HashMap<>();
        String[][] commands = {
                {"/system/bin/ps", "-A", "-o", "PID,PPID"},
                {"ps", "-A", "-o", "PID,PPID"},
                {"ps", "-ef"},
        };
        for (String[] command : commands) {
            Process ps = null;
            try {
                ps = new ProcessBuilder(command).start();
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(ps.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        Long[] pair = parsePsPair(line);
                        if (pair != null) {
                            parents.put(pair[0], pair[1]);
                        }
                    }
                }
                if (!parents.isEmpty()) {
                    break;
                }
            } catch (Throwable ignored) {
            } finally {
                if (ps != null) {
                    try { ps.getInputStream().close(); } catch (Throwable ignored) { }
                    try { ps.getErrorStream().close(); } catch (Throwable ignored) { }
                    try { ps.getOutputStream().close(); } catch (Throwable ignored) { }
                    ps.destroyForcibly();
                }
            }
        }
        Set<Long> found = new HashSet<>();
        boolean changed = true;
        while (changed) {
            changed = false;
            for (Map.Entry<Long, Long> entry : parents.entrySet()) {
                long child = entry.getKey();
                long parent = entry.getValue();
                if (child != root && !found.contains(child)
                        && (parent == root || found.contains(parent))) {
                    found.add(child);
                    changed = true;
                }
            }
        }
        return new ArrayList<>(found);
    }

    private static Long[] parsePsPair(String line) {
        String[] fields = line.trim().split("\\s+");
        if (fields.length >= 2 && isNumber(fields[0]) && isNumber(fields[1])) {
            return new Long[]{Long.valueOf(fields[0]), Long.valueOf(fields[1])};
        }
        // ps -ef: UID PID PPID ...
        if (fields.length >= 3 && isNumber(fields[1]) && isNumber(fields[2])) {
            return new Long[]{Long.valueOf(fields[1]), Long.valueOf(fields[2])};
        }
        return null;
    }

    private static boolean isNumber(String value) {
        if (value.isEmpty()) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isDigit(value.charAt(i))) {
                return false;
            }
        }
        return true;
    }
}
