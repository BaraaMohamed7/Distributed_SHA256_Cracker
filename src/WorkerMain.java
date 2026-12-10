import com.cracker.engine.HashUtils;
import com.cracker.engine.KeyspaceCodec;
import com.cracker.engine.ParallelCracker;
import com.cracker.engine.SearchResult;
import common.Assignment;
import common.MessageType;
import worker.WorkerConnection;
import worker.registration.WorkerRegistration;
import worker.task.TaskProcessingOutcome;
import worker.task.WorkerTaskProcessor;

import java.util.concurrent.atomic.AtomicBoolean;

public class WorkerMain {
    private static final int THREADS = 2;
    private static final int TIMEOUT_MILLIS = 5_000;

    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            throw new IllegalArgumentException("Usage: java -cp out WorkerMain <coordinator-ip> <port>");
        }
        int port = Integer.parseInt(args[1]);
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException("Coordinator port must be between 1 and 65535");
        }
        runAssignment(args[0], port);
    }

    static long runAssignment(String host, int port) throws Exception {
        try (WorkerConnection worker = new WorkerConnection(host, port, THREADS, TIMEOUT_MILLIS)) {
            new WorkerRegistration(worker).start();
            WorkerTaskProcessor<Assignment, SearchResult> processor = new WorkerTaskProcessor<>(
                    assignment -> search(assignment, worker.cancellationFlag()), worker);
            while (processor.processNext() != TaskProcessingOutcome.NO_TASK) {
                // Stay available for a reassignment while the job is still running.
            }
            MessageType signal = worker.awaitStopSignal();
            System.out.println("Worker " + worker.workerId() + (signal == MessageType.ABORT
                    ? ": stopped after ABORT" : ": coordinator received RESULT"));
            return worker.workerId();
        }
    }

    static SearchResult search(Assignment assignment, AtomicBoolean cancelSearch) {
        if (cancelSearch.get()) {
            return SearchResult.cancelled(0, 0);
        }
        KeyspaceCodec keyspace = new KeyspaceCodec(assignment.alphabet(), assignment.length());
        byte[] target = HashUtils.hexToBytes(assignment.targetHash());
        try (ParallelCracker engine = new ParallelCracker(keyspace, THREADS)) {
            return engine.search(target, assignment.startInclusive(), assignment.endExclusive(), cancelSearch);
        }
    }
}
