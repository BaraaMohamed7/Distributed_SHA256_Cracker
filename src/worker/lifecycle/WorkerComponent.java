package worker.lifecycle;

public interface WorkerComponent {

    void start() throws Exception;

    void stop() throws Exception;
}
