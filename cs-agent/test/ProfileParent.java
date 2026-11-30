import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Test parent for the real ACP entry. Its stdio goes directly to the independent test driver. */
class ProfileParent {
    public static void main(String[] args) throws Exception {
        var home = Path.of(args[0]);
        var command =
                new ProcessBuilder(
                                args[1],
                                "--import",
                                args[2],
                                home.resolve("node_modules/@deepseek-ai/dsh/lib/bin.js").toString(),
                                "--profile",
                                "acp")
                        .directory(home.getParent().toFile())
                        .inheritIO();
        command.environment()
                .put("FAIRDROP_CS_JAVA_PID", Long.toString(ProcessHandle.current().pid()));
        command.environment().put("PATH", Path.of(args[1]).getParent().toString());
        var node = command.start();
        var pid = home.resolve("../../../pids/0.pid").normalize();
        var record = Files.createTempFile(pid.getParent(), "test-parent-", ".tmp");
        Files.writeString(
                record,
                "{\"pid\":"
                        + node.pid()
                        + ",\"start\":\""
                        + node.info().startInstant().orElseThrow()
                        + "\",\"home\":\""
                        + home.toString().replace("\\", "\\\\").replace("\"", "\\\"")
                        + "\"}");
        Files.move(record, pid, StandardCopyOption.ATOMIC_MOVE);
        System.exit(node.waitFor());
    }
}
