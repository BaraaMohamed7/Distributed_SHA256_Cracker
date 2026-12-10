import com.cracker.engine.KeyspaceCodec;
import com.cracker.engine.Sha256Hasher;
import common.Assignment;
import common.AssignmentResult;
import common.ComputationStatus;
import coordinator.CoordinatorListener;
import networking.TcpServer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

public class CoordinatorMain {
    private static final int RESULT_TIMEOUT_MILLIS = 120_000;
    private static final int DISCONNECT_TIMEOUT_MILLIS = 5_000;

    public static void main(String[] args) throws Exception {
        if (args.length < 1 || args.length > 2) {
            throw new IllegalArgumentException("Usage: java -cp out CoordinatorMain <port> [workers: 1 or 2]");
        }
        int port = Integer.parseInt(args[0]);
        int workers = args.length == 2 ? Integer.parseInt(args[1]) : 2;
        CoordinatorListener coordinator = new CoordinatorListener(demoAssignments(workers));
        TcpServer server = new TcpServer(port, coordinator);
        server.start();
        try {
            System.out.printf("Coordinator listening on TCP port %d for %d worker(s)%n", server.localPort(), workers);
            for (AssignmentResult result : coordinator.awaitResults(RESULT_TIMEOUT_MILLIS)) {
                printResult(result);
            }
            if (!coordinator.awaitWorkersDisconnect(DISCONNECT_TIMEOUT_MILLIS)) {
                throw new IOException("Workers did not close their connections before the stop deadline");
            }
        } finally {
            coordinator.close();
            server.stop();
        }
    }

    static List<Assignment> demoAssignments(int workers) {
        if (workers < 1 || workers > 2) {
            throw new IllegalArgumentException("This example supports one or two workers");
        }
        String alphabet = "ab";
        int length = 2;
        String hash = new Sha256Hasher().hash("bb".getBytes(StandardCharsets.US_ASCII));
        long end = KeyspaceCodec.computeKeyspaceSize(alphabet.length(), length);
        long middle = end / 2;
        if (workers == 1) {
            return List.of(new Assignment(7, middle, end, hash, alphabet, length));
        }
        return List.of(new Assignment(7, 0, middle, hash, alphabet, length),
                new Assignment(8, middle, end, hash, alphabet, length));
    }

    static void printResult(AssignmentResult result) {
        System.out.printf("chunk=%d attempt=%d status=%s%n", result.chunkId(), result.attemptId(), result.status());
        if (result.status() == ComputationStatus.FOUND) {
            System.out.printf("match=%s index=%d%n", result.match(), result.matchIndex());
        }
    }
}
