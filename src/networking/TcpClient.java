package networking;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;


public final class TcpClient implements NetworkComponent {

    private static final int DEFAULT_CONNECT_TIMEOUT_MS = 5000;

    private final String host;
    private final int port;
    private final MessageListener listener;
    private final int connectTimeoutMs;

    private Connection connection;

    public TcpClient(String host, int port, MessageListener listener) {
        this(host, port, listener, DEFAULT_CONNECT_TIMEOUT_MS);
    }


    public TcpClient(String host, int port, MessageListener listener, int connectTimeoutMs) {
        this.host = host;
        this.port = port;
        this.listener = listener;
        this.connectTimeoutMs = connectTimeoutMs;
    }


    @Override
    public synchronized void start() throws IOException {
        if (connection != null) {
            return;
        }
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), connectTimeoutMs);
        } catch (IOException e) {
            throw new IOException("Could not connect to " + host + ":" + port, e);
        }
        connection = new Connection(socket, listener);
        connection.start();
    }

    public void send(byte[] payload) {
        if (connection == null) {
            throw new IllegalStateException("TcpClient is not started");
        }
        connection.send(payload);
    }

    @Override
    public synchronized void stop() {
        if (connection != null) {
            connection.stop();
        }
    }

    public boolean isConnected() {
        return connection != null && connection.isOpen();
    }
}
