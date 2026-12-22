package ferron;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Legacy path semantics. The deploying application supplies both trusted paths. */
final class WorkerCommand {
    private WorkerCommand() {}

    static List<String> arguments(Path worker, Path csv, String flag, boolean profile) {
        List<String> command = new ArrayList<>(4);
        command.add(worker.toAbsolutePath().toString());
        command.add(csv.toString());
        if (flag != null) command.add(flag);
        if (profile) command.add("--profile");
        return command;
    }
}
