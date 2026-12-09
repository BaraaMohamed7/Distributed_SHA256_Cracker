
package worker.lifecycle;

import java.util.ArrayList;
import java.util.List;

public class WorkerApplication {

    private final WorkerDependencies dependencies;

    private final List<WorkerComponent> startedComponents =
            new ArrayList<>();

    private WorkerState state = WorkerState.NEW;

    public WorkerApplication(WorkerDependencies dependencies) {
        this.dependencies = dependencies;
    }

    // Start the worker application
    public synchronized void start() {

        if (state != WorkerState.NEW) {
            throw new IllegalStateException(
                    "Worker cannot start from state: " + state
            );
        }

        state = WorkerState.STARTING;

        try {

            // Start engine first
            dependencies.engine().start();
            startedComponents.add(dependencies.engine());

            // Start transport after engine is ready
            dependencies.transport().start();
            startedComponents.add(dependencies.transport());

            state = WorkerState.RUNNING;

        } catch (Exception exception) {

            // Startup failed
            state = WorkerState.FAILED;

            // Cleanup already started components
            stopStartedComponents(exception);

            throw new WorkerLifecycleException(
                    "Failed to start worker application",
                    exception
            );
        }
    }

    // Shutdown the worker application
    public synchronized void shutdown() {

        // Repeated shutdown is safe
        if (state == WorkerState.TERMINATED ||
                state == WorkerState.FAILED) {
            return;
        }

        if (state == WorkerState.STOPPING) {
            return;
        }

        state = WorkerState.STOPPING;

        RuntimeException shutdownError = null;

        try {

            stopStartedComponents(null);

        } catch (RuntimeException exception) {

            shutdownError = exception;
        }

        if (shutdownError != null) {

            state = WorkerState.FAILED;

            throw shutdownError;
        }

        state = WorkerState.TERMINATED;
    }

    // Stop components in reverse startup order
    private void stopStartedComponents(Throwable originalError) {

        RuntimeException cleanupError = null;

        for (int i = startedComponents.size() - 1; i >= 0; i--) {

            WorkerComponent component = startedComponents.get(i);

            try {

                component.stop();

            } catch (Exception exception) {

                if (originalError != null) {

                    originalError.addSuppressed(exception);

                } else {

                    if (cleanupError == null) {
                        cleanupError = new WorkerLifecycleException(
                                "Failed to stop worker components",
                                exception
                        );
                    } else {
                        cleanupError.addSuppressed(exception);
                    }
                }
            }
        }

        // Clear references after cleanup attempts
        startedComponents.clear();

        if (cleanupError != null) {
            throw cleanupError;
        }
    }

    // Get current worker state
    public synchronized WorkerState getState() {
        return state;
    }
}
