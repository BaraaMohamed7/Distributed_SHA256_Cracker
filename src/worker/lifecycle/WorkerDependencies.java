package worker.lifecycle;

import java.util.Objects;

public record WorkerDependencies(
        WorkerComponent engine,
        WorkerComponent transport
) {

    public WorkerDependencies {
        Objects.requireNonNull(engine, "Engine cannot be null");
        Objects.requireNonNull(transport, "Transport cannot be null");
    }
}