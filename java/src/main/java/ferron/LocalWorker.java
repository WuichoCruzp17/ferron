package ferron;

import com.google.gson.JsonObject;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.nio.file.Path;
import java.util.function.Consumer;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Starts an explicitly selected local executable without invoking a shell. */
final class LocalWorker implements BatchSession.Connection {
    private final Process process;
    private final InputStream stream;
    private final BufferedWriter output;
    private final Ferron.Responses responses;

    static LocalWorker open(Path worker, Path csv, String flag, boolean profile,
                            Consumer<Process> started, Ferron.Decoder decoder) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(WorkerCommand.arguments(worker, csv, flag, profile));
        return connect(builder.redirectError(ProcessBuilder.Redirect.INHERIT).start(), started, decoder);
    }

    static LocalWorker connect(Process process, Consumer<Process> started, Ferron.Decoder decoder)
            throws IOException {
        InputStream input = process.getInputStream();
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), UTF_8));
        try {
            started.accept(process);
            return new LocalWorker(process, input, writer, decoder.open(input));
        } catch (IOException | RuntimeException | Error failure) {
            try {
                close(process, input, writer);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private LocalWorker(Process process, InputStream stream, BufferedWriter output, Ferron.Responses responses) {
        this.process = process;
        this.stream = stream;
        this.output = output;
        this.responses = responses;
    }

    @Override public void send(JsonObject request) throws IOException {
        output.write(request.toString());
        output.write('\n');
        output.flush();
    }

    @Override public JsonObject receive() throws IOException {
        return responses.next();
    }

    @Override public void awaitSuccess() throws IOException, InterruptedException {
        if (process.waitFor() != 0) throw new IOException("Ferron exited unsuccessfully");
    }

    @Override public void close() throws IOException {
        close(process, stream, output);
    }

    private static void close(Process process, InputStream stream, BufferedWriter output) throws IOException {
        try (InputStream in = stream; BufferedWriter out = output) {
            // Close stdin before stdout, even when a callback or decoder failed.
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
