import com.cracker.engine.Sha256Hasher;
import common.Assignment;
import common.AssignmentResult;
import common.ComputationStatus;
import common.MessageCodec;
import common.MessageType;
import coordinator.CoordinatorListener;
import networking.FrameCodec;
import networking.TcpServer;
import worker.WorkerConnection;
import worker.registration.WorkerRegistration;

import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public class WorkerRecoveryTest {
    public static void main(String[] args) throws Exception {
        checkRecovery(false);
        checkRecovery(true);
        System.out.println("Reassignment passed for TCP disconnect and missing heartbeats.");
    }

    private static void checkRecovery(boolean silentWorker) throws Exception {
        String host = "127.0.0.1";
        String hash = new Sha256Hasher().hash("aa".getBytes(StandardCharsets.US_ASCII));
        Assignment first = new Assignment(7, 0, 2, hash, "ab", 2);
        Assignment second = new Assignment(8, 2, 4, hash, "ab", 2);
        CoordinatorListener coordinator = new CoordinatorListener(List.of(first, second));
        TcpServer server = new TcpServer(0, InetAddress.getByName(host), coordinator);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch secondWorkerReady = new CountDownLatch(1);
        server.start();
        try (Socket lost = new Socket(host, server.localPort())) {
            lost.setSoTimeout(2_000);
            MessageCodec codec = new MessageCodec();
            FrameCodec.writeFrame(lost.getOutputStream(), codec.encodeRegister(2));
            codec.decodeRegistered(FrameCodec.readFrame(lost.getInputStream()));
            Assignment original = codec.decodeAssign(FrameCodec.readFrame(lost.getInputStream()));
            FrameCodec.writeFrame(lost.getOutputStream(), codec.encodeHeartbeat());

            Future<Assignment> reassignment = executor.submit(() -> {
                try (WorkerConnection worker = new WorkerConnection(host, server.localPort(), 2, 2_000)) {
                    new WorkerRegistration(worker).start();
                    Assignment own = worker.receiveTask().orElseThrow();
                    if (!own.equals(second)) {
                        throw new AssertionError("Surviving worker should receive its own range first: " + own);
                    }
                    worker.reportSuccess(own, WorkerMain.search(own, worker.cancellationFlag()));
                    secondWorkerReady.countDown();

                    Assignment retry = worker.receiveTask().orElseThrow();
                    worker.reportSuccess(retry, WorkerMain.search(retry, worker.cancellationFlag()));
                    if (worker.awaitStopSignal() != MessageType.SHUTDOWN) {
                        throw new AssertionError("Surviving worker should finish normally");
                    }
                    return retry;
                }
            });
            if (!secondWorkerReady.await(2, TimeUnit.SECONDS)) {
                throw new AssertionError("Second worker did not finish its first range");
            }
            if (!silentWorker) {
                lost.close();
            }

            List<AssignmentResult> results = coordinator.awaitResults(7_000);
            Assignment retry = reassignment.get(2, TimeUnit.SECONDS);
            Assignment expectedRetry = new Assignment(9, first.startInclusive(), first.endExclusive(), hash, "ab", 2);
            if (!original.equals(first) || !retry.equals(expectedRetry)
                    || results.size() != 2 || results.get(1).status() != ComputationStatus.FOUND
                    || results.get(1).attemptId() != retry.attemptId() || !"aa".equals(results.get(1).match())) {
                throw new AssertionError("Expected the original range to finish with a new attempt: " + results);
            }
            if (!coordinator.awaitWorkersDisconnect(2_000)) {
                throw new AssertionError("Surviving worker did not disconnect after completion");
            }
        } finally {
            executor.shutdownNow();
            coordinator.close();
            server.stop();
        }
    }
}
