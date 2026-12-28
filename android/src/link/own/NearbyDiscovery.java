package link.own;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import org.json.JSONException;
import org.json.JSONObject;

final class NearbyDiscovery implements AutoCloseable {
    private final DatagramSocket socket;

    interface Listener {
        void found(String name, String host);
    }

    NearbyDiscovery(Listener listener) throws IOException {
        socket = new DatagramSocket(null);
        try {
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(47657));
        } catch (IOException error) {
            socket.close();
            throw error;
        }
        Thread reader = new Thread(() -> read(listener), "OwnLink discovery");
        reader.setDaemon(true);
        reader.start();
    }

    private void read(Listener listener) {
        byte[] bytes = new byte[1024];
        DatagramPacket packet = new DatagramPacket(bytes, bytes.length);
        while (!socket.isClosed()) {
            try {
                packet.setLength(bytes.length);
                socket.receive(packet);
                JSONObject beacon = new JSONObject(new String(bytes, 0, packet.getLength(), StandardCharsets.UTF_8));
                String host = beacon.optString("host");
                String name = beacon.optString("name");
                if (beacon.optInt("ownlink") == 1 && !name.isEmpty() && name.length() <= 128 &&
                        Connection.localAddress(host) && host.equals(packet.getAddress().getHostAddress())) {
                    listener.found(name, host);
                }
            } catch (JSONException ignored) {
                // Ignore unrelated local datagrams.
            } catch (IOException failed) {
                close();
            }
        }
    }

    @Override
    public void close() {
        socket.close();
    }
}
