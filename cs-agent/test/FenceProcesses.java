import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Both writers are direct children of this test JVM. Each command is acknowledged after its MySQL
 * commit.
 */
class FenceProcesses {
    private record Writer(Process process, BufferedReader out, PrintWriter in)
            implements AutoCloseable {
        static Writer start(String node, String worker, String session, String owner)
                throws Exception {
            var builder = new ProcessBuilder(node, worker, session);
            builder.environment().put("FAIRDROP_CS_PROCESS_ID", owner);
            builder.environment().put("FAIRDROP_CS_LEASE_MS", "750");
            builder.environment().put("FAIRDROP_CS_LEASE_WAIT_MS", "4000");
            builder.redirectError(ProcessBuilder.Redirect.DISCARD);
            var p = builder.start();
            var w =
                    new Writer(
                            p,
                            p.inputReader(StandardCharsets.UTF_8),
                            new PrintWriter(p.getOutputStream(), true));
            try {
                w.expect("ready");
                return w;
            } catch (Throwable failure) {
                w.close();
                throw failure;
            }
        }

        void expect(String expected) throws IOException {
            var response = out.readLine();
            if (!expected.equals(response))
                throw new IOException("Expected " + expected + ", got " + response);
        }

        void call(String command, String expected) throws IOException {
            in.println(command);
            expect(expected);
        }

        void signal(String signal) throws Exception {
            if (new ProcessBuilder("kill", signal, Long.toString(process.pid())).start().waitFor()
                    != 0) throw new IOException("Could not signal fixture writer");
        }

        public void close() {
            in.close();
            process.destroyForcibly();
        }
    }

    public static void main(String[] args) throws Exception {
        String session = UUID.randomUUID().toString();
        try (var a = Writer.start(args[0], args[1], session, "A");
                var b = Writer.start(args[0], args[1], session, "B")) {
            a.call("create", "fence=1");
            a.call("append 0", "ok");
            Thread.sleep(1100); // Exceed one silent lease period before verifying the heartbeat.
            a.call("read", "0:1");
            a.signal("-STOP");
            b.call("open", "fence=2");
            b.call("append 1", "ok");
            a.signal("-CONT");
            a.call("append 2", "SessionOwnershipLostError");
            a.call("read", "SessionOwnershipLostError");
            a.call("close", "ok");
            b.call("append 2", "ok");
            b.call("read", "0:1,1:2,2:2");
            b.call("close", "ok");
        }
    }
}
